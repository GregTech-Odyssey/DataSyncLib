package com.gto.datasynclib.blockentity;

import com.gto.datasynclib.*;
import com.gto.datasynclib.datastream.codec.JavaValueOps;
import com.gto.datasynclib.datastream.codec.ValueOps;
import com.gto.datasynclib.forge.DataSyncEvent;
import com.gto.datasynclib.network.DataSyncNetwork;
import com.gto.datasynclib.util.ByteBufUtil;
import com.gto.datasynclib.util.TaskSubscription;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;

/**
 * Ready-to-use {@link net.minecraft.world.level.block.entity.BlockEntity} base class
 * that implements {@link com.gto.datasynclib.IFieldDataHolder} for automatic field
 * synchronization and persistence.
 *
 * <h3>How to use:</h3>
 * <pre>{@code
 * public class MyBlockEntity extends FieldDataHolderBlockEntity {
 *     @SyncToClient @SaveToDisk
 *     private int energy;
 *
 *     public MyBlockEntity(BlockPos pos, BlockState state) {
 *         super(ModBlockEntities.MY_TYPE.get(), pos, state);
 *     }
 * }
 * }</pre>
 *
 * <h3>What you get automatically:</h3>
 * <ul>
 *   <li><strong>Chunk-load sync:</strong> {@link #getUpdateTag()} includes all
 *       {@code @SyncToClient} fields as {@code "field_sync"} NBT data</li>
 *   <li><strong>Disk persistence:</strong> {@link #saveAdditional} writes all
 *       {@code @SaveToDisk} fields as {@code "field_save"} NBT data with versioning</li>
 *   <li><strong>Disk loading:</strong> {@link #load} reads {@code "field_sync"} first
 *       (chunk sync takes precedence), falls back to {@code "field_save"} for full restore</li>
 *   <li><strong>Item transfer (opt-in):</strong> fields marked
 *       {@link SaveToItem @SaveToItem} travel with the dropped
 *       item and come back when it is placed — see {@link #saveToItem(CompoundTag, boolean)},
 *       {@link #loadFromItem(CompoundTag)} and {@link IDropSave}</li>
 * </ul>
 *
 * <h3>Manual steps needed:</h3>
 * <ul>
 *   <li>Call {@link com.gto.datasynclib.network.DataSyncNetwork#syncBlockEntityToClient
 *       DataSyncNetwork.syncBlockEntityToClient()} in your tick method to push updates</li>
 *   <li>Call {@link #markSaveDirty()} after changing persistent state.</li>
 * </ul>
 *
 * <h3>Data version ({@link #dataVersion()}):</h3>
 * <p>The version {@link #dataVersion()} returns when the chunk is saved is written to the NBT key
 * {@code "field_data_dataVersion"} and handed back to
 * {@link FieldDataManager#readFromValue(Object, ValueOps)} on
 * load, where it can drive migration. Raise it when the meaning or layout of persisted
 * fields changes.</p>
 *
 * <p><strong>Override it per holder type.</strong> {@link #dataVersion()} is an instance method that
 * returns {@code 0} here, so a subclass with its own layout returns its own number instead of every
 * holder sharing one global value. Pair the bump with a
 * {@link com.gto.datasynclib.datastream.codec.ValueCodec#versioned(int,
 * com.gto.datasynclib.datastream.codec.ValueCodec,
 * com.gto.datasynclib.datastream.codec.ValueCodec) versioned codec}, which reads the old shape when the
 * stored version is below the one it was given.</p>
 *
 * @see com.gto.datasynclib.IFieldDataHolder
 * @see com.gto.datasynclib.FieldDataManager
 */

public class FieldDataHolderBlockEntity extends BlockEntity implements IFieldDataHolder, IDropSave {

    /**
     * The data-format version this holder writes to {@code "field_data_dataVersion"} — the version a
     * codec branches on when it reads the save back ({@code ValueOps#dataVersion()}).
     *
     * <p>{@code 0} by default. Override it on the holder type whose persisted layout changes, so
     * versioning is per holder type rather than global; raise it together with the
     * {@code ValueCodec.versioned(...)} call that reads the old
     * shape.</p>
     */
    protected int dataVersion() {
        return 0;
    }

    public volatile boolean remove = false;

    /**
     * The holder's background sync registration, or {@code null} when it is not loaded. Kept so a
     * re-registration reuses the live entry instead of stacking a second one.
     */
    private TaskSubscription syncTask;

