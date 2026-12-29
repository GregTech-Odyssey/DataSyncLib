package com.gto.datasynclib.forge;

import com.gto.datasynclib.network.DataSyncNetwork;
import com.gto.datasynclib.network.TrackedChunkIndex;
import com.gto.datasynclib.util.AsyncExecutor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.ChunkWatchEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.loading.FMLLoader;

/**
 * Session-scoped listeners for the library's own background executors: the server executor runs
 * between {@link ServerAboutToStartEvent} and {@link ServerStoppedEvent}, the client one between a
 * login and the matching logout.
 *
 * <p>The client listeners live in {@link ClientHooks} on purpose: that nested class is the only
 * place naming {@code net.minecraftforge.client.event.ClientPlayerNetworkEvent}, so a dedicated
 * server never resolves a client-only event class just because this common class was loaded.</p>
 *
 * <p>Listeners are registered with the explicit event class overload of
 * {@link net.minecraftforge.eventbus.api.IEventBus#addListener(EventPriority, boolean, Class,
 * java.util.function.Consumer)}: the generic form would have to infer the event type from the
 * method reference, which is exactly the case the event bus cannot resolve.</p>
 */
public final class DataSyncEvent {

    public static final AsyncExecutor SERVER_ASYNC_TICK_EXECUTOR = new AsyncExecutor(50);
    public static final AsyncExecutor CLIENT_ASYNC_TICK_EXECUTOR = new AsyncExecutor(50);

    private static boolean initialized;

    /**
     * Registers the listeners once; called from the mod constructor.
     */
    public static void init() {
        if (initialized) return;
        initialized = true;
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerAboutToStartEvent.class,
                (ServerAboutToStartEvent event) -> SERVER_ASYNC_TICK_EXECUTOR.activate());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppedEvent.class,
                (ServerStoppedEvent event) -> {
                    SERVER_ASYNC_TICK_EXECUTOR.cancel();
                    TrackedChunkIndex.clearAll();
                });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ChunkWatchEvent.Watch.class,
                (ChunkWatchEvent.Watch event) -> TrackedChunkIndex.onChunkWatch(event.getLevel(), event.getPos(), event.getPlayer().getUUID()));
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ChunkWatchEvent.UnWatch.class,
                (ChunkWatchEvent.UnWatch event) -> TrackedChunkIndex.onChunkUnwatch(event.getLevel(), event.getPos(), event.getPlayer().getUUID()));
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class,
                (PlayerEvent.PlayerLoggedOutEvent event) -> {
                    if (event.getEntity() instanceof ServerPlayer player) {
                        TrackedChunkIndex.onPlayerRemoved(player.getUUID());
                    }
                });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerChangedDimensionEvent.class,
                (PlayerEvent.PlayerChangedDimensionEvent event) -> {
                    if (event.getEntity() instanceof ServerPlayer player) {
                        TrackedChunkIndex.onPlayerChangedDimension(event.getFrom(), player.getUUID());
                    }
                });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ChunkEvent.Unload.class,
                (ChunkEvent.Unload event) -> {
                    if (event.getLevel() instanceof ServerLevel serverLevel) {
                        TrackedChunkIndex.onChunkUnload(serverLevel, event.getChunk().getPos());
                    }
                });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, LevelEvent.Unload.class,
                (LevelEvent.Unload event) -> {
                    if (event.getLevel() instanceof ServerLevel serverLevel) {
                        TrackedChunkIndex.onLevelUnload(serverLevel);
                    }
                });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, TickEvent.PlayerTickEvent.class,
                DataSyncNetwork::tickMenu);
        if (FMLLoader.getDist().isClient()) {
            ClientHooks.init();
        }
    }

    /**
     * Client-only listeners, kept in their own class so the dedicated server never loads it.
     */
    private static final class ClientHooks {

        private static void init() {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false,
                    net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn.class,
                    (net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn event) ->
                            CLIENT_ASYNC_TICK_EXECUTOR.activate());
            MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false,
                    net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut.class,
                    (net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) ->
                            CLIENT_ASYNC_TICK_EXECUTOR.cancel());
        }
    }

}
