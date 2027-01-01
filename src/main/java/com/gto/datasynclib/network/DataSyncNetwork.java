package com.gto.datasynclib.network;

import com.gto.datasynclib.DataSyncLib;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.annotations.RemoteCall;
import com.gto.datasynclib.menu.FieldDataHolderMenu;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import com.gto.datasynclib.remote.RemoteBlockEntityPacket;
import com.gto.datasynclib.remote.RemoteEntityPacket;
import com.gto.datasynclib.remote.RemoteInvoker;
import com.gto.datasynclib.remote.RemoteNetwork;
import com.gto.datasynclib.util.AsyncExecutor;
import com.gto.datasynclib.util.ByteBufUtil;
import lombok.experimental.UtilityClass;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import org.jetbrains.annotations.NotNull;

import java.util.function.Supplier;

/**
 * Central network channel for DataSyncLib synchronization.
 *
 * <p>The channel is {@code datasynclib:sync} and is guarded by {@link #PROTOCOL_VERSION}:
 * client and server must agree on it or Forge refuses the connection. Three messages are
 * registered, and each one is used for <strong>both</strong> directions because the wire
 * format is identical:</p>
 * <ul>
 *   <li>index 0 — {@link BlockEntitySyncPacket}: block position + serialized field payload</li>
 *   <li>index 1 — {@link EntitySyncPacket}: entity network id + serialized field payload</li>
 *   <li>index 2 — {@link MenuSyncPacket}: active container ID, session and field payload</li>
 * </ul>
 *
 * <p>Direction is resolved at receive time from
 * {@code NetworkEvent.Context.getDirection().getOriginationSide()}, so a single handler per
 * packet type covers both paths:</p>
 * <ul>
 *   <li>originating client (C2S) — applied on the server with {@link LogicalSide#SERVER}</li>
 *   <li>originating server (S2C) — applied on the client with {@link LogicalSide#CLIENT}</li>
 * </ul>
 *
 * <p>Synchronization is push-based: nothing is sent automatically, callers drive it from
 * their own tick/logic through the {@code syncXxxToServer/Client} helpers below (they are
 * safe to call from off-thread code; the actual send is scheduled onto the owning side's
 * executor).</p>
 *
 * <p>Initialized once via {@link #init()} during mod construction.</p>
 *
 * @see #syncBlockEntityToClient(BlockEntity, boolean, boolean)
 * @see #syncEntityToClient(Entity, boolean, boolean)
 */
@UtilityClass
public class DataSyncNetwork {

