package com.gto.datasynclib.network;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Each level owns its watcher counts. Forge events and async sync workers share a short
 * per-level lock so changes never require copying every tracked chunk.
 */
public final class TrackedChunkIndex {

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
        var tracker = LEVELS.get(level);
        return tracker != null && tracker.contains(ChunkPos.asLong(pos));
    }

    private static final class LevelTracker {

        private final Long2IntOpenHashMap watcherCounts = new Long2IntOpenHashMap();

        private synchronized boolean contains(long chunkKey) {
            return watcherCounts.containsKey(chunkKey);
        }

        private synchronized void watch(long chunkKey) {
            watcherCounts.addTo(chunkKey, 1);
        }

        private synchronized void unwatch(long chunkKey) {
            int count = watcherCounts.get(chunkKey);
            if (count == 1) watcherCounts.remove(chunkKey);
            else if (count > 1) watcherCounts.put(chunkKey, count - 1);
        }
    }
}
