package com.gto.datasynclib.entity;

import com.gto.datasynclib.FieldDataManager;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.LazyFieldDataManager;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.datastream.codec.ValueOps;
import com.gto.datasynclib.util.ByteBufUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraftforge.entity.IEntityAdditionalSpawnData;
import net.minecraftforge.network.NetworkHooks;
import com.gto.datasynclib.datastream.codec.JavaValueOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

/**
 * Ready-to-use {@link Entity} base class that implements {@link IFieldDataHolder} for automatic
 * field synchronization and persistence — the entity counterpart of
 * {@link com.gto.datasynclib.blockentity.FieldDataHolderBlockEntity}.
 *
 * <h3>How to use:</h3>
 * <pre>{@code
 * public class MyEntity extends FieldDataHolderEntity {
 *     @SyncToClient @SaveToDisk
 *     private int charge;
 *
 *     public MyEntity(EntityType<?> type, Level level) {
 *         super(type, level);
 *     }
 *
 *     @Override
 *     public void tick() {
 *         super.tick();
 *         if (!level().isClientSide()) {
 *             DataSyncNetwork.syncEntityToClient(this, false, true); // push @SyncToClient fields
 *         }
 *     }
 * }
 * }</pre>
 *
 * <h3>What you get automatically:</h3>
 * <ul>
 *   <li><strong>Disk persistence:</strong> {@link #addAdditionalSaveData} writes all
 *       {@code @SaveToDisk} fields as a {@code "field_save"} byte array plus the
 *       {@code "field_data_dataVersion"} marker, and {@link #readAdditionalSaveData} restores
 *       them</li>
 *   <li><strong>Initial state:</strong> the Forge spawn packet includes a framed, complete
 *       client-bound field snapshot for every new observer. Subclasses can call super
 *       and append their own spawn data without the manager consuming those bytes.</li>
 *   <li><strong>Field management:</strong> {@link #getFieldDataManager()} is created lazily, on the
 *       first field access</li>
 *   <li><strong>Remote calls:</strong> because the class is an {@link IFieldDataHolder},
 *       {@link com.gto.datasynclib.remote.RemoteNetwork} routes a received call into
 *       {@link IFieldDataHolder#handleRemoteCall(Object, byte[])} for it, so {@code @RemoteCall} methods
 *       on the entity (or a superclass) are reachable</li>
 * </ul>
 *
 * <h3>Manual steps needed:</h3>
 * <ul>
 *   <li>Register the entity type and define the synched data a vanilla entity needs
 *       ({@link #defineSynchedData()} is empty here, override it when the entity has its own)</li>
 *   <li>Call {@link com.gto.datasynclib.network.DataSyncNetwork#syncEntityToClient(Entity, boolean)
 *       DataSyncNetwork.syncEntityToClient()} from your tick to push updates</li>
 * </ul>
 *
 * <h3>Data version ({@link #dataVersion()}):</h3>
 * <p>The version {@link #dataVersion()} returns when the entity is saved is written to the NBT key
 * {@code "field_data_dataVersion"} and handed back to
 * {@link FieldDataManager#readFromValue(Object, ValueOps)} on load, where
 * it can drive migration. Override it on the entity type whose layout changes, the same way
 * {@link com.gto.datasynclib.blockentity.FieldDataHolderBlockEntity#dataVersion()} is overridden for
 * a block entity.</p>
 *
 * @see IFieldDataHolder
 * @see FieldDataManager
 * @see com.gto.datasynclib.blockentity.FieldDataHolderBlockEntity
 */
public class FieldDataHolderEntity extends Entity implements IFieldDataHolder, IEntityAdditionalSpawnData {

    /**
     * The data-format version this holder writes to {@code "field_data_dataVersion"} — the version a
     * codec branches on when it reads the save back ({@code ValueOps#dataVersion()}).
     *
     * <p>{@code 0} by default; override it on the holder type whose persisted layout changes.</p>
     */
    protected int dataVersion() {
        return 0;
    }

    protected final LazyFieldDataManager fieldDataManager = new LazyFieldDataManager(this);

    public FieldDataHolderEntity(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Override
    public FieldDataManager getFieldDataManager() {
        return fieldDataManager.get();
    }

    /** Forge includes the extra spawn data before the new observer starts receiving deltas. */
    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        return NetworkHooks.getEntitySpawningPacket(this);
    }

    /**
     * A late observer needs all client-bound fields, even when nothing is dirty.
     * Override and call super first when appending extra spawn data.
     * This snapshot never consumes pending broadcasts to existing observers.
     */
    @Override
    public void writeSpawnData(FriendlyByteBuf buffer) {
        // Frame the manager payload: it reads to the end of its readable region.
        ByteBufUtil.writeBigPayload(buffer,
                buf -> getFieldDataManager().writeNetworkSnapshot(LogicalSide.SERVER, buf));
    }

    /** Read in the same order as writeSpawnData; trailing subclass data remains readable. */
    @Override
    public void readSpawnData(FriendlyByteBuf buffer) {
        ByteBufUtil.readBigPayload(
                com.gto.datasynclib.util.ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, buffer,
                buf -> getFieldDataManager().readFromNetworkBuffer(LogicalSide.CLIENT, buf));
    }

    /**
     * No synched entity data of its own — override when the entity needs vanilla synched fields.
     */
    @Override
    protected void defineSynchedData() {
    }

    /**
     * Writes the current {@link #dataVersion()} and all {@code @SaveToDisk} fields, the same layout as
     * {@link com.gto.datasynclib.blockentity.FieldDataHolderBlockEntity#saveAdditional(CompoundTag)}
     * uses for block entities.
     *
     * @param tag the NBT compound to save into
     */
    @Override
    public void addAdditionalSaveData(@NotNull CompoundTag tag) {
        var version = dataVersion();
        tag.putInt("field_data_dataVersion", version);
        // the writer carries the version it is writing, the same one the tag records and the reader hands
        // back, so a codec that shapes its output by version writes what it stamps
        var ops = JavaValueOps.create(version);
        tag.putByteArray("field_save", getFieldDataManager().writeSaveBytes(ops));
    }

    /**
     * Restores the {@code @SaveToDisk} fields written by {@link #addAdditionalSaveData(CompoundTag)}.
     *
     * @param tag the NBT compound to load from
     */
    @Override
    public void readAdditionalSaveData(@NotNull CompoundTag tag) {
        if (tag.contains("field_save")) {
            getFieldDataManager().readFromValue(JavaValueOps.INSTANCE.fromBytes(tag.getByteArray("field_save")),
                    JavaValueOps.create(tag.getInt("field_data_dataVersion")));
        }
    }
}
