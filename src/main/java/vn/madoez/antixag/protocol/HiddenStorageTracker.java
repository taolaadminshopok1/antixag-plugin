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
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lock-free, bounded, chunk-indexed registry of storage/base-ESP block
 * positions concealed during chunk sending.
 *
 * <p>Allows Netty packet listeners ({@code BLOCK_ENTITY_DATA},
 * {@code BLOCK_ACTION}) to suppress metadata for hidden storage blocks in O(1)
 * without touching Bukkit {@code World#getBlockAt}, while enabling the
 * main-thread proximity/line-of-sight scanner to reveal storage blocks
 * seamlessly when a player approaches them.</p>
 */
public final class HiddenStorageTracker {

    private static final int MAX_CHUNKS_PER_WORLD = 4096;
    private static final int MAX_ENTRIES_PER_CHUNK = 256;

    /** worldId -> chunkKey -> packedBlockPos set. */
    private final Map<UUID, Map<Long, Set<Long>>> byWorld = new ConcurrentHashMap<>();
    private final AtomicInteger totalTracked = new AtomicInteger();

    public void replaceChunk(UUID worldId, int chunkX, int chunkZ, long[] packedPositions, int count) {
        if (worldId == null) {
            return;
        }
        long ck = ChunkBorderCache.chunkKey(chunkX, chunkZ);
        if (packedPositions == null || count <= 0) {
            evictChunk(worldId, chunkX, chunkZ);
            return;
        }
        Map<Long, Set<Long>> chunks = byWorld.computeIfAbsent(worldId, id -> new ConcurrentHashMap<>());
        if (chunks.size() >= MAX_CHUNKS_PER_WORLD && !chunks.containsKey(ck)) {
            Iterator<Map.Entry<Long, Set<Long>>> it = chunks.entrySet().iterator();
            if (it.hasNext()) {
                Map.Entry<Long, Set<Long>> evicted = it.next();
                it.remove();
                totalTracked.addAndGet(-evicted.getValue().size());
            }
        }
        Set<Long> updated = ConcurrentHashMap.newKeySet(Math.min(count, MAX_ENTRIES_PER_CHUNK));
        int limit = Math.min(count, MAX_ENTRIES_PER_CHUNK);
        for (int i = 0; i < limit; i++) {
            updated.add(packedPositions[i]);
        }
        Set<Long> previous = chunks.put(ck, updated);
        int delta = updated.size() - (previous == null ? 0 : previous.size());
        if (delta != 0) {
            totalTracked.addAndGet(delta);
        }
    }

    public void add(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return;
        }
        Map<Long, Set<Long>> chunks = byWorld.computeIfAbsent(worldId, id -> new ConcurrentHashMap<>());
        long ck = ChunkBorderCache.chunkKey(x >> 4, z >> 4);
        Set<Long> set = chunks.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet());
        if (set.size() < MAX_ENTRIES_PER_CHUNK && set.add(packPos(x, y, z))) {
            totalTracked.incrementAndGet();
        }
    }

    public void remove(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return;
        }
        Map<Long, Set<Long>> chunks = byWorld.get(worldId);
        if (chunks == null) {
            return;
        }
        long ck = ChunkBorderCache.chunkKey(x >> 4, z >> 4);
        Set<Long> set = chunks.get(ck);
        if (set != null && set.remove(packPos(x, y, z))) {
            totalTracked.decrementAndGet();
            if (set.isEmpty()) {
                chunks.remove(ck);
            }
        }
    }

    /**
     * Lock-free O(1) check safe to invoke from Netty I/O threads.
     */
    public boolean isTrackedHidden(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return false;
        }
        Map<Long, Set<Long>> chunks = byWorld.get(worldId);
        if (chunks == null) {
            return false;
        }
        Set<Long> set = chunks.get(ChunkBorderCache.chunkKey(x >> 4, z >> 4));
        return set != null && set.contains(packPos(x, y, z));
    }

    public Set<Long> chunkEntries(UUID worldId, int chunkX, int chunkZ) {
        if (worldId == null) {
            return Collections.emptySet();
        }
        Map<Long, Set<Long>> chunks = byWorld.get(worldId);
        if (chunks == null) {
            return Collections.emptySet();
        }
        Set<Long> set = chunks.get(ChunkBorderCache.chunkKey(chunkX, chunkZ));
        return set == null || set.isEmpty() ? Collections.emptySet() : set;
    }

    public void evictChunk(UUID worldId, int chunkX, int chunkZ) {
        if (worldId == null) {
            return;
        }
        Map<Long, Set<Long>> chunks = byWorld.get(worldId);
        if (chunks == null) {
            return;
        }
        Set<Long> removed = chunks.remove(ChunkBorderCache.chunkKey(chunkX, chunkZ));
        if (removed != null) {
            totalTracked.addAndGet(-removed.size());
        }
    }

    public void evictWorld(UUID worldId) {
        if (worldId == null) {
            return;
        }
        Map<Long, Set<Long>> removed = byWorld.remove(worldId);
        if (removed != null) {
            int count = 0;
            for (Set<Long> s : removed.values()) {
                count += s.size();
            }
            totalTracked.addAndGet(-count);
        }
    }

    public void clearAll() {
        byWorld.clear();
        totalTracked.set(0);
    }

    public int totalTracked() {
        return Math.max(0, totalTracked.get());
    }

    public static long packPos(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38)
                | ((long) (z & 0x3FFFFFF) << 12)
                | ((y + 2048) & 0xFFFL);
    }

    public static int unpackX(long packed) {
        int x = (int) ((packed >> 38) & 0x3FFFFFF);
        return (x & 0x2000000) != 0 ? x - 0x4000000 : x;
    }

    public static int unpackY(long packed) {
        return (int) (packed & 0xFFFL) - 2048;
    }

    public static int unpackZ(long packed) {
        int z = (int) ((packed >> 12) & 0x3FFFFFF);
        return (z & 0x2000000) != 0 ? z - 0x4000000 : z;
    }
}