    private final String PROTOCOL_VERSION = "6";
    public final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.fromNamespaceAndPath(DataSyncLib.MOD_ID, "sync"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    private boolean initialized;

    /**
     * Initializes the network channel by registering all message handlers.
     * Must be called once during mod startup. Repeated calls are ignored.
     */
    public void init() {
        if (initialized) return;
        initialized = true;
        RemoteNetwork.init();
        // Index 0 — block entity payload, both directions (see handleBlockEntity)
        CHANNEL.registerMessage(0,
                BlockEntitySyncPacket.class,
                BlockEntitySyncPacket::encode,
                BlockEntitySyncPacket::decode,
                DataSyncNetwork::handleBlockEntity);

        // Index 1 — entity payload, both directions (see handleEntity)
        CHANNEL.registerMessage(1,
                EntitySyncPacket.class,
                EntitySyncPacket::encode,
                EntitySyncPacket::decode,
                DataSyncNetwork::handleEntity);
        CHANNEL.registerMessage(2, MenuSyncPacket.class, MenuSyncPacket::encode, MenuSyncPacket::decode,
                DataSyncNetwork::handleMenu);
    }

    public void tickMenu(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player.containerMenu instanceof FieldDataHolderMenu menu)) return;
        if (event.player instanceof ServerPlayer player) {
            if (!menu.stillValid(player)) return;
            var packet = menu.collectMenuSync(LogicalSide.SERVER);
            if (packet != null) CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
        } else if (event.side.isClient() && event.player.isLocalPlayer()) {
            var packet = menu.collectMenuSync(LogicalSide.CLIENT);
            if (packet != null) CHANNEL.sendToServer(packet);
        }
    }

    private void handleMenu(MenuSyncPacket packet, Supplier<NetworkEvent.Context> ctx) {
        var context = ctx.get();
        if (context.getDirection().getOriginationSide().isClient()) {
            context.enqueueWork(() -> {
                var sender = context.getSender();
                if (sender != null && sender.containerMenu instanceof FieldDataHolderMenu menu && menu.stillValid(sender)) {
                    menu.applyMenuSync(LogicalSide.SERVER, packet);
                }
            });
        } else {
            context.enqueueWork(() -> {
                var player = Minecraft.getInstance().player;
                if (player != null && player.containerMenu instanceof FieldDataHolderMenu menu) {
                    menu.applyMenuSync(LogicalSide.CLIENT, packet);
                }
            });
        }
        context.setPacketHandled(true);
    }

    // ==================== Block Entity Handlers ====================

    private void handleBlockEntity(BlockEntitySyncPacket packet, Supplier<NetworkEvent.Context> ctx) {
        var context = ctx.get();
        if (context.getDirection().getOriginationSide().isClient()) {
            context.enqueueWork(() -> {
                var sender = context.getSender();
                if (sender == null) return;
                applyBlockEntitySyncData(sender.level(), packet.pos(), packet.data(), LogicalSide.SERVER);
            });
        } else {
            context.enqueueWork(() -> {
                var player = Minecraft.getInstance().player;
                if (player == null) return;
                applyBlockEntitySyncData(player.level(), packet.pos(), packet.data(), LogicalSide.CLIENT);
            });
        }
        context.setPacketHandled(true);
    }

    private void applyBlockEntitySyncData(@NotNull Level level, @NotNull BlockPos pos, byte @NotNull [] data, LogicalSide side) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof IFieldDataHolder holder && data.length > 0) {
            ByteBufUtil.readFromBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, data, buf -> holder.getFieldDataManager().readFromNetworkBuffer(side, buf));
            if (side.isServer()) {
                be.setChanged();
            }
        }
    }

    // ==================== Entity Handlers ====================

    private void handleEntity(EntitySyncPacket packet, Supplier<NetworkEvent.Context> ctx) {
        var context = ctx.get();
        if (context.getDirection().getOriginationSide().isClient()) {
            context.enqueueWork(() -> {
                var sender = context.getSender();
                if (sender == null) return;
                applyEntitySyncData(sender.level(), packet.entityId(), packet.data(), LogicalSide.SERVER);
            });
        } else {
            context.enqueueWork(() -> {
                var player = Minecraft.getInstance().player;
                if (player == null) return;
                applyEntitySyncData(player.level(), packet.entityId(), packet.data(), LogicalSide.CLIENT);
            });
        }
        context.setPacketHandled(true);
    }

    private void applyEntitySyncData(@NotNull Level level, int entityId, byte @NotNull [] data, LogicalSide side) {
        Entity entity = level.getEntity(entityId);
        if (entity instanceof IFieldDataHolder holder && data.length > 0) {
            ByteBufUtil.readFromBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, data, buf -> holder.getFieldDataManager().readFromNetworkBuffer(side, buf));
        }
    }

    /**
     * Syncs a block entity's {@code @SyncToClient} fields to players tracking its chunk.
     * <p>
     * Call from the <strong>server</strong> side. Async-safe.
     *
     * @param be             the block entity to sync
     * @param all            {@code true} to write all fields regardless of dirty state (full sync);
     *                       {@code false} to write only changed fields (incremental sync)
     * @param autoDetectOnly {@code true} to only detect changes on fields with
     *                       {@code autoDetect = true}; {@code false} to force-detect all fields
     */
    public void syncBlockEntityToClient(@NotNull BlockEntity be, boolean all, boolean autoDetectOnly) {
        if (be instanceof IFieldDataHolder holder
                && be.getLevel() instanceof ServerLevel level
                && holder.getFieldDataManager().hasSyncFields(LogicalSide.SERVER)) {
            boolean tracked = all || TrackedChunkIndex.isTracked(level, be.getBlockPos());
            if (!tracked && autoDetectOnly) {
                return;
            }
            if (!holder.getFieldDataManager().updateFieldDirtyFlags(LogicalSide.SERVER, autoDetectOnly) && !all) return;
            if (!tracked) return;
            byte[] data = ByteBufUtil.writeToBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, buf -> holder.getFieldDataManager().writeToNetworkBuffer(LogicalSide.SERVER, buf, all, true));
            if (data.length == 0) return;
            var packet = new BlockEntitySyncPacket(be.getBlockPos(), data);
            AsyncExecutor.submitSend(level.getServer(), () ->
                    CHANNEL.send(PacketDistributor.TRACKING_CHUNK.with(() -> level.getChunkAt(be.getBlockPos())), packet));
        }
    }

    /**
     * Syncs a block entity's {@code @SyncToServer} fields to the server.
     * <p>
     * Call from the <strong>client</strong> side. Async-safe.
     *
     * @param be             the block entity to sync
     * @param all            {@code true} to write all fields (full sync);
     *                       {@code false} for incremental (only changed fields)
     * @param autoDetectOnly {@code true} to only detect changes on fields with
     *                       {@code autoDetect = true}; {@code false} to force-detect all fields
     */
    public void syncBlockEntityToServer(@NotNull BlockEntity be, boolean all, boolean autoDetectOnly) {
        var level = be.getLevel();
        if (level == null || !level.isClientSide()) return;
        if (be instanceof IFieldDataHolder holder
                && holder.getFieldDataManager().hasSyncFields(LogicalSide.CLIENT)
                && (holder.getFieldDataManager().updateFieldDirtyFlags(LogicalSide.CLIENT, autoDetectOnly) || all)) {
            byte[] data = ByteBufUtil.writeToBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, buf -> holder.getFieldDataManager().writeToNetworkBuffer(LogicalSide.CLIENT, buf, all));
            if (data.length == 0) return;
            var packet = new BlockEntitySyncPacket(be.getBlockPos(), data);
            AsyncExecutor.submitSend(Minecraft.getInstance(), () -> CHANNEL.sendToServer(packet));
        }
    }

    /**
     * Syncs an entity's {@code @SyncToClient} fields to players tracking it.
     * <p>
     * Call from the <strong>server</strong> side. Async-safe.
     *
     * @param entity         the entity to sync
     * @param all            {@code true} to write all fields (full sync);
     *                       {@code false} for incremental (only changed fields)
     * @param autoDetectOnly {@code true} to only detect changes on fields with
     *                       {@code autoDetect = true}; {@code false} to force-detect all fields
     */
    public void syncEntityToClient(@NotNull Entity entity, boolean all, boolean autoDetectOnly) {
        if (entity.level().isClientSide()) return;
        if (entity instanceof IFieldDataHolder holder
                && entity.level() instanceof ServerLevel level
                && holder.getFieldDataManager().hasSyncFields(LogicalSide.SERVER)
                && (holder.getFieldDataManager().updateFieldDirtyFlags(LogicalSide.SERVER, autoDetectOnly) || all)) {
            byte[] data = ByteBufUtil.writeToBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, buf -> holder.getFieldDataManager().writeToNetworkBuffer(LogicalSide.SERVER, buf, all, true));
            if (data.length == 0) return;
            var packet = new EntitySyncPacket(entity.getId(), data);
            AsyncExecutor.submitSend(level.getServer(), () ->
                    CHANNEL.send(PacketDistributor.TRACKING_ENTITY.with(() -> entity), packet));
        }
    }

    /**
     * Syncs an entity's {@code @SyncToServer} fields to the server.
     * <p>
     * Call from the <strong>client</strong> side. Async-safe.
     *
     * @param entity         the entity to sync
     * @param all            {@code true} to write all fields (full sync);
     *                       {@code false} for incremental (only changed fields)
     * @param autoDetectOnly {@code true} to only detect changes on fields with
     *                       {@code autoDetect = true}; {@code false} to force-detect all fields
     */
    public void syncEntityToServer(@NotNull Entity entity, boolean all, boolean autoDetectOnly) {
        if (!entity.level().isClientSide()) return;
        if (entity instanceof IFieldDataHolder holder
                && holder.getFieldDataManager().hasSyncFields(LogicalSide.CLIENT)
                && (holder.getFieldDataManager().updateFieldDirtyFlags(LogicalSide.CLIENT, autoDetectOnly) || all)) {
            byte[] data = ByteBufUtil.writeToBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, buf -> holder.getFieldDataManager().writeToNetworkBuffer(LogicalSide.CLIENT, buf, all));
            if (data.length == 0) return;
            var packet = new EntitySyncPacket(entity.getId(), data);
            AsyncExecutor.submitSend(Minecraft.getInstance(), () -> CHANNEL.sendToServer(packet));
        }
    }


    /**
     * Syncs a block entity's {@code @SyncToClient} fields to players tracking its chunk.
     * <p>
     * Call from the <strong>server</strong> side.
     * Support async calls.
     */
    public void syncBlockEntityToClient(@NotNull BlockEntity be, boolean all) {
        syncBlockEntityToClient(be, all, true);
    }

    /**
     * Syncs a block entity's {@code @SyncToServer} fields to the server.
     * <p>
     * Call from the <strong>client</strong> side.
     * Support async calls.
     */
    public void syncBlockEntityToServer(@NotNull BlockEntity be, boolean all) {
        syncBlockEntityToServer(be, all, true);
    }

    /**
     * Syncs an entity's {@code @SyncToClient} fields to players tracking it.
     * <p>
     * Call from the <strong>server</strong> side.
     * Support async calls.
     */
    public void syncEntityToClient(@NotNull Entity entity, boolean all) {
        syncEntityToClient(entity, all, true);
    }

    /**
     * Syncs an entity's {@code @SyncToServer} fields to the server.
     * <p>
     * Call from the <strong>client</strong> side.
     * Support async calls.
     */
    public void syncEntityToServer(@NotNull Entity entity, boolean all) {
        syncEntityToServer(entity, all, true);
    }


    /**
     * Syncs a block entity's {@code @SyncToClient} fields to players tracking its chunk.
     * <p>
     * Call from the <strong>server</strong> side.
     * Support async calls.
     */
    public void syncBlockEntityToClient(@NotNull BlockEntity be) {
        syncBlockEntityToClient(be, false, true);
    }

    /**
     * Syncs a block entity's {@code @SyncToServer} fields to the server.
     * <p>
     * Call from the <strong>client</strong> side.
     * Support async calls.
     */
    public void syncBlockEntityToServer(@NotNull BlockEntity be) {
        syncBlockEntityToServer(be, false, true);
    }

    /**
     * Syncs an entity's {@code @SyncToClient} fields to players tracking it.
     * <p>
     * Call from the <strong>server</strong> side.
     * Support async calls.
     */
    public void syncEntityToClient(@NotNull Entity entity) {
        syncEntityToClient(entity, false, true);
    }

    /**
     * Syncs an entity's {@code @SyncToServer} fields to the server.
     * <p>
     * Call from the <strong>client</strong> side.
     * Support async calls.
     */
    public void syncEntityToServer(@NotNull Entity entity) {
        syncEntityToServer(entity, false, true);
    }


    /**
     * Encodes a call and sends it to the server, to be invoked on the server-side block entity at
     * the same position.
     * <p>
     * Call from the <strong>client</strong> side. Async-safe.
     *
     * @param blockEntity the local block entity whose class resolves the method
     * @param method      the wire name of the {@link RemoteCall} method
     * @param args        the arguments, in declaration order
     */
    public void callBlockEntityOnServer(@NotNull BlockEntity blockEntity, String method, Object... args) {
        sendBlockEntityToServer(blockEntity, RemoteInvoker.write(blockEntity, method, args));
    }

    /**
     * Sends an already encoded call (for instance
     * {@link com.gto.datasynclib.FieldDataManager#writeRemoteCall(Object, Object, String, Object...)}) to the server,
     * to be invoked on the server-side block entity at the same position — the transport half of
     * {@link #callBlockEntityOnServer(BlockEntity, String, Object...)}, for callers that build their
     * own payload.
     * <p>
     * Call from the <strong>client</strong> side. Async-safe.
     *
     * @param blockEntity the local block entity whose position addresses the call
     * @param payload     the bytes produced by {@link RemoteInvoker#write(Object, String, Object...)}
     */
    public void sendBlockEntityToServer(@NotNull BlockEntity blockEntity, byte[] payload) {
        var level = blockEntity.getLevel();
        if (level == null || !level.isClientSide()) return;
        var packet = new RemoteBlockEntityPacket(blockEntity.getBlockPos(), payload);
        AsyncExecutor.submitSend(Minecraft.getInstance(), () -> CHANNEL.sendToServer(packet));
    }

    /**
     * Encodes a call and sends it to every client tracking the block entity's chunk, to be invoked
     * on their copies of it.
     * <p>
     * Call from the <strong>server</strong> side. Async-safe.
     *
     * @param blockEntity the block entity whose class resolves the method
     * @param method      the wire name of the {@link RemoteCall} method
     * @param args        the arguments, in declaration order
     */
    public void callBlockEntityOnClients(@NotNull BlockEntity blockEntity, String method, Object... args) {
        sendBlockEntityToClients(blockEntity, RemoteInvoker.write(blockEntity, method, args));
    }

    /**
     * Sends an already encoded call to every client tracking the block entity's chunk — the transport
     * half of {@link #callBlockEntityOnClients(BlockEntity, String, Object...)}.
     * <p>
     * Call from the <strong>server</strong> side. Async-safe.
     *
     * @param blockEntity the block entity whose position addresses the call
     * @param payload     the bytes produced by {@link RemoteInvoker#write(Object, String, Object...)}
     */
    public void sendBlockEntityToClients(@NotNull BlockEntity blockEntity, byte[] payload) {
        if (!(blockEntity.getLevel() instanceof ServerLevel level)) return;
        var pos = blockEntity.getBlockPos();
        var packet = new RemoteBlockEntityPacket(pos, payload);
        AsyncExecutor.submitSend(level.getServer(), () ->
                CHANNEL.send(PacketDistributor.TRACKING_CHUNK.with(() -> level.getChunkAt(pos)), packet));
    }

    /**
     * Encodes a call and sends it to the server, to be invoked on the server-side entity with the
     * same network id.
     * <p>
     * Call from the <strong>client</strong> side. Async-safe.
     *
     * @param entity the local entity whose class resolves the method
     * @param method the wire name of the {@link RemoteCall} method
     * @param args   the arguments, in declaration order
     */
    public void callEntityOnServer(@NotNull Entity entity, String method, Object... args) {
        sendEntityToServer(entity, RemoteInvoker.write(entity, method, args));
    }

    /**
     * Sends an already encoded call to the server, to be invoked on the server-side entity with the
     * same network id — the transport half of
     * {@link #callEntityOnServer(Entity, String, Object...)}.
     * <p>
     * Call from the <strong>client</strong> side. Async-safe.
     *
     * @param entity  the local entity whose network id addresses the call
     * @param payload the bytes produced by {@link RemoteInvoker#write(Object, String, Object...)}
     */
    public void sendEntityToServer(@NotNull Entity entity, byte[] payload) {
        var level = entity.level();
        if (level == null || !level.isClientSide()) return;
        var packet = new RemoteEntityPacket(entity.getId(), payload);
        AsyncExecutor.submitSend(Minecraft.getInstance(), () -> CHANNEL.sendToServer(packet));
    }

    /**
     * Encodes a call and sends it to every client tracking the entity, to be invoked on their
     * copies of it.
     * <p>
     * Call from the <strong>server</strong> side. Async-safe.
     *
     * @param entity the entity whose class resolves the method
     * @param method the wire name of the {@link RemoteCall} method
     * @param args   the arguments, in declaration order
     */
    public void callEntityOnClients(@NotNull Entity entity, String method, Object... args) {
        sendEntityToClients(entity, RemoteInvoker.write(entity, method, args));
    }

    /**
     * Sends an already encoded call to every client tracking the entity — the transport half of
     * {@link #callEntityOnClients(Entity, String, Object...)}.
     * <p>
     * Call from the <strong>server</strong> side. Async-safe.
     *
     * @param entity  the entity whose network id addresses the call
     * @param payload the bytes produced by {@link RemoteInvoker#write(Object, String, Object...)}
     */
    public void sendEntityToClients(@NotNull Entity entity, byte[] payload) {
        if (!(entity.level() instanceof ServerLevel level)) return;
        var packet = new RemoteEntityPacket(entity.getId(), payload);
        AsyncExecutor.submitSend(level.getServer(), () ->
                CHANNEL.send(PacketDistributor.TRACKING_ENTITY.with(() -> entity), packet));
    }
}
