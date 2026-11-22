package com.gto.datasynclib.datastream.codec;

import com.gto.datasynclib.util.NbtUtil;
import com.mojang.serialization.DataResult;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.nbt.*;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The <strong>NBT carrier</strong>: a {@link ValueOps} whose values are {@link Tag}s, so a value a
 * codec produces can be stored in NBT as it is.
 *
 * <p>The carrier is the tag itself — a scalar is its numeric or string tag, a map is a
 * {@link CompoundTag}, a primitive array is the matching array tag. Two things NBT cannot express
 * directly are shaped by this carrier:</p>
 *
 * <h3>Lists are index maps</h3>
 * <p>An NBT {@link ListTag} holds one element type only, while the carrier's list is a
 * {@code List<Object>} whose elements may be of different types — a field written as {@code [int,
 * string]} has no {@code ListTag} form. A list is therefore a {@link CompoundTag} keyed by its index
 * as a decimal string, in order:</p>
 * <pre>{@code
 * [1, "two", {x: 3}]  ->  {"0": 1, "1": "two", "2": {x: 3}}
 * }</pre>
 * <p>Nothing extra marks the compound: a compound whose keys are exactly {@code "0"} to
 * {@code "n-1"} is read as a list, which keeps the stored form exactly the one a person reads — no
 * second reserved key per list. A {@link ListTag} is still accepted on the way in, and
 * {@link #getList(Object)} returns its elements, so a list a mod built as a tag can be read too.
 * The cost of the convention is that a map whose keys happen to be exactly {@code "0"} …
 * {@code "n-1"} is also a list by that rule; the codec that wrote the value decides which getter
 * reads it back, and both read the same compound.</p>
 *
 * <h3>Absence and custom payloads</h3>
 * <p>NBT has no null value and no {@code EndTag} slot inside a compound, so absence travels as a
 * reserved compound, {@code {"$null": 1b}}. A custom payload — a value registered with
 * {@link CustomTypes} — travels as {@code {"$custom": <id>, "$payload": <tag>}}, where a tag-mode
 * payload's third entry is the tag its codec writes for NBT (an NBT compound stays a compound, a
 * JSON value converts), and a binary-mode payload's is its {@code ByteArrayTag} of bytes. The keys
 * starting with {@code $} are the carrier's reserved names.</p>
 *
 * <h3>Weak typing</h3>
 * <p>NBT has one {@code ByteTag} for both a byte and a boolean, one {@code StringTag} for a string
 * and a one-character char, and a compound for all three map types, so the {@code isXxx} predicates
 * overlap exactly as they do on the JSON carrier and the {@code getXxx} readers coerce what they
 * can (an {@code IntTag} in byte range reads as a byte, an integral {@code DoubleTag} as an int).
 * {@link #getTypeId(Object)} names the closest exact type; a codec's own declared type is what
 * restores the precise one.</p>
 *
 * <h3>The byte form</h3>
 * <p>{@link #writeValue(Object, ByteBuf)} writes the tag as NBT writes it — the tag-type byte, then
 * the name and body — so {@link #toBytes(Object)} is an ordinary NBT tag stream and
 * {@link #fromBytes(byte[])} reads one back. That is what makes this carrier usable both through
 * {@link ValueCodec} (a holder's fields as one compound) and through a bare {@link ByteBuf}.</p>
 *
 * <h3>Example</h3>
 * <pre>{@code
 * var nbt = NbtValueOps.INSTANCE.toNbt(manager.writeToValue(NbtValueOps.INSTANCE));
 * // {energy: 1234567, machineId: "gtceu.machine.electric_furnace", counters: ["crafted", 12, ...]}
 * manager.readFromValue(nbt, NbtValueOps.INSTANCE);
 * }</pre>
 *
 * <p>The carrier is stateless apart from its data version, so {@link #INSTANCE} is the whole
 * implementation; {@link #create(int)} builds one that reports a different
 * {@link #dataVersion()}.</p>
 */
public final class NbtValueOps implements ValueOps {

    /**
     * The carrier with data version {@code 0}.
     */
    public static final NbtValueOps INSTANCE = create(0);

    /**
     * The reserved key of the absent value, {@code {"$null": 1b}}.
     */
    private static final String NULL_KEY = "$null";

    /**
     * The reserved key holding a custom payload's type id.
     */
    private static final String CUSTOM_ID_KEY = "$custom";

    /**
     * The reserved key holding a custom payload's tag.
     */
    private static final String CUSTOM_PAYLOAD_KEY = "$payload";

    /**
     * The shared {@link #createNull()} value — a compound of one marker entry, which is what lets a
     * null element sit inside a compound instead of the {@code EndTag} NBT has no slot for.
     */
    private static final CompoundTag NULL_TAG = nullTag();

    private final int dataVersion;

    private NbtValueOps(int dataVersion) {
        this.dataVersion = dataVersion;
    }

    /**
     * A carrier that reports {@code dataVersion} from {@link #dataVersion()}, the way
     * {@link JavaValueOps#create(int)} does.
     */
    public static NbtValueOps create(int dataVersion) {
        return new NbtValueOps(dataVersion);
    }

    private static CompoundTag nullTag() {
        var tag = new CompoundTag();
        tag.putByte(NULL_KEY, (byte) 1);
        return tag;
    }

    @Override
    public int dataVersion() {
        return dataVersion;
    }

    // ==================== The NBT form ====================

    /**
     * The tag for {@code value}: the value itself if it already is a {@link Tag}, the tag a plain
     * Java value becomes ({@code Integer}, {@code String}, {@code List}, {@code Map}, the primitive
     * arrays, …), or the payload of the {@link ValueConverters.Converter} registered for its class.
     *
     * @throws IllegalArgumentException if the value is none of those — this carrier has no SELF
     *                                  fallback, so an unregistered class cannot be stored
     */
    public Tag toNbt(Object value) {
        return element(value);
    }

    /**
     * The tag for an already built value, or {@code null} when the value has no tag form.
     */
    @Nullable
    public Tag toNbtOrNull(Object value) {
        return elementOrNull(value);
    }

    // ==================== Binary form ====================

    /**
     * Writes one value as an NBT tag: the tag-type byte, then the name and body
     * {@link NbtUtil#write(Tag, ByteBuf)} writes. That is the exact serialization NBT itself uses, so
     * what {@link #toBytes(Object)} produces can be read by any NBT reader, and
     * {@link #readValue(ByteBuf)} reads one back without a frame around it.
     */
    @Override
    public void writeValue(Object value, ByteBuf stream) {
        var tag = element(value);
        stream.writeByte(tag.getId());
        if (!(tag instanceof EndTag)) NbtUtil.write(tag, stream);
    }

    /**
     * Reads a {@link #writeValue(Object, ByteBuf)} payload back.
     */
    @Override
    public Tag readValue(ByteBuf stream) {
        var id = stream.readByte();
        if (id == Tag.TAG_END) return EndTag.INSTANCE;
        return NbtUtil.read(id, stream);
    }

    /**
     * The payload is the tag's own serialization, so its size follows the tag: a compound is its
     * entries, a list its elements, a scalar a few bytes. Deliberately pessimistic and capped.
     */
    @Override
    public int initialCapacity(Object value) {
        var tag = elementOrNull(value);
        return tag == null ? 256 : capacityHint(tag);
    }

    private static int capacityHint(Tag tag) {
        final int limit = 64;
        return switch (tag) {
            case CompoundTag compound -> 32 + Math.min(compound.size(), limit) * 16;
            case ListTag list -> 16 + Math.min(list.size(), limit) * 16;
            case StringTag string -> 16 + string.getAsString().length() * 2;
            case ByteArrayTag bytes -> 8 + bytes.getAsByteArray().length;
            case IntArrayTag ints -> 8 + ints.getAsIntArray().length * 4;
            case LongArrayTag longs -> 8 + longs.getAsLongArray().length * 8;
            default -> 32;
        };
    }

    // ==================== Type inspection ====================

    @Override
    public boolean isNull(Object data) {
        // a Java null and the library's Null marker are accepted, as in every carrier
        return data == null || data == Null.INSTANCE || data == EndTag.INSTANCE
                || data instanceof CompoundTag compound && isNullTag(compound);
    }

    @Override
    public boolean isBoolean(Object data) {
        return data instanceof ByteTag tag && (tag.getAsByte() == 0 || tag.getAsByte() == 1);
    }

    @Override
    public boolean isByte(Object data) {
        return integralInRange(data, Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    @Override
    public boolean isShort(Object data) {
        return integralInRange(data, Short.MIN_VALUE, Short.MAX_VALUE);
    }

    @Override
    public boolean isChar(Object data) {
        return data instanceof StringTag string && string.getAsString().length() == 1;
    }

    @Override
    public boolean isInt(Object data) {
        return integralInRange(data, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public boolean isLong(Object data) {
        return integralInRange(data, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Override
    public boolean isFloat(Object data) {
        return data instanceof NumericTag;
    }

    @Override
    public boolean isDouble(Object data) {
        return data instanceof NumericTag;
    }

    @Override
    public boolean isString(Object data) {
        return data instanceof StringTag;
    }

    @Override
    public boolean isByteArray(Object data) {
        return arrayOf(data, Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    @Override
    public boolean isIntArray(Object data) {
        return arrayOf(data, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public boolean isLongArray(Object data) {
        return arrayOf(data, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Override
    public boolean isList(Object data) {
        return data instanceof ListTag || data instanceof CompoundTag compound && isIndexed(compound);
    }

    @Override
    public boolean isStringMap(Object data) {
        return data instanceof CompoundTag compound && !isNullTag(compound) && !isCustom(compound);
    }

    @Override
    public boolean isIntMap(Object data) {
        return data instanceof CompoundTag compound && !isNullTag(compound) && !isCustom(compound)
                && objectOf(compound, false);
    }

    @Override
    public boolean isLongMap(Object data) {
        return data instanceof CompoundTag compound && !isNullTag(compound) && !isCustom(compound)
                && objectOf(compound, true);
    }

    @Override
    public boolean isSelf(Object data) {
        return getTypeId(data) == Type.SELF;
    }

    @Override
    public boolean isCustom(Object data) {
        return data instanceof CompoundTag compound && isCustom(compound);
    }

    @Override
    public int getCustomId(Object data) {
        if (data instanceof CompoundTag compound) {
            var id = customId(compound);
            if (id != null) return id;
        }
        throw notA("a custom value", data);
    }

    @Override
    public byte getTypeId(Object data) {
        return switch (data) {
            case null -> Type.NULL;
            case Null ignored -> Type.NULL;
            case EndTag ignored -> Type.NULL;
            case CompoundTag compound -> {
                if (isNullTag(compound)) yield Type.NULL;
                if (isCustom(compound)) yield Type.CUSTOM;
                // a compound keyed "0"…"n-1" is the list shape — see the class documentation
                if (isIndexed(compound)) yield Type.LIST;
                yield Type.STRING_MAP;
            }
            case ListTag ignored -> Type.LIST;
            case ByteArrayTag ignored -> Type.BYTE_ARRAY;
            case IntArrayTag ignored -> Type.INT_ARRAY;
            case LongArrayTag ignored -> Type.LONG_ARRAY;
            case StringTag ignored -> Type.STRING;
            case ByteTag ignored -> Type.BYTE;
            case ShortTag ignored -> Type.SHORT;
            case IntTag ignored -> Type.INT;
            case LongTag ignored -> Type.LONG;
            case FloatTag ignored -> Type.FLOAT;
            case DoubleTag ignored -> Type.DOUBLE;
            // a plain Java value is classified directly — getTypeId must not build a tag to name one
            case Boolean ignored -> Type.BYTE;
            case Character ignored -> Type.STRING;
            case Byte ignored -> Type.BYTE;
            case Short ignored -> Type.SHORT;
            case Integer ignored -> Type.INT;
            case Long ignored -> Type.LONG;
            case Float ignored -> Type.FLOAT;
            case Double ignored -> Type.DOUBLE;
            case String ignored -> Type.STRING;
            case byte[] ignored -> Type.BYTE_ARRAY;
            case int[] ignored -> Type.INT_ARRAY;
            case long[] ignored -> Type.LONG_ARRAY;
            case List<?> ignored -> Type.LIST;
            case Int2ObjectMap<?> ignored -> Type.INT_MAP;
            case Long2ObjectMap<?> ignored -> Type.LONG_MAP;
            case Map<?, ?> ignored -> Type.STRING_MAP;
            // a value only a converter can carry: name the payload it produces, else SELF
            default -> {
                var converted = elementOrNull(data);
                yield converted == null ? Type.SELF : getTypeId(converted);
            }
        };
    }

    // ==================== Creation ====================

    @Override
    public CompoundTag createNull() {
        return NULL_TAG;
    }

    @Override
    public ByteTag createBoolean(boolean value) {
        return ByteTag.valueOf((byte) (value ? 1 : 0));
    }

    @Override
    public ByteTag createByte(byte value) {
        return ByteTag.valueOf(value);
    }

    @Override
    public ShortTag createShort(short value) {
        return ShortTag.valueOf(value);
    }

    @Override
    public StringTag createChar(char value) {
        // a one-character string: NBT has no char, and a number would read back as a number
        return StringTag.valueOf(String.valueOf(value));
    }

    @Override
    public IntTag createInt(int value) {
        return IntTag.valueOf(value);
    }

    @Override
    public LongTag createLong(long value) {
        return LongTag.valueOf(value);
    }

    @Override
    public FloatTag createFloat(float value) {
        return FloatTag.valueOf(value);
    }

    @Override
    public DoubleTag createDouble(double value) {
        return DoubleTag.valueOf(value);
    }

    @Override
    public StringTag createString(String value) {
        return StringTag.valueOf(value);
    }

    @Override
    public ByteArrayTag createByteArray(byte[] value) {
        return new ByteArrayTag(value);
    }

    @Override
    public IntArrayTag createIntArray(int[] value) {
        return new IntArrayTag(value);
    }

    @Override
    public LongArrayTag createLongArray(long[] value) {
        return new LongArrayTag(value);
    }

    /**
     * A list as a compound keyed by index — the one representation a mixed list has, see the class
     * documentation. Empty too: no {@code ListTag} is ever built here, so the shape does not depend
     * on the element types.
     */
    @Override
    public CompoundTag createList(List<Object> elements) {
        var compound = new CompoundTag();
        for (int i = 0; i < elements.size(); i++) {
            compound.put(index(i), element(elements.get(i)));
        }
        return compound;
    }

    @Override
    public CompoundTag createStringMap(Map<String, Object> entries) {
        var compound = new CompoundTag();
        entries.forEach((key, value) -> compound.put(key, element(value)));
        return compound;
    }

    @Override
    public CompoundTag createIntMap(Int2ObjectMap<Object> entries) {
        var compound = new CompoundTag();
        entries.forEach((key, value) -> compound.put(Integer.toString(key), element(value)));
        return compound;
    }

    @Override
    public CompoundTag createLongMap(Long2ObjectMap<Object> entries) {
        var compound = new CompoundTag();
        entries.forEach((key, value) -> compound.put(Long.toString(key), element(value)));
        return compound;
    }

    @Override
    public <V> CompoundTag createCustom(CustomTypes.Type<V> type, V value) {
        var compound = new CompoundTag();
        compound.putInt(CUSTOM_ID_KEY, type.id());
        if (type.isTag()) {
            compound.put(CUSTOM_PAYLOAD_KEY, encode(type, value));
        } else {
            var buffer = Unpooled.buffer();
            try {
                type.write().accept(value, buffer);
                var bytes = new byte[buffer.readableBytes()];
                buffer.readBytes(bytes);
                compound.put(CUSTOM_PAYLOAD_KEY, new ByteArrayTag(bytes));
            } finally {
                buffer.release();
            }
        }
        return compound;
    }

    /**
     * The payload of a tag payload's wrapper: what its codec writes for NBT, or an error naming the
     * type when the codec cannot produce an NBT tag (a payload that only exists in its own family).
     */
    private static <V> Tag encode(CustomTypes.Type<V> type, V value) {
        var codec = type.codec();
        if (codec == null) {
            throw new IllegalStateException("The tag payload type " + type.id() + " has no codec");
        }
        var encoded = codec.encodeStart(NbtOps.INSTANCE, value);
        return encoded.result().orElseThrow(() -> new IllegalArgumentException(
                "The tag payload of type " + type.id() + " cannot be written as NBT: " + message(encoded)));
    }

    private static String message(DataResult<?> result) {
        return result.error().map(DataResult.PartialResult::message).orElse("unknown error");
    }

    // ==================== Reads ====================

    @Override
    public boolean getBoolean(Object data) {
        if (data instanceof NumericTag) {
            return integral(data, "a boolean", 0, 1) == 1;
        }
        throw notA("a boolean", data);
    }

    @Override
    public byte getByte(Object data) {
        return (byte) integral(data, "a byte", Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    @Override
    public short getShort(Object data) {
        return (short) integral(data, "a short", Short.MIN_VALUE, Short.MAX_VALUE);
    }

    @Override
    public char getChar(Object data) {
        if (data instanceof StringTag string && string.getAsString().length() == 1) {
            return string.getAsString().charAt(0);
        }
        throw notA("a char (a one-character string)", data);
    }

    @Override
    public int getInt(Object data) {
        return (int) integral(data, "an int", Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public long getLong(Object data) {
        return integral(data, "a long", Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Override
    public float getFloat(Object data) {
        return (float) real(data, "a float");
    }

    @Override
    public double getDouble(Object data) {
        return real(data, "a double");
    }

    @Override
    public String getString(Object data) {
        if (data instanceof StringTag string) return string.getAsString();
        throw notA("a string", data);
    }

    @Override
    public byte[] getByteArray(Object data) {
        if (data instanceof ByteArrayTag bytes) return bytes.getAsByteArray();
        var ints = elementsOf(data, "a byte array");
        var bytes = new byte[ints.size()];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) integral(ints.get(i), "a byte", Byte.MIN_VALUE, Byte.MAX_VALUE);
        }
        return bytes;
    }

    @Override
    public int[] getIntArray(Object data) {
        if (data instanceof IntArrayTag ints) return ints.getAsIntArray();
        var elements = elementsOf(data, "an int array");
        var ints = new int[elements.size()];
        for (int i = 0; i < ints.length; i++) {
            ints[i] = (int) integral(elements.get(i), "an int", Integer.MIN_VALUE, Integer.MAX_VALUE);
        }
        return ints;
    }

    @Override
    public long[] getLongArray(Object data) {
        if (data instanceof LongArrayTag longs) return longs.getAsLongArray();
        var elements = elementsOf(data, "a long array");
        var longs = new long[elements.size()];
        for (int i = 0; i < longs.length; i++) {
            longs[i] = integral(elements.get(i), "a long", Long.MIN_VALUE, Long.MAX_VALUE);
        }
        return longs;
    }

    /**
     * A list as a {@code List}: a {@link ListTag} in its own order, or the index-keyed compound this
     * carrier writes. Either way the elements are the carrier's own tags, so this is the only copy
     * the shape forces.
     */
    @Override
    public List<Object> getList(Object data) {
        if (data instanceof ListTag list) {
            var elements = new ArrayList<Object>(list.size());
            for (var element : list) elements.add(element);
            return elements;
        }
        if (data instanceof CompoundTag compound && isIndexed(compound)) {
            var elements = new ArrayList<Object>(compound.size());
            for (int i = 0; i < compound.size(); i++) {
                elements.add(compound.get(index(i)));
            }
            return elements;
        }
        throw notA("a list", data);
    }

    @Override
    public Map<String, Object> getStringMap(Object data) {
        var compound = requireCompound(data, "a string map");
        var map = new LinkedHashMap<String, Object>(compound.size());
        compound.tags.forEach(map::put);
        return map;
    }

    @Override
    public Int2ObjectMap<Object> getIntMap(Object data) {
        var compound = requireCompound(data, "an int map");
        var map = new Int2ObjectOpenHashMap<Object>(compound.size());
        compound.tags.forEach((key, value) -> map.put(intKey(key), value));
        return map;
    }

    @Override
    public Long2ObjectMap<Object> getLongMap(Object data) {
        var compound = requireCompound(data, "a long map");
        var map = new Long2ObjectOpenHashMap<Object>(compound.size());
        compound.tags.forEach((key, value) -> map.put(longKey(key), value));
        return map;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <V> V getCustom(CustomTypes.Type<V> type, Object data) {
        var compound = requireCompound(data, "a custom value");
        var id = customId(compound);
        if (id == null) throw notA("a custom value", data);
        if (id != type.id()) {
            throw new IllegalArgumentException("The value is a custom payload of type " + id
                    + ", not the requested type " + type.id());
        }
        var payload = compound.get(CUSTOM_PAYLOAD_KEY);
        if (payload == null) {
            throw new IllegalArgumentException("The custom payload of type " + id + " has no payload");
        }
        if (type.isTag()) {
            var codec = type.codec();
            if (codec == null) {
                throw new IllegalStateException("The tag payload type " + id + " has no codec");
            }
            var decoded = codec.parse(NbtOps.INSTANCE, payload);
            return decoded.result().orElseThrow(() -> new IllegalArgumentException(
                    "The tag payload of type " + id + " cannot be read from NBT: " + message(decoded)));
        }
        if (!(payload instanceof ByteArrayTag bytes)) {
            throw notA("a byte-array payload", payload);
        }
        var buffer = Unpooled.wrappedBuffer(bytes.getAsByteArray());
        try {
            return (V) type.read().apply(buffer);
        } finally {
            buffer.release();
        }
    }

    // ==================== The carrier conversion ====================

    /**
     * The tag for {@code value}, or an error when it has none — an NBT carrier has no SELF fallback,
     * so an unregistered class cannot be stored.
     */
    private Tag element(Object value) {
        var tag = elementOrNull(value);
        if (tag != null) return tag;
        throw new IllegalArgumentException("A " + describe(value)
                + " is not an NBT value and no ValueConverters.Converter is registered for it;"
                + " register one, or store it with JavaValueOps");
    }

    /**
     * {@link #element(Object)} for a value that may have no tag form, {@code null} when it has none —
     * the callers that must ask rather than throw are {@link #getTypeId(Object)} (which reports
     * {@code SELF}) and {@link #element(Object)} itself.
     */
    @Nullable
    @SuppressWarnings("unchecked")
    private Tag elementOrNull(Object value) {
        return switch (value) {
            case null -> NULL_TAG;
            case Null ignored -> NULL_TAG;
            case EndTag ignored -> NULL_TAG;
            case Tag tag -> tag;
            case Boolean booleanValue -> createBoolean(booleanValue);
            case Character character -> createChar(character);
            case Byte byteValue -> createByte(byteValue);
            case Short shortValue -> createShort(shortValue);
            case Integer intValue -> createInt(intValue);
            case Long longValue -> createLong(longValue);
            case Float floatValue -> createFloat(floatValue);
            case Double doubleValue -> createDouble(doubleValue);
            case String string -> createString(string);
            case byte[] bytes -> createByteArray(bytes);
            case int[] ints -> createIntArray(ints);
            case long[] longs -> createLongArray(longs);
            case Int2ObjectMap<?> entries -> createIntMap((Int2ObjectMap<Object>) entries);
            case Long2ObjectMap<?> entries -> createLongMap((Long2ObjectMap<Object>) entries);
            // built in one pass: an intermediate map or list would be a second allocation and a second
            // walk for a tag that is copied anyway
            case Map<?, ?> entries -> {
                var compound = new CompoundTag();
                entries.forEach((key, entryValue) -> {
                    if (!(key instanceof String string)) {
                        throw new IllegalArgumentException("An NBT compound's keys are strings, not a "
                                + describeStatic(key));
                    }
                    compound.put(string, element(entryValue));
                });
                yield compound;
            }
            case List<?> elements -> {
                var compound = new CompoundTag();
                for (int i = 0; i < elements.size(); i++) {
                    compound.put(index(i), element(elements.get(i)));
                }
                yield compound;
            }
            // a custom value the other carrier holds: the same wrapper this one builds
            case JavaValueOps.Custom custom -> customOf(custom);
            default -> converted(value);
        };
    }

    /**
     * The payload of the converter registered for {@code value}, or {@code null} when there is none.
     */
    @Nullable
    @SuppressWarnings("unchecked")
    private Tag converted(Object value) {
        var converter = ValueConverters.converterOf(value);
        if (converter == null) return null;
        var payload = ((ValueConverters.Converter<Object>) converter).toPayload(this, value);
        if (payload == value || converter.type().isInstance(payload)) {
            throw new IllegalStateException("The converter for " + converter.type().getName()
                    + " produced a " + describe(payload) + ", which it would convert again");
        }
        return element(payload);
    }

    /**
     * The {@link JavaValueOps.Custom} of the other carrier as this carrier's wrapper — what makes
     * {@link #toNbt(Object)} accept a value the Java carrier built without going through a codec.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private CompoundTag customOf(JavaValueOps.Custom custom) {
        return createCustom((CustomTypes.Type) custom.type(), custom.value());
    }

    // ==================== Type classification ====================

    private static boolean isNullTag(CompoundTag compound) {
        return compound.contains(NULL_KEY);
    }

    /**
     * Whether {@code compound} is the index-keyed list shape: its keys are exactly {@code "0"} to
     * {@code "n-1"}. An empty compound is the empty list as well as the empty map — both read as an
     * empty container of either kind, which is all the shape can say.
     */
    private static boolean isIndexed(CompoundTag compound) {
        for (int i = 0; i < compound.size(); i++) {
            if (!compound.contains(index(i))) return false;
        }
        return true;
    }

    private static String index(int index) {
        return Integer.toString(index);
    }

    private static boolean integralInRange(Object data, long min, long max) {
        if (!(data instanceof NumericTag numeric)) return false;
        if (data instanceof FloatTag || data instanceof DoubleTag) {
            var value = numeric.getAsDouble();
            return !Double.isNaN(value) && !Double.isInfinite(value)
                    && value == Math.rint(value) && value >= min && value <= max;
        }
        var value = numeric.getAsLong();
        return value >= min && value <= max;
    }

    private static boolean arrayOf(Object data, long min, long max) {
        return switch (data) {
            case ByteArrayTag bytes -> true;
            case IntArrayTag ints -> {
                for (var value : ints.getAsIntArray()) {
                    if (value < min || value > max) yield false;
                }
                yield true;
            }
            case LongArrayTag longs -> {
                for (var value : longs.getAsLongArray()) {
                    if (value < min || value > max) yield false;
                }
                yield true;
            }
            case ListTag list -> {
                for (var element : list) {
                    if (!integralInRange(element, min, max)) yield false;
                }
                yield true;
            }
            case CompoundTag compound when isIndexed(compound) -> {
                for (int i = 0; i < compound.size(); i++) {
                    if (!integralInRange(compound.get(index(i)), min, max)) yield false;
                }
                yield true;
            }
            default -> false;
        };
    }

    private static boolean objectOf(CompoundTag compound, boolean longKeys) {
        for (var key : compound.tags.keySet()) {
            try {
                if (longKeys) Long.parseLong(key);
                else Integer.parseInt(key);
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    // ==================== Read helpers ====================

    private static long integral(Object data, String expected, long min, long max) {
        if (!(data instanceof NumericTag numeric)) throw notA(expected, data);
        long value;
        if (data instanceof FloatTag || data instanceof DoubleTag) {
            var real = numeric.getAsDouble();
            if (Double.isNaN(real) || Double.isInfinite(real) || real != Math.rint(real)) {
                throw notA(expected, data);
            }
            value = (long) real;
        } else {
            value = numeric.getAsLong();
        }
        if (value < min || value > max) throw notA(expected, data);
        return value;
    }

    private static double real(Object data, String expected) {
        if (!(data instanceof NumericTag numeric)) throw notA(expected, data);
        return numeric.getAsDouble();
    }

    /**
     * The tags of an array-shaped value — a list tag or the index-keyed compound — or an error.
     */
    private static List<Tag> elementsOf(Object data, String expected) {
        if (data instanceof ListTag list) {
            var elements = new ArrayList<Tag>(list.size());
            for (var element : list) elements.add(element);
            return elements;
        }
        if (data instanceof CompoundTag compound && isIndexed(compound)) {
            var elements = new ArrayList<Tag>(compound.size());
            for (int i = 0; i < compound.size(); i++) elements.add(compound.get(index(i)));
            return elements;
        }
        throw notA(expected, data);
    }

    private static CompoundTag requireCompound(Object data, String expected) {
        if (data instanceof CompoundTag compound) return compound;
        throw notA(expected, data);
    }

    private static int intKey(String key) {
        try {
            return Integer.parseInt(key);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("An NBT compound read as an int map has the non-int key '" + key + "'", e);
        }
    }

    private static long longKey(String key) {
        try {
            return Long.parseLong(key);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("An NBT compound read as a long map has the non-long key '" + key + "'", e);
        }
    }

    // ==================== Custom payloads ====================

    /**
     * Whether {@code compound} is the reserved custom-payload shape,
     * {@code {"$custom": <id>, "$payload": <tag>}} — the payload's own form is the type's business
     * and is checked when it is read.
     */
    private static boolean isCustom(CompoundTag compound) {
        return compound.contains(CUSTOM_ID_KEY, Tag.TAG_INT)
                && compound.contains(CUSTOM_PAYLOAD_KEY);
    }

    /**
     * The id of the custom payload {@code compound} carries, or {@code null} when it is not one.
     */
    @Nullable
    private static Integer customId(CompoundTag compound) {
        var id = compound.get(CUSTOM_ID_KEY);
        if (id instanceof IntTag integer) return integer.getAsInt();
        return null;
    }

    // ==================== Diagnostics ====================

    private static IllegalArgumentException notA(String expected, Object data) {
        return new IllegalArgumentException("Not " + expected + ": " + describeStatic(data));
    }

    @Override
    public String describe(Object data) {
        return describeStatic(data);
    }

    private static String describeStatic(Object data) {
        if (data == null || data == Null.INSTANCE || data == EndTag.INSTANCE) return "null";
        if (data instanceof Tag tag) return tag.getAsString();
        return data.getClass().getName();
    }


}
