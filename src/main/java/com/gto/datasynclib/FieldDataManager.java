package com.gto.datasynclib;

import com.gto.datasynclib.annotations.RemoteCall;
import com.gto.datasynclib.datastream.codec.JavaValueOps;
import com.gto.datasynclib.datastream.codec.StreamDecoder;
import com.gto.datasynclib.datastream.codec.StreamEncoder;
import com.gto.datasynclib.datastream.codec.ValueOps;
import com.gto.datasynclib.remote.RemoteInvoker;
import com.gto.datasynclib.remote.RemoteMethod;
import com.gto.datasynclib.remote.RemoteRouting;
import com.gto.datasynclib.util.ByteBufUtil;
import com.gto.datasynclib.util.FieldDataCodec;
import com.gto.datasynclib.util.ReflectUtil;
import com.gto.datasynclib.util.VarInts;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import lombok.Getter;
import net.minecraft.network.FriendlyByteBuf;
import org.apache.commons.lang3.ArrayUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Per-instance manager that drives the field synchronization and persistence lifecycle for a single
 * {@link IFieldDataHolder} object.
 *
 * <p>Each holder receives a {@code FieldDataManager} (typically via {@link LazyFieldDataManager}) that:
 * <ul>
 *   <li><strong>Discovers fields</strong> — reads the class-level metadata from {@link FieldDefinitionStorage}</li>
 *   <li><strong>Creates DataField instances</strong> — instantiates the appropriate {@link DataField}
 *       implementation for each managed field</li>
 *   <li><strong>Detects changes</strong> — via {@link #updateFieldDirtyFlags(LogicalSide, boolean)},
 *       which iterates sync fields and calls {@link DataField#detectChange} on each</li>
 *   <li><strong>Serializes for network</strong> — via
 *       {@link #writeToNetworkBuffer(LogicalSide, FriendlyByteBuf, boolean)} and
 *       {@link #readFromNetworkBuffer(LogicalSide, FriendlyByteBuf)}, using an index-addressing protocol
 *       where only changed fields are written (each prefixed by a VarInt field index). Both take the
 *       buffer to write into / read from, so the payload goes straight into a packet (or a slice of
 *       one) and no intermediate {@code byte[]} is built; {@link com.gto.datasynclib.util.ByteBufUtil}
 *       covers the boundaries where an array is unavoidable</li>
 *   <li><strong>Sends a field subset</strong> — {@link #writeFieldsToBuffer(LogicalSide,
 *       FriendlyByteBuf, DataFieldDefinition[])} / {@link #readFieldsFromBuffer(LogicalSide,
 *       FriendlyByteBuf, DataFieldDefinition[])} (also with field names) write and apply just the
 *       fields the caller names, back to back: no field index and no custom sync data, so the payload
 *       is only those values and both sides must name them in the same order</li>
 *   <li><strong>Serializes for disk</strong> — via {@link #writeToValue(ValueOps)} and
 *       {@link #readFromValue(Object, ValueOps)}, building one carrier string map that
 *       {@link JavaValueOps#toBytes(Object)} turns into the bytes of a save file</li>
 *   <li><strong>Serializes remote calls</strong> — {@link #writeRemoteCall(Object, Object, String, Object...)}
 *       produces the {@code byte[]} for a {@link RemoteCall @RemoteCall}
 *       invocation (validated against the lazily cached {@link #getRemoteMethods()} table) and
 *       {@link IFieldDataHolder#handleRemoteCall(Object, byte[])} decodes and invokes one; as with the
 *       sync methods, sending the bytes is up to the packet layer</li>
 * </ul>
 *
 * <p><strong>Re-entrancy guards:</strong> The {@code updating} and {@code writing} volatile flags
 * prevent recursive calls that could occur if a listener or skip-predicate method triggers another
 * update/write cycle during the same operation.
 *
 * <p><strong>Network wire format:</strong> Custom sync data is written first (via
 * {@link IFieldDataHolder#writeCustomSyncData}), followed by a sequence of (VarInt fieldIndex,
 * fieldPayload) pairs for each dirty field. The receiver reads entries until the buffer is exhausted.
 *
 * @see FieldDefinitionStorage
 * @see DataField
 * @see LazyFieldDataManager
 */
public class FieldDataManager {

    public static <T> FieldDataCodec<T> createCodec(Class<T> objClass, Supplier<T> constructor) {
        return new FieldDataCodec<>(objClass, constructor);
    }

    public static <T> FieldDataCodec<T> createCodec(Class<T> objClass, Supplier<T> constructor, StreamEncoder<FriendlyByteBuf, ? super T> extraStreamWriter, StreamDecoder<FriendlyByteBuf, ? extends T> extraStreamReader) {
        return new FieldDataCodec<>(objClass, constructor, extraStreamWriter, extraStreamReader);
    }

    public final IFieldDataHolder holder;
    public final FieldDefinitionStorage storage;
    private static final DataField<?>[] NO_FIELDS = new DataField<?>[0];
    private final DataField<?>[] allFields;
    private final DataField<?>[] syncToClientFields;
    private final DataField<?>[] syncToServerFields;
    private final DataField<?>[] saveFields;
    @Getter
    private boolean changed;
    private boolean sentToClient;
    private volatile boolean updating;
    private volatile boolean writing;
    // Candidates are a hint for one direction only. The field's dirty flag stays authoritative.
    private long candidates;
    private static final byte INVALID = 0, TO_CLIENT = 1, TO_SERVER = 2;
    private volatile byte candidateDirection;
    /**
     * Lazily resolved {@code @RemoteCall} table of this manager's holder, see
     * {@link #getRemoteMethods()}. The scan itself is cached per class by
     * {@link com.gto.datasynclib.remote.RemoteInvoker}; this field memoizes the map for this manager
     * so a call costs a plain map lookup and a name can be validated locally.
     */
    @Nullable
    private Object2ReferenceOpenHashMap<String, RemoteMethod> remoteMethods;

    /**
     * The last (root, index) pair {@link #indexIn(Object)} resolved this holder against — see there.
     */
    private volatile HolderIndex holderIndex;

    public FieldDataManager(IFieldDataHolder holder) {
        this(holder, holder.getClass());
    }

    public FieldDataManager(IFieldDataHolder holder, Class<?> holderClass) {
        this.holder = holder;
        this.storage = FieldDefinitionStorage.get(holderClass);
        var length = storage.allDefinitions.length;
        allFields = length == 0 ? NO_FIELDS : new DataField<?>[length];
        for (int i = 0; i < length; i++) {
            var definition = storage.allDefinitions[i];
            allFields[i] = definition.factory.create(definition);
        }
        syncToClientFields = selectFields(storage.syncToClientDefinitions);
        syncToServerFields = selectFields(storage.syncToServerDefinitions);
        saveFields = selectFields(storage.saveDefinitions);
    }

    // Each group is an order-preserving subset, so a full-length group is allFields itself.
    private DataField<?>[] selectFields(DataFieldDefinition<?>[] definitions) {
        if (definitions.length == 0) return NO_FIELDS;
        if (definitions.length == allFields.length) return allFields;
        var fields = new DataField<?>[definitions.length];
        for (int i = 0; i < fields.length; i++) {
            fields[i] = allFields[storage.indexOf(definitions[i])];
        }
        return fields;
    }

    @Nullable
    private DataField<?> fieldFor(DataFieldDefinition<?> definition) {
        int index = storage.indexOf(definition);
        return index < 0 ? null : allFields[index];
    }

    public DataFieldDefinition<?> getFieldDefinition(Object fieldObject) {
        return getFieldDefinition(fieldObject.getClass(), fieldObject);
    }

    public DataFieldDefinition<?> getFieldDefinition(Class<?> type, Object fieldObject) {
        for (var definition : storage.typeDefinitions.getOrDefault(type, Collections.emptyList())) {
            try {
                if (definition.get(holder.getSource(definition)) == fieldObject) return definition;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public DataFieldDefinition<?> getFieldDefinition(Field field) {
        for (var definition : storage.typeDefinitions.getOrDefault(field.getType(), Collections.emptyList())) {
            try {
                if (definition.field.equals(field)) return definition;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public DataFieldDefinition<?> getFieldDefinition(String fieldName) {
        return storage.definitionMap.get(fieldName);
    }

    // ==================== Remote calls ====================

    /**
     * Returns the {@code @RemoteCall} methods of <strong>this manager's holder</strong>, resolving
     * them lazily on the first request.
     *
     * <p>The table belongs to the holder that owns this manager and is the very instance
     * {@link com.gto.datasynclib.remote.RemoteInvoker#methods(Class)} caches for that class — a holder
     * without annotated methods yields the shared empty table. It is handed out as is (no
     * {@code unmodifiableMap} wrapper and no copy): treat it as read-only, since it is shared with
     * every other holder of the class.</p>
     */
    public Object2ReferenceOpenHashMap<String, RemoteMethod> getRemoteMethods() {
        var methods = remoteMethods;
        if (methods == null) {
            methods = RemoteInvoker.methods(holder.getClass());
            remoteMethods = methods;
        }
        return methods;
    }

    /**
     * Looks up one {@code @RemoteCall} method of this manager's holder by its wire name.
     *
     * @param method the wire name ({@link RemoteCall#value()} or the Java
     *               method name)
     * @return the method, or {@code null} if the holder does not expose that name
     */
    @Nullable
    public RemoteMethod getRemoteMethod(String method) {
        return getRemoteMethods().get(method);
    }

    /**
     * Encodes a remote call and returns the payload a packet carries — the remote call counterpart of
     * {@link #writeToNetworkBuffer(LogicalSide, FriendlyByteBuf, boolean)}. Like the sync path, this
     * class only produces the bytes: addressing and sending them is the packet layer's job (see
     * {@link com.gto.datasynclib.remote.RemoteNetwork}, or a packet of your own).
     *
     * <p>Both objects are given explicitly: {@code root} is the object the packet will address (so the
     * receiver resolves the call against exactly that tree) and {@code target} is the holder inside it
     * the call is for — the root itself when the call is for the addressed object. The target's index is
     * looked up in the flattened tree of the root's class
     * ({@link com.gto.datasynclib.remote.RemoteRouting#indexOf(Object, Object)}), so neither side has to
     * know where a holder sits; that lookup is a few field reads on a table built once per class.</p>
     *
     * <p>The name is validated against the target's {@link #getRemoteMethods()} table first, so a typo
     * fails here instead of being logged on the receiver.</p>
     *
     * @param root   the object the packet will address (a block entity, an entity, or any holder)
     * @param target the holder the call is for; may be {@code root} itself
     * @param method the wire name of the {@code @RemoteCall} method
     * @param args   the arguments, in declaration order
     * @return the serialized call, ready for
     * {@link com.gto.datasynclib.remote.RemoteBlockEntityPacket} /
     * {@link com.gto.datasynclib.remote.RemoteEntityPacket}
     * @throws IllegalArgumentException if {@code target} is not part of {@code root}'s holder tree, has
     *                                  no such remote method, or the arguments do not match its
     *                                  parameters
     */
    public static byte[] writeRemoteCall(Object root, Object target, String method, Object... args) {
        if (!(target instanceof IFieldDataHolder holder))
            throw new IllegalArgumentException("Remote call target " + target.getClass().getName()
                    + " is not an IFieldDataHolder");
        var index = holder.getFieldDataManager().indexIn(root);
        if (index < 0)
            throw new IllegalArgumentException("Remote call target " + target.getClass().getSimpleName()
                    + " is not a holder inside " + root.getClass().getSimpleName() + " (nodes: "
                    + Arrays.toString(RemoteRouting.holderNodeNames(root.getClass())) + ")");
        var remote = holder.getFieldDataManager().getRemoteMethods().get(method);
        if (remote == null)
            throw new IllegalArgumentException("No @RemoteCall method '" + method + "' on " + target.getClass().getName());
        // The resolved method is handed over as is, so the call costs one table lookup, not two.
        return RemoteInvoker.write(remote, index, args);
    }

    /**
     * Where this manager's holder sits in {@code root}'s flattened tree — the index a call for it is
     * addressed with, resolved once per root and then cached.
     *
     * <p>The lookup itself is an identity scan over the root's cached node paths
     * ({@link RemoteRouting#indexOf(Object, Object)}); caching it turns the send path into one volatile
     * read. The cache is per (root, holder) pair and assumes the tree is fixed, which it is for holders
     * assigned when their owner is built — see the class documentation on nested holders.</p>
     *
     * @param root the object a packet will address
     * @return the index, or {@code -1} when this holder is not part of {@code root}'s tree
     */
    public int indexIn(Object root) {
        var cached = holderIndex;
        if (cached != null && cached.root() == root) return cached.index();
        var index = root == holder ? 0 : RemoteRouting.indexOf(root, holder);
        if (index >= 0) holderIndex = new HolderIndex(root, index);
        return index;
    }

    /**
     * One cached (root, index) pair, published as a whole so two threads sending from the same holder can
     * never observe a mismatched pair.
     */
    private record HolderIndex(Object root, int index) {
    }

    /**
     * Decodes a received call and invokes it on the node of the addressed object's holder tree the payload
     * names — the receive half of
     * {@link #writeRemoteCall(Object, Object, String, Object...)}, and the whole of what a packet handler
     * needs.
     *
     * <p>It is package-private on purpose: the object the packet addressed <em>is</em> the tree a call
     * index refers to, and letting a caller pass something else is exactly what silently shifts every
     * index. The public entry point is {@link IFieldDataHolder#handleRemoteCall(Object, byte[])}, which is
     * handed the object the packet addressed.</p>
     *
     * @param target  the object the packet addressed
     * @param payload the call payload from {@link #writeRemoteCall(Object, Object, String, Object...)};
     *                empty input is ignored
     */
    static void dispatchRemoteCall(Object target, byte[] payload) {
        if (target == null || payload == null || payload.length == 0) return;
        RemoteInvoker.handle(target, payload);
    }

    /**
     * The side-aware form of {@link #dispatchRemoteCall(Object, byte[])} — for a packet handler that
     * already knows which logical side the call arrived on, so {@link RemoteCall#side()} is enforced even
     * for a target that is not in a level.
     *
     * @param target  the object the packet addressed
     * @param payload the call payload from {@link #writeRemoteCall(Object, Object, String, Object...)}
     * @param side    the side the call arrived on, or {@code null} when it is not known
     */
    static void dispatchRemoteCall(Object target, byte[] payload, @Nullable LogicalSide side) {
        if (target == null || payload == null || payload.length == 0) return;
        RemoteInvoker.handle(target, payload, side);
    }

    public boolean hasSyncFields(LogicalSide side) {
        var fields = side.isServer() ? syncToClientFields : syncToServerFields;
        return fields.length > 0;
    }

    public boolean hasSaveFields() {
        return saveFields.length > 0;
    }

    /**
     * Marks specified fields as dirty for synchronization
     *
     * @param fields the field definition to mark for sync
     */
    public void markFieldsForSync(@NotNull DataFieldDefinition<?>... fields) {
        for (var field : fields) {
            var f = fieldFor(field);
            if (f != null) {
                f.markAsChanged(holder.getSource(field));
                candidateDirection = INVALID;
            } else {
                throw ReflectUtil.createFieldNotFoundException(field.field.getName());
            }
        }
    }

    /**
     * Marks specified fields as dirty for synchronization
     *
     * @param fields the field names to mark for sync
     */
    public void markFieldsForSync(@NotNull String... fields) {
        for (var field : fields) {
            var d = storage.definitionMap.get(field);
            if (d != null) {
                var f = fieldFor(d);
                if (f != null) {
                    f.markAsChanged(holder.getSource(d));
                    candidateDirection = INVALID;
                } else {
                    throw ReflectUtil.createFieldNotFoundException(field);
                }
            } else {
                throw ReflectUtil.createFieldNotFoundException(field);
            }
        }
    }

    public void clearAllChangeMarks() {
        for (var field : allFields) {
            field.clearChanged(holder.getSource(field.getDefinition()));
        }
    }

    public void markAsChanged() {
        changed = true;
    }

    public void clearChanged() {
        changed = false;
    }

    /**
     * Updates dirty flags for fields based on changes
     *
     * @param side           the logical side
     * @param autoDetectOnly if {@code true}, only fields with {@code autoDetect = true}
     *                       are checked; if {@code false}, all sync fields are checked
     *                       regardless of their {@code autoDetect} setting
     * @return true if any changes were detected
     */
    public boolean updateFieldDirtyFlags(LogicalSide side, boolean autoDetectOnly) {
        if (updating) return false;
        updating = true;
        try {
            final var fields = side.isServer() ? syncToClientFields : syncToServerFields;
            var plan = side.isServer() ? storage.toClientPlan : storage.toServerPlan;
            boolean hasChange = false;
            if (plan == null) {
                if (candidateDirection != INVALID) candidateDirection = INVALID;
                for (var field : fields) {
                    if (detect(field, side, autoDetectOnly)) hasChange = true;
                }
            } else {
                // Re-scan once after a manual mark or direction switch. During callbacks a
                // new mark invalidates the plan again; do not overwrite that invalidation.
                long all = -1L >>> (Long.SIZE - fields.length);
                byte direction = side.isServer() ? TO_CLIENT : TO_SERVER;
                long scan = all;
                if (candidateDirection != direction) {
                    candidateDirection = direction;
                } else if (autoDetectOnly) {
                    scan = plan.automatic() | candidates;
                }
                long dirty = 0;
                if (scan == all) {
                    // Dense detection is faster as a straight array walk.
                    for (int i = 0; i < fields.length; i++) {
                        if (detect(fields[i], side, autoDetectOnly)) dirty |= 1L << i;
                    }
                } else {
                    while (scan != 0) {
                        int i = Long.numberOfTrailingZeros(scan);
                        if (detect(fields[i], side, autoDetectOnly)) dirty |= 1L << i;
                        scan &= scan - 1;
                        // A detector may mark a later manual field while we are walking.
                        if (candidateDirection != direction) {
                            for (int j = i + 1; j < fields.length; j++) {
                                if (detect(fields[j], side, autoDetectOnly)) dirty |= 1L << j;
                            }
                            break;
                        }
                    }
                }
                candidates = dirty | plan.dynamic();
                hasChange = dirty != 0;
            }
            return changed = hasChange || changed;
        } catch (RuntimeException | Error e) {
            candidateDirection = INVALID;
            throw e;
        } finally {
            updating = false;
        }
    }

    private boolean detect(DataField<?> field, LogicalSide side, boolean autoDetectOnly) {
        var d = field.getDefinition();
        var source = holder.getSource(d);
        boolean detect = !autoDetectOnly || d.autoDetect(side);
        if ((!detect || !field.mustDetect()) && field.isChanged(source)) return true;
        return detect && field.detectChange(side, source, autoDetectOnly);
    }

    // Nested holder codecs call writeToNetworkBuffer on their own managers. Keep the
    // snapshot scope across those calls without consuming any pending broadcast.
    private static final ThreadLocal<Set<FieldDataManager>> SNAPSHOT = new ThreadLocal<>();

    private static Set<FieldDataManager> snapshotStack() {
        var active = SNAPSHOT.get();
        if (active == null) {
            active = new ReferenceOpenHashSet<>(4);
            SNAPSHOT.set(active);
        }
        return active;
    }

    /** Writes a full payload for one observer without consuming pending broadcasts. */
    public void writeNetworkSnapshot(LogicalSide side, FriendlyByteBuf buf) {
        var active = snapshotStack();
        if (!active.add(this)) return;
        try {
            var fields = side.isBoth() ? allFields : side.isServer() ? syncToClientFields : syncToServerFields;
            // A joining observer can see an edit that reverts before the next tracked tick.
            // Detect it once for the whole tree, without acknowledging any pending broadcast.
            if (side == LogicalSide.SERVER && active.size() == 1) updateFieldDirtyFlags(side, true);
            holder.writeCustomSyncData(buf, true);
            for (int i = 0; i < fields.length; i++) {
                var field = fields[i];
                buf.writeVarInt(i);
                field.writeSnapshot(side, holder.getSource(field.getDefinition()), buf);
            }
        } finally {
            // Reuse the empty set on the next snapshot, never retain the holder.
            active.remove(this);
        }
    }

    /**
     * Writes the sync payload into {@code buf} — the buffer the caller already owns, typically the packet
     * being encoded, so the bytes are never copied through a {@code byte[]}.
     *
     * <p>The payload is a {@code VarInt} field index followed by that field's bytes, repeated; the
     * caller frames it however the packet needs (see
     * {@link com.gto.datasynclib.util.ByteBufUtil#writePayload(io.netty.buffer.ByteBuf,
     * java.util.function.Consumer)} and its {@code writeBigPayload} sibling). A re-entrant call writes
     * nothing, so a field codec may ask its holder for a nested payload without recursion problems.</p>
     *
     * @param side     the logical side deciding which field set is serialized ({@code SERVER} writes the
     *                 {@code @SyncToClient} fields, {@code CLIENT} the {@code @SyncToServer} ones)
     * @param buf      the buffer to write into
     * @param writeAll {@code true} to write every field of that set, {@code false} to write only the
     *                 fields detected as changed. After the first server sync, full writes may
     *                 target a single observer and must preserve pending broadcasts.
     */
    public void writeToNetworkBuffer(LogicalSide side, FriendlyByteBuf buf, boolean writeAll) {
        writeToNetworkBuffer(side, buf, writeAll, false);
    }

    /** A broadcast reaches all current watchers and acknowledges even a full update. */
    public void writeToNetworkBuffer(LogicalSide side, FriendlyByteBuf buf, boolean writeAll, boolean broadcast) {
        if (writeAll) {
            var active = SNAPSHOT.get();
            if ((active != null && !active.isEmpty()) || (!broadcast && side == LogicalSide.SERVER && sentToClient)) {
                writeNetworkSnapshot(side, buf);
                return;
            }
        }
        if (writing) return;
        writing = true;
        try {
            final var fields = side.isBoth() ? allFields : side.isServer() ? syncToClientFields : syncToServerFields;
            if (writeAll && !broadcast && side == LogicalSide.SERVER) updateFieldDirtyFlags(side, true);
            holder.writeCustomSyncData(buf, writeAll);
            byte direction = side.isServer() ? TO_CLIENT : TO_SERVER;
            int start = 0;
            if (!writeAll && !side.isBoth() && candidateDirection == direction && !updating) {
                long pending = candidates;
                while (pending != 0 && candidateDirection == direction) {
                    int i = Long.numberOfTrailingZeros(pending);
                    writeField(fields[i], i, side, buf, false);
                    pending &= pending - 1;
                    start = i + 1;
                }
                // A codec may have marked a later field. Resume in wire order if invalidated.
                if (candidateDirection == direction) start = fields.length;
            }
            for (int i = start; i < fields.length; i++) {
                writeField(fields[i], i, side, buf, writeAll);
            }
            changed = false; // Only clear after successful serialization
            if (side == LogicalSide.SERVER) sentToClient = true;
        } finally {
            writing = false;
        }
    }

    private void writeField(DataField<?> field, int index, LogicalSide side, FriendlyByteBuf buf, boolean writeAll) {
        var source = holder.getSource(field.getDefinition());
        if (!writeAll && !field.isChanged(source)) return;
        buf.writeVarInt(index);
        field.writeToBuffer(side, source, buf, writeAll || !field.getDefinition().autoDetect(side));
        field.clearChanged(source);
    }

    /**
     * Reads the sync payload written by
     * {@link #writeToNetworkBuffer(LogicalSide, FriendlyByteBuf, boolean)} from {@code buf} and applies it.
     *
     * <p>The method consumes the payload to the end of the buffer's readable region, so hand it a buffer
     * — a packet buffer, or a
     * {@link io.netty.buffer.ByteBuf#readSlice(int) slice} of one, which shares the parent's
     * {@code byte[]} — that holds exactly this payload. A field whose {@code scheduleUpdate = true} asks
     * the holder for a {@link IFieldDataHolder#scheduleUpdate(LogicalSide) scheduleUpdate} once the
     * payload has been applied.</p>
     *
     * @param side the logical side being read ({@code CLIENT} reads the {@code @SyncToClient} fields,
     *             {@code SERVER} the {@code @SyncToServer} ones)
     * @param buf  the buffer to read from
     * @throws IndexOutOfBoundsException when a field index does not belong to that side's field set
     */
    public void readFromNetworkBuffer(LogicalSide side, FriendlyByteBuf buf) {
        final var fields = side.isBoth() ? allFields : side.isClient() ? syncToClientFields : syncToServerFields;
        holder.readCustomSyncData(buf);
        boolean update = false;
        while (buf.readableBytes() > 0) {
            var index = buf.readVarInt();
            if (index < 0 || index >= fields.length) {
                throw new IndexOutOfBoundsException("Field index " + index + " out of bounds. Expected 0-" + (fields.length - 1) + " for holder " + holder.getClass().getName());
            }
            var f = fields[index];
            var d = f.getDefinition();
            f.readFromBuffer(side, holder.getSource(d), buf);
            if (d.scheduleUpdate(side)) {
                update = true;
            }
        }
        if (update) holder.scheduleUpdate(side);
    }

    /**
     * Writes only the given fields into {@code buf}, back to back — the "send these fields now" entry
     * point next to the full {@link #writeToNetworkBuffer(LogicalSide, FriendlyByteBuf, boolean)}.
     *
     * <p>Unlike the full payload this carries no {@code VarInt} field index and no custom sync data:
     * both sides name the same fields in the same order, so the payload is just their values. That
     * makes it the compact form for a caller that knows exactly what it wants to push (a progress
     * value, a GUI field) — and it means the field lists have to match: a different list on the
     * receiving side reads the values into the wrong fields instead of failing.</p>
     *
     * <p>Change tracking is not involved: the listed fields are written whether or not they are
     * flagged as changed, and no flag is cleared, so the incremental path can still send them to its
     * own audience. Nothing is written for a field whose value is absent (a null nested holder), on
     * either side, so the payload stays symmetric as long as both sides agree on which of the listed
     * fields are null.</p>
     *
     * <p>A re-entrant call writes nothing, exactly like the full-payload method, so a field codec may
     * ask its holder for a nested payload without recursion problems. The caller frames the payload:
     * hand the receiver a slice of this buffer (see
     * {@link com.gto.datasynclib.util.ByteBufUtil#writePayload(io.netty.buffer.ByteBuf,
     * java.util.function.Consumer)} for a {@code short} length prefix, {@code writeBigPayload} for an
     * {@code int} one) rather than copying it into a {@code byte[]}.</p>
     *
     * @param side   the logical side the values are written for
     * @param buf    the buffer to write into
     * @param fields the definitions of the fields to write, in payload order
     * @throws IllegalArgumentException when a definition is not managed by this manager
     */
    public void writeFieldsToBuffer(LogicalSide side, FriendlyByteBuf buf, DataFieldDefinition<?>... fields) {
        if (writing) return;
        var active = snapshotStack();
        if (!active.add(this)) return;
        try {
            for (var field : fields) {
                var f = fieldFor(field);
                if (f == null) throw ReflectUtil.createFieldNotFoundException(field.key);
                f.writeSnapshot(side, holder.getSource(field), buf);
            }
        } finally {
            active.remove(this);
        }
    }

    /**
     * The field-name form of {@link #writeFieldsToBuffer(LogicalSide, FriendlyByteBuf,
     * DataFieldDefinition[])}.
     *
     * @param fields the field names (as declared, or their {@code @SaveToDisk(key = ...)} overrides)
     * @throws IllegalArgumentException when the class has no managed field of one of those names
     */
    public void writeFieldsToBuffer(LogicalSide side, FriendlyByteBuf buf, String... fields) {
        var definitions = new DataFieldDefinition<?>[fields.length];
        for (int i = 0; i < fields.length; i++) {
            var definition = getFieldDefinition(fields[i]);
            if (definition == null) throw ReflectUtil.createFieldNotFoundException(fields[i]);
            definitions[i] = definition;
        }
        writeFieldsToBuffer(side, buf, definitions);
    }

    /**
     * Reads and applies a payload written by {@link #writeFieldsToBuffer(LogicalSide, FriendlyByteBuf,
     * DataFieldDefinition[])}.
     *
     * <p>The values are positional: the fields are read in the given order, so that order must be the
     * write side's. Hand this method a buffer — the packet's own, or a
     * {@link io.netty.buffer.ByteBuf#readSlice(int) slice} of one, which shares the parent's
     * {@code byte[]} — holding exactly this payload. Listeners fire as they do on the full path, and a
     * field with {@code scheduleUpdate = true} asks the holder for one
     * {@link IFieldDataHolder#scheduleUpdate(LogicalSide) scheduleUpdate} once the payload has been
     * applied.</p>
     *
     * @param side   the logical side being read ({@code CLIENT} reads the {@code @SyncToClient}
     *               fields, {@code SERVER} the {@code @SyncToServer} ones)
     * @param buf    the buffer to read from
     * @param fields the definitions of the fields to read, in the order they were written
     * @throws IllegalArgumentException when a definition is not managed by this manager
     */
    public void readFieldsFromBuffer(LogicalSide side, FriendlyByteBuf buf, DataFieldDefinition<?>... fields) {
        boolean update = false;
        for (var field : fields) {
            var f = fieldFor(field);
            if (f == null) throw ReflectUtil.createFieldNotFoundException(field.key);
            f.readFromBuffer(side, holder.getSource(field), buf);
            if (field.scheduleUpdate(side)) {
                update = true;
            }
        }
        if (update) holder.scheduleUpdate(side);
    }

    /**
     * The field-name form of {@link #readFieldsFromBuffer(LogicalSide, FriendlyByteBuf,
     * DataFieldDefinition[])}.
     *
     * @param fields the field names (as declared, or their {@code @SaveToDisk(key = ...)} overrides)
     * @throws IllegalArgumentException when the class has no managed field of one of those names
     */
    public void readFieldsFromBuffer(LogicalSide side, FriendlyByteBuf buf, String... fields) {
        var definitions = new DataFieldDefinition<?>[fields.length];
        for (int i = 0; i < fields.length; i++) {
            var definition = getFieldDefinition(fields[i]);
            if (definition == null) throw ReflectUtil.createFieldNotFoundException(fields[i]);
            definitions[i] = definition;
        }
        readFieldsFromBuffer(side, buf, definitions);
    }

    /**
     * Serializes one field for disk persistence, on the native carrier.
     *
     * <p>The definition form of {@link #writeFieldToValue(String, ValueOps)}: the definition is the
     * instance the scan produced, so a consumer of an extension annotation can write the field it
     * was given without going back to the field's name.</p>
     *
     * @param field the definition of the field to write
     * @param ops   the carrier to build the value with
     * @return the field's value, {@link DataField#NOT_PERSISTED} when it was skipped, or an explicit
     * null value
     */
    @NotNull
    public Object writeFieldToValue(DataFieldDefinition<?> field, @NotNull ValueOps ops) {
            var f = fieldFor(field);
            if (f != null) return f.writeToValue(holder.getSource(field), ops);
        throw ReflectUtil.createFieldNotFoundException(field.key);
    }

    /**
     * Reads one field back from a carrier value — the counterpart of
     * {@link #writeFieldToValue(DataFieldDefinition, ValueOps)}.
     *
     * @param data  the carrier value the field was written as
     * @param ops   the carrier the value came from
     * @param field the definition of the field to read
     */
    public void readFieldFromValue(@NotNull Object data, @NotNull ValueOps ops, DataFieldDefinition<?> field) {
            var f = fieldFor(field);
            if (f != null) {
                f.readFromValue(holder.getSource(field), data, ops);
                return;
            }
        throw ReflectUtil.createFieldNotFoundException(field.key);
    }

    /**
     * Serializes the given fields into a carrier string map, skipping the ones that have nothing to
     * store ({@link DataField#NOT_PERSISTED}) and the explicit nulls of fields that do not
     * {@code saveEmpty}.
     *
     * @param ops    the carrier to build the map with
     * @param fields the definitions of the fields to write
     * @return the map, or the carrier's null value when no field contributed
     */
    @NotNull
    public Object writeFieldsToValue(@NotNull ValueOps ops, DataFieldDefinition<?>... fields) {
        Map<String, Object> data = new HashMap<>(fields.length + 4);
        for (var field : fields) {
            var f = fieldFor(field);
            if (f == null) throw ReflectUtil.createFieldNotFoundException(field.key);
            var result = f.writeToValue(holder.getSource(field), ops);
            if (result == DataField.NOT_PERSISTED) continue;
            if (!ops.isNull(result) || field.saveEmpty) data.put(field.key, result);
        }
        return data.isEmpty() ? ops.createNull() : ops.createStringMap(data);
    }

    /**
     * Reads the given fields back from a carrier string map; an absent key leaves the field alone.
     *
     * <p>An absent payload — the carrier's null value the matching write method produces when
     * nothing was stored — is a no-op rather than an error: there is nothing to read.</p>
     *
     * @param data   the carrier value produced by {@link #writeFieldsToValue(ValueOps,
     *               DataFieldDefinition[])}
     * @param ops    the carrier the value came from
     * @param fields the definitions of the fields to read
     */
    public void readFieldsFromValue(@NotNull Object data, @NotNull ValueOps ops, DataFieldDefinition<?>... fields) {
        if (ops.isNull(data)) return;
        var map = ops.getStringMap(data);
        for (var field : fields) {
            var value = map.get(field.key);
            if (value == null) continue;
            var f = fieldFor(field);
            if (f == null) throw ReflectUtil.createFieldNotFoundException(field.key);
            f.readFromValue(holder.getSource(field), value, ops);
        }
    }


    /**
     * Serializes one field for disk persistence, on the native carrier.
     *
     * @param field the field name (as declared, or its {@code @SaveToDisk(key = ...)} override)
     * @return the field's value, {@code null} for an explicit null, or {@link DataField#NOT_PERSISTED}
     */
    @NotNull
    public Object writeFieldToValue(String field, @NotNull ValueOps ops) {
        var d = storage.definitionMap.get(field);
        if (d != null) {
            var f = fieldFor(d);
            if (f != null) return f.writeToValue(holder.getSource(d), ops);
        }
        throw ReflectUtil.createFieldNotFoundException(field);
    }

    /**
     * Reads one field back from a carrier value — the counterpart of
     * {@link #writeFieldToValue(String, ValueOps)}.
     */
    public void readFieldFromValue(@NotNull Object data, @NotNull ValueOps ops, String field) {
        var d = storage.definitionMap.get(field);
        if (d != null) {
            var f = fieldFor(d);
            if (f != null) {
                f.readFromValue(holder.getSource(d), data, ops);
                return;
            }
        }
        throw ReflectUtil.createFieldNotFoundException(field);
    }

    /**
     * Serializes the named fields into a carrier string map, skipping the ones that have nothing to
     * store ({@link DataField#NOT_PERSISTED}) and the explicit nulls of fields that do not
     * {@code saveEmpty}.
     *
     * @param ops    the carrier to build the map with
     * @param fields the field names (as declared, or their {@code @SaveToDisk(key = ...)} override)
     * @return the map, or the carrier's null value when no field contributed
     */
    @NotNull
    public Object writeFieldsToValue(@NotNull ValueOps ops, String... fields) {
        Map<String, Object> data = new HashMap<>(fields.length + 4);
        for (var field : fields) {
            var d = storage.definitionMap.get(field);
            if (d == null) throw ReflectUtil.createFieldNotFoundException(field);
            var f = fieldFor(d);
            if (f == null) throw ReflectUtil.createFieldNotFoundException(field);
            var result = f.writeToValue(holder.getSource(d), ops);
            if (result == DataField.NOT_PERSISTED) continue;
            if (!ops.isNull(result) || d.saveEmpty) data.put(d.key, result);
        }
        return data.isEmpty() ? ops.createNull() : ops.createStringMap(data);
    }

    /**
     * Reads the named fields back from a carrier string map; an absent key leaves the field alone.
     *
     * <p>An absent payload — the carrier's null value {@link #writeFieldsToValue(ValueOps, String[])}
     * produces when nothing was stored — is a no-op rather than an error: there is nothing to read.</p>
     *
     * @param data   the carrier value produced by {@link #writeFieldsToValue(ValueOps, String[])}
     * @param ops    the carrier the value came from
     * @param fields the field names (as declared, or their {@code @SaveToDisk(key = ...)} override)
     */
    public void readFieldsFromValue(@NotNull Object data, @NotNull ValueOps ops, String... fields) {
        if (ops.isNull(data)) return;
        var map = ops.getStringMap(data);
        for (var field : fields) {
            var d = storage.definitionMap.get(field);
            if (d == null) throw ReflectUtil.createFieldNotFoundException(field);
            var value = map.get(d.key);
            if (value == null) continue;
            var f = fieldFor(d);
            if (f == null) throw ReflectUtil.createFieldNotFoundException(field);
            f.readFromValue(holder.getSource(d), value, ops);
        }
    }

    /**
     * Serializes every {@code @SaveToDisk} field (plus the holder's custom save data) into a carrier
     * string map — the form a save file holds, and the one
     * {@link com.gto.datasynclib.datastream.codec.JavaValueOps#toBytes(Object)} turns into bytes.
     *
     * <p>Fields are written in definition order, which is sorted by storage key: a save is therefore
     * byte-for-byte reproducible, where the Data-era map was a hash map.</p>
     *
     * @return the map, or the carrier's null value when there is nothing to write
     */
    @NotNull
    public Object writeToValue(@NotNull ValueOps ops) {
        return writeToValue(ops, saveFields);
    }

    /**
     * Encodes a disk save using the ordinary JavaValueOps string-map format. Only the
     * custom hook needs a map. Buffer field results once so the entry count is known
     * before encoding, even when defaults are omitted or a custom key is overwritten.
     */
    public byte[] writeSaveBytes(JavaValueOps ops) {
        if (getClass() != FieldDataManager.class) return ops.toBytes(writeToValue(ops));
        var custom = new HashMap<String, Object>(4);
        holder.writeCustomSaveData(custom, ops);
        var values = new Object[saveFields.length];
        int count = 0;
        for (int i = 0; i < saveFields.length; i++) {
            var field = saveFields[i];
            var d = field.getDefinition();
            var value = field.writeToValue(holder.getSource(d), ops);
            if (value == DataField.NOT_PERSISTED || (!d.saveEmpty && ops.isNull(value))) continue;
            if (!custom.isEmpty()) custom.remove(d.key);
            values[i] = value == null ? ops.createNull() : value;
            count++;
        }
        count += custom.size();
        if (count == 0) return new byte[]{ValueOps.Type.NULL};
        var buf = Unpooled.buffer(64 + Math.min(count, 512) * 24);
        try {
            buf.writeByte(ValueOps.Type.STRING_MAP);
            VarInts.write(buf, count);
            for (int i = 0; i < values.length; i++) {
                if (values[i] == null) continue;
                buf.writeBytes(storage.encodedSaveKeys[i]);
                ops.writeValue(values[i], buf);
            }
            if (!custom.isEmpty()) custom.forEach((key, value) -> {
                JavaValueOps.writeString(buf, key);
                ops.writeValue(value, buf);
            });
            return io.netty.buffer.ByteBufUtil.getBytes(buf);
        } finally {
            buf.release();
        }
    }

    /**
     * The {@link #writeToValue(ValueOps)} of every managed field, including the ones that are
     * only {@code @AddToManager} and therefore never saved by the incremental path.
     */
    @NotNull
    public Object writeAllToValue(@NotNull ValueOps ops) {
        return writeToValue(ops, allFields);
    }

    private Object writeToValue(ValueOps ops, DataField<?>[] fields) {
        // one table that fits the fields plus a few custom entries without resizing. The map is only a
        // carrier for the writer: it is handed back as is.
        Map<String, Object> data = new HashMap<>(fields.length + 4);
        holder.writeCustomSaveData(data, ops);
        for (var field : fields) {
            var d = field.getDefinition();
            // always through the holder: a ChildFieldDataHolder overrides getSource to hand back the
            // sub-object it wraps, so "the definition has no source chain" does not mean the holder
            // itself owns the field
            var result = field.writeToValue(holder.getSource(d), ops);
            if (result == DataField.NOT_PERSISTED) continue;
            if (!ops.isNull(result) || d.saveEmpty) data.put(d.key, result);
        }
        return data.isEmpty() ? ops.createNull() : ops.createStringMap(data);
    }

    /**
     * Restores the {@code @SaveToDisk} fields from {@link #writeToValue(ValueOps)}.
     */
    public void readFromValue(@NotNull Object data, @NotNull ValueOps ops) {
        readFromValue(data, ops, saveFields);
    }

    /**
     * Restores every managed field from {@link #writeAllToValue(ValueOps)}.
     */
    public void readAllFromValue(@NotNull Object data, @NotNull ValueOps ops) {
        readFromValue(data, ops, allFields);
    }

    private void readFromValue(Object data, ValueOps ops, DataField<?>[] fields) {
        // an absent payload is "nothing was stored", not a malformed map
        if (ops.isNull(data)) return;
        var map = ops.getStringMap(data);
        holder.readCustomSaveData(map, ops);
        for (var field : fields) {
            var d = field.getDefinition();
            var value = map.get(d.key);
            if (value == null) continue;
            field.readFromValue(holder.getSource(d), value, ops);
        }
    }
}
