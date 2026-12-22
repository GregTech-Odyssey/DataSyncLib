package com.gto.datasynclib.network;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Each level tracks the players that have actually started watching each chunk.
 */
public final class TrackedChunkIndex {

    private static final ConcurrentHashMap<ServerLevel, LevelTracker> LEVELS = new ConcurrentHashMap<>();

    private TrackedChunkIndex() {}

    public static void onChunkWatch(ServerLevel level, ChunkPos pos, UUID playerId) {
        LEVELS.computeIfAbsent(level, ignored -> new LevelTracker()).watch(pos.toLong(), playerId);
    }

    public static void onChunkUnwatch(ServerLevel level, ChunkPos pos, UUID playerId) {
        var tracker = LEVELS.get(level);
        if (tracker != null) tracker.unwatch(pos.toLong(), playerId);
    }

    public static void onPlayerRemoved(UUID playerId) {
        LEVELS.values().forEach(tracker -> tracker.removePlayer(playerId));
    }

    public static void onPlayerChangedDimension(ResourceKey<Level> from, UUID playerId) {
        LEVELS.forEach((level, tracker) -> {
            if (level.dimension().equals(from)) tracker.removePlayer(playerId);
        });
    }

    public static void onChunkUnload(ServerLevel level, ChunkPos pos) {
        var tracker = LEVELS.get(level);
        if (tracker != null) tracker.unload(pos.toLong());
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

        private final Long2ObjectOpenHashMap<ObjectOpenHashSet<UUID>> watchers = new Long2ObjectOpenHashMap<>();

        private synchronized boolean contains(long chunkKey) {
            return watchers.containsKey(chunkKey);
        }

        private synchronized void watch(long chunkKey, UUID playerId) {
            watchers.computeIfAbsent(chunkKey, ignored -> new ObjectOpenHashSet<>(1)).add(playerId);
        }

        private synchronized void removePlayer(UUID playerId) {
            var iterator = watchers.long2ObjectEntrySet().fastIterator();
            while (iterator.hasNext()) {
                var players = iterator.next().getValue();
                players.remove(playerId);
                if (players.isEmpty()) iterator.remove();
            }
        }

        private synchronized void unwatch(long chunkKey, UUID playerId) {
            var players = watchers.get(chunkKey);
            if (players != null && players.remove(playerId) && players.isEmpty()) watchers.remove(chunkKey);
        }

        private synchronized void unload(long chunkKey) {
            watchers.remove(chunkKey);
        }
    }
}
