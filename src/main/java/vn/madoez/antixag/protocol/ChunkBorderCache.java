/*
 * AntiXag - Anti X-Ray protection for Paper/Spigot servers.
 * Copyright (C) 2026 Madoez Vn, BakiCode, Alexander Vn
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package vn.madoez.antixag.protocol;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, bounded cache of chunk boundary transparency bitmasks so async
 * chunk obfuscation on Netty or ProtocolLib worker threads never touches
 * non-thread-safe Bukkit {@code World#getBlockAt} APIs while still accurately
 * detecting exposed caves across chunk borders.
 *
 * <p>Each cached chunk stores 4 vertical wall transparency bitmasks
 * ({@code x=0}, {@code x=15}, {@code z=0}, {@code z=15}) plus a sparse map of
 * hidden-ore block state IDs resting directly on chunk seams (for
 * {@code FULL_VEIN} continuity across chunk boundaries).</p>
 */
public final class ChunkBorderCache {

    /** Conservative cap per world (~3 KB/entry -> max ~12 MB per world). */
    private static final int MAX_CHUNKS_PER_WORLD = 4096;

    private final Map<UUID, Map<Long, ChunkEdges>> byWorld = new ConcurrentHashMap<>();

    public void put(UUID worldId, int chunkX, int chunkZ, ChunkEdges edges) {
        if (worldId == null || edges == null) {
            return;
        }
        Map<Long, ChunkEdges> worldMap = byWorld.computeIfAbsent(worldId, id ->
                Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Long, ChunkEdges> eldest) {
                        return size() > MAX_CHUNKS_PER_WORLD;
                    }
                }));
        worldMap.put(chunkKey(chunkX, chunkZ), edges);
    }

    public ChunkEdges get(UUID worldId, int chunkX, int chunkZ) {
        if (worldId == null) {
            return null;
        }
        Map<Long, ChunkEdges> worldMap = byWorld.get(worldId);
        if (worldMap == null) {
            return null;
        }
        return worldMap.get(chunkKey(chunkX, chunkZ));
    }

    public void evictChunk(UUID worldId, int chunkX, int chunkZ) {
        if (worldId == null) {
            return;
        }
        Map<Long, ChunkEdges> worldMap = byWorld.get(worldId);
        if (worldMap != null) {
            worldMap.remove(chunkKey(chunkX, chunkZ));
        }
    }

    public void evictWorld(UUID worldId) {
        if (worldId != null) {
            byWorld.remove(worldId);
        }
    }

    public void clearAll() {
        byWorld.clear();
    }

    public static long chunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    /**
     * Compact snapshot of the four vertical chunk walls ({@code x=0}, {@code x=15},
     * {@code z=0}, {@code z=15}).
     */
    public static final class ChunkEdges {

        private final int minY;
        private final int sectionCount;
        // Each wall bitset has sectionCount * 4 longs (256 bits per 16x16 wall face).
        private final long[] westTransparent;   // local x == 0
        private final long[] eastTransparent;   // local x == 15
        private final long[] northTransparent;  // local z == 0
        private final long[] southTransparent;  // local z == 15

        public ChunkEdges(int minY, int sectionCount) {
            this.minY = minY;
            this.sectionCount = sectionCount;
            int longs = Math.max(0, sectionCount) * 4;
            this.westTransparent = new long[longs];
            this.eastTransparent = new long[longs];
            this.northTransparent = new long[longs];
            this.southTransparent = new long[longs];
        }

        public void markWestTransparent(int sectionIdx, int ly, int lz) {
            setBit(westTransparent, sectionIdx, (ly << 4) | lz);
        }

        public void markEastTransparent(int sectionIdx, int ly, int lz) {
            setBit(eastTransparent, sectionIdx, (ly << 4) | lz);
        }

        public void markNorthTransparent(int sectionIdx, int ly, int lx) {
            setBit(northTransparent, sectionIdx, (ly << 4) | lx);
        }

        public void markSouthTransparent(int sectionIdx, int ly, int lx) {
            setBit(southTransparent, sectionIdx, (ly << 4) | lx);
        }

        private static void setBit(long[] words, int sectionIdx, int bit) {
            int idx = (sectionIdx << 2) + (bit >>> 6);
            if (idx >= 0 && idx < words.length) {
                words[idx] |= (1L << (bit & 63));
            }
        }

        private static boolean testBit(long[] words, int sectionIdx, int bit) {
            int idx = (sectionIdx << 2) + (bit >>> 6);
            return idx >= 0 && idx < words.length && (words[idx] & (1L << (bit & 63))) != 0L;
        }

        public boolean isTransparentAtLocal(int lx, int y, int lz) {
            int relY = y - minY;
            if (relY < 0) {
                return false;
            }
            int s = relY >> 4;
            if (s < 0 || s >= sectionCount) {
                return false;
            }
            int ly = relY & 15;
            if (lx == 0) {
                return testBit(westTransparent, s, (ly << 4) | (lz & 15));
            }
            if (lx == 15) {
                return testBit(eastTransparent, s, (ly << 4) | (lz & 15));
            }
            if (lz == 0) {
                return testBit(northTransparent, s, (ly << 4) | (lx & 15));
            }
            if (lz == 15) {
                return testBit(southTransparent, s, (ly << 4) | (lx & 15));
            }
            return false;
        }
    }
}
