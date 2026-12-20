package com.gto.datasynclib.network;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Lock-free concurrent index of chunks currently watched by at least one player on each server level.
 *
 * <p>Updated exclusively on the server main thread via Forge chunk-watch events; read from any thread
 * (including {@code DataSyncEvent.SERVER_ASYNC_TICK_EXECUTOR}) through a single volatile snapshot
 * reference per level so untracked loaded chunks skip incremental sync serialization without touching
 * non-thread-safe {@code ChunkMap} internals.</p>
 */
public final class TrackedChunkIndex {

    private static final LongOpenHashSet EMPTY = new LongOpenHashSet(0);
    private static final ConcurrentHashMap<ServerLevel, LevelTracker> LEVELS = new ConcurrentHashMap<>();

    private TrackedChunkIndex() {}

    public static void onChunkWatch(ServerLevel level, ChunkPos pos) {
        LEVELS.computeIfAbsent(level, ignored -> new LevelTracker()).watch(pos.toLong());
    }

    public static void onChunkUnwatch(ServerLevel level, ChunkPos pos) {
        var tracker = LEVELS.get(level);
        if (tracker != null) tracker.unwatch(pos.toLong());
    }

    public static void onLevelUnload(ServerLevel level) {
        LEVELS.remove(level);
    }

    public static void clearAll() {
        LEVELS.clear();
    }

    /**
     * Returns {@code true} if at least one player is currently tracking the chunk containing {@code pos}.
     * Safe to call from off-thread sync workers.
     */
    public static boolean isTracked(ServerLevel level, BlockPos pos) {
        var server = level.getServer();
        if (server == null || server.getPlayerCount() == 0) return false;
        var tracker = LEVELS.get(level);
        if (tracker == null) return false;
        var snapshot = tracker.trackedSnapshot;
        return !snapshot.isEmpty() && snapshot.contains(ChunkPos.asLong(pos));
    }

    private static final class LevelTracker {

        private final Long2IntOpenHashMap watcherCounts = new Long2IntOpenHashMap();
        private volatile LongOpenHashSet trackedSnapshot = EMPTY;

        private LevelTracker() {
            watcherCounts.defaultReturnValue(0);
        }

        private void watch(long chunkKey) {
            int prev = watcherCounts.addTo(chunkKey, 1);
            if (prev == 0) {
                var next = trackedSnapshot.isEmpty() ? new LongOpenHashSet(4) : trackedSnapshot.clone();
                next.add(chunkKey);
                trackedSnapshot = next;
            }
        }

        private void unwatch(long chunkKey) {
            int prev = watcherCounts.get(chunkKey);
            if (prev <= 0) return;
            if (prev == 1) {
                watcherCounts.remove(chunkKey);
                if (watcherCounts.isEmpty()) {
                    trackedSnapshot = EMPTY;
                } else {
                    var next = trackedSnapshot.clone();
                    next.remove(chunkKey);
                    trackedSnapshot = next;
                }
            } else {
                watcherCounts.put(chunkKey, prev - 1);
            }
        }
    }
}
