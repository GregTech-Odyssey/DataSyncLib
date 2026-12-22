package com.gto.datasynclib.network;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.Set;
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

        private final ConcurrentHashMap<Long, Set<UUID>> watchers = new ConcurrentHashMap<>();

        private boolean contains(long chunkKey) {
            return watchers.containsKey(chunkKey);
        }

        private void watch(long chunkKey, UUID playerId) {
            watchers.computeIfAbsent(chunkKey, ignored -> ConcurrentHashMap.newKeySet()).add(playerId);
        }

        private void removePlayer(UUID playerId) {
            watchers.forEach((chunkKey, players) -> watchers.computeIfPresent(chunkKey, (ignored, current) -> {
                current.remove(playerId);
                return current.isEmpty() ? null : current;
            }));
        }

        private void unwatch(long chunkKey, UUID playerId) {
            watchers.computeIfPresent(chunkKey, (ignored, players) -> {
                players.remove(playerId);
                return players.isEmpty() ? null : players;
            });
        }
    }
}