    // Existing subclasses may use autoSync/needSync as a periodic hook, or supply a
    // different manager. Only skip registrations for the unmodified default path.
    private static final ClassValue<Boolean> CUSTOM_SYNC = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (var c = type; c != FieldDataHolderBlockEntity.class; c = c.getSuperclass()) {
                for (var method : c.getDeclaredMethods()) {
                    if (method.getParameterCount() != 0) continue;
                    switch (method.getName()) {
                        case "autoSync", "getFieldDataManager" -> { return true; }
                    }
                }
            }
            return false;
        }
    };

    protected final LazyFieldDataManager fieldDataManager = new LazyFieldDataManager(this);

    public FieldDataHolderBlockEntity(BlockEntityType<?> type, BlockPos worldPosition, BlockState blockState) {
        super(type, worldPosition, blockState);
    }


    @Override
    public FieldDataManager getFieldDataManager() {
        return fieldDataManager.get();
    }


    @Override
    public void markSaveDirty() {
        if (level instanceof ServerLevel serverLevel && !isRemoved()) {
            var server = serverLevel.getServer();
            if (server.isSameThread()) setChanged();
            else server.execute(() -> {
                if (level == serverLevel && !isRemoved()) setChanged();
            });
        }
    }

    @Override
    public void setRemoved() {
        this.remove = true;
        super.setRemoved();
        unsubscribeSyncTask();
    }

    /**
     * Vanilla/Forge unload a chunk without {@link #setRemoved()} — it calls this instead, so the
     * background task is dropped here too and cannot keep a dead holder alive until the session ends.
     */
    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        unsubscribeSyncTask();
    }

    /**
     * Registers this holder with the executor of its side, so {@link #autoSync()} runs in the
     * background while the holder is loaded.
     *
     * <p>Vanilla calls this when the holder enters a chunk's block-entity map. The registration is
     * a single linked entry and the handle is kept: passing a still-live handle back means the
     * executor returns it unchanged, so a holder that is loaded twice never gets two sync loops.</p>
     */
    @Override
    public void clearRemoved() {
        this.remove = false;
        super.clearRemoved();
        if (level == null) return;
        var side = level.isClientSide() ? LogicalSide.CLIENT : LogicalSide.SERVER;
        if (!CUSTOM_SYNC.get(getClass()) && !FieldDefinitionStorage.get(getClass()).hasSyncFields(side)) {
            unsubscribeSyncTask();
            return;
        }
        periodID = level.random.nextInt(40);
        var executor = level instanceof ServerLevel
                ? DataSyncEvent.SERVER_ASYNC_TICK_EXECUTOR
                : level.isClientSide() ? DataSyncEvent.CLIENT_ASYNC_TICK_EXECUTOR : null;
        if (executor != null) {
            syncTask = executor.enqueueTick(syncTask, () -> remove, this::autoSync, getMinSyncCycle(), 0);
        }
    }

    private void unsubscribeSyncTask() {
        var task = syncTask;
        syncTask = null;
        if (task != null) task.unsubscribe();
    }

    protected int periodID;

    protected void autoSync() {
        if (remove || level == null) return;
        periodID++;
        var maxCycle = getMaxSyncCycle();
        if (needSync() || (maxCycle > 0 && periodID % maxCycle == 0)) {
            if (level.isClientSide()) {
                DataSyncNetwork.syncBlockEntityToServer(this);
            } else {
                DataSyncNetwork.syncBlockEntityToClient(this);
            }
        }
    }

    protected int getMinSyncCycle() {
        return 1;
    }

    protected int getMaxSyncCycle() {
        return 40;
    }

    public boolean needSync() {
        return true;
    }

    /**
     * Overrides the vanilla chunk-sync tag to include all {@code @SyncToClient} fields.
     *
     * <p>When a chunk is sent to a player, Minecraft calls this method to get the initial
     * BlockEntity data. By including serialized sync fields under the {@code "field_sync"}
     * key, newly-arriving players receive the current state without needing a separate
     * sync packet.</p>
     *
     * <p>The data is encoded via
     * {@link FieldDataManager#writeNetworkSnapshot(LogicalSide, FriendlyByteBuf)}
     * without advancing the broadcast baseline, then stored as a
     * {@code byte[]} because NBT has no buffer type.</p>
     *
     * @return the compound tag containing vanilla data plus {@code "field_sync"} byte array
     */
    @Override
    public @NotNull CompoundTag getUpdateTag() {
        var tag = super.getUpdateTag();
        if (getFieldDataManager().hasSyncFields(LogicalSide.SERVER)) {
            tag.putByteArray("field_sync", ByteBufUtil.writeToBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, buf -> getFieldDataManager().writeNetworkSnapshot(LogicalSide.SERVER, buf)));
        }
        return tag;
    }

    /**
     * Loads BlockEntity data from NBT.
     *
     * <p>Priority order:</p>
     * <ol>
     *   <li>If {@code "field_sync"} byte array is present, the data is treated as a
     *       chunk-load sync (via {@link FieldDataManager#readFromNetworkBuffer} with
     *       {@link LogicalSide#CLIENT}) and {@code "field_save"} is ignored entirely —
     *       including {@code "field_data_dataVersion"}</li>
     *   <li>Otherwise, if {@code "field_save"} byte array is present, the data is
     *       treated as a full disk load (via {@link FieldDataManager#readAllFromValue(Object, ValueOps)}
     *       with the version from {@code "field_data_dataVersion"})</li>
     * </ol>
     *
     * @param tag the NBT compound tag to load from
     */
    @Override
    public void load(@NotNull CompoundTag tag) {
        super.load(tag);
        if (tag.get("field_sync") instanceof ByteArrayTag byteArrayTag) {
            ByteBufUtil.readFromBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, byteArrayTag.getAsByteArray(), buf -> getFieldDataManager().readFromNetworkBuffer(LogicalSide.CLIENT, buf));
        } else {
            if (tag.get("field_save") instanceof ByteArrayTag byteArrayTag) {
                getFieldDataManager().readFromValue(JavaValueOps.INSTANCE.fromBytes(byteArrayTag.getAsByteArray()),
                        JavaValueOps.create(tag.getInt("field_data_dataVersion")));
            }
        }
    }

    /**
     * Saves BlockEntity data to NBT for disk persistence.
     *
     * <p>Writes the current {@link #dataVersion()} under {@code "field_data_dataVersion"}
     * and all {@code @SaveToDisk} fields as a byte array under {@code "field_save"}
     * (via {@link FieldDataManager#writeToValue(ValueOps)}).</p>
     *
     * <p>Only fields annotated with {@code @SaveToDisk} are included. Use
     * {@link FieldDataManager#writeAllToValue(ValueOps)} if you need all managed fields.</p>
     *
     * @param tag the NBT compound tag to save into
     */
    @Override
    protected void saveAdditional(@NotNull CompoundTag tag) {
        super.saveAdditional(tag);
        var version = dataVersion();
        tag.putInt("field_data_dataVersion", version);
        // the writer carries the version it is writing, the same one the tag records and the reader hands
        // back, so a codec that shapes its output by version writes what it stamps
        var ops = JavaValueOps.create(version);
        tag.putByteArray("field_save", getFieldDataManager().writeSaveBytes(ops));
    }

    /**
     * @return {@code true} if this holder marks at least one field with
     * {@link SaveToItem @SaveToItem}
     */
    public boolean hasItemFields() {
        return FieldDefinitionStorage.get(getClass()).getAnnotatedFieldDefinitions(SaveToItem.class).length > 0;
    }

    /**
     * Writes this holder's {@code @SaveToItem} fields into {@code tag}, the root tag of its item.
     *
     * <p>The payload is what {@link FieldDataManager#writeFieldsToValue} produces for the marked
     * fields — the same carrier format a save file holds — stored under {@link #ITEM_DATA_KEY}
     * with the {@link #dataVersion()} it was written with under {@link #ITEM_DATA_VERSION_KEY}.</p>
     *
     * <p>{@code @SaveToItem(saveOnClone = false)} leaves a field out when {@code clone} is
     * {@code true} (creative pick-block); breaking the block still carries the field. It is read
     * from the parsed {@link SaveToItemMetadata} the annotation's metadata factory stored in
     * {@link FieldDefinitionStorage.AnnotatedField#metadata()} during the scan, not from the
     * annotation instance itself.</p>
     *
     * <p>Nothing is written when no field survives that filter or when every surviving field had
     * nothing to store (skipped by the {@code @SaveToDisk} predicate it also carries, or equal to
     * its default value), so the caller can clean an empty tag off the stack afterwards.</p>
     *
     * <p>Called by {@link com.gto.datasynclib.block.FieldDataHolderBlock} when the block drops
     * ({@code clone = false}) and when creative pick-block clones it ({@code clone = true}). Called
     * directly when a block hands out an item itself.</p>
     *
     * @param tag   the item's root tag, already writable
     * @param clone {@code true} for a pick-block clone, {@code false} for a real drop
     */
    @Override
    public void saveToItem(CompoundTag tag, boolean clone) {
        IDropSave.saveToItem(this, tag, clone, dataVersion());
    }

    /**
     * Reads the {@link #saveToItem(CompoundTag, boolean) saved} fields back from {@code tag}, the
     * root tag of the stack being placed.
     *
     * <p>Every marked field is read; keys the payload does not contain are left alone, so a field
     * that was filtered out on the way out keeps the value the fresh block entity starts with.</p>
     *
     * <p>Called by {@link com.gto.datasynclib.block.FieldDataHolderBlock#setPlacedBy}; a block that
     * does not extend it calls this method itself. An absent payload, or a holder that marks no
     * field, leaves this block entity untouched.</p>
     *
     * @param tag the item's root tag
     */
    @Override
    public void loadFromItem(CompoundTag tag) {
        IDropSave.loadFromItem(this, tag);
    }


}