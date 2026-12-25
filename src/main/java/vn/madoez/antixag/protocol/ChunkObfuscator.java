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

import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.engine.BlockSource;
import vn.madoez.antixag.engine.Camouflage;
import vn.madoez.antixag.engine.VeinGrouper;
import vn.madoez.antixag.util.BlockPos;

import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.GlobalPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.Palette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.SingletonPalette;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dual-mode, Zero-GC chunk obfuscation engine for Paper/Purpur 1.21.x / 1.21.11.
 *
 * <p>Supports both direct PacketEvents {@link Column} / {@link Chunk_v1_18} /
 * {@link DataPalette} in-place mutation (Zero-GC Netty production path) and
 * raw wire {@code byte[]} section rewriting (for wire-format verification and
 * tests). Uses precomputed immutable {@link WorldLookupTable} primitive arrays
 * ({@code boolean[] isHiddenTarget}, {@code boolean[] isOccludingSolid},
 * {@code int[] replacementStateId}) so Netty hot loops execute strictly in O(1)
 * without allocating objects or calling Bukkit {@code World}/{@code Block} APIs.</p>
 */
public final class ChunkObfuscator {

    /** The six axis-aligned face neighbors of a block. */
    private static final int[][] OFFSETS = {
            {1, 0, 0}, {-1, 0, 0},
            {0, 1, 0}, {0, -1, 0},
            {0, 0, 1}, {0, 0, -1}
    };

    private static final long DECOY_SEED_SALT = 0x9E3779B97F4A7C15L;
    private static final long DECOY_SHAPE_SALT = 0xD1B54A32D192ED03L;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private final BlockStateRegistry registry;
    private final Random random;
    private final long sessionSalt;
    private final ServerVersion.ChunkWireFormat defaultWireFormat;
    private final Map<TableKey, WorldLookupTable> lookupCache = new ConcurrentHashMap<>();

    public ChunkObfuscator(BlockStateRegistry registry, Random random) {
        this(registry, random, random != null ? random.nextLong() : System.nanoTime(),
                ServerVersion.detect().wireFormat());
    }

    public ChunkObfuscator(BlockStateRegistry registry,
                           Random random,
                           long sessionSalt,
                           ServerVersion.ChunkWireFormat defaultWireFormat) {
        this.registry = registry;
        this.random = random;
        this.sessionSalt = sessionSalt;
        this.defaultWireFormat = defaultWireFormat == null
                ? ServerVersion.ChunkWireFormat.V1_21_5
                : defaultWireFormat;
    }

    /** Clears precomputed lookup table caches cleanly on plugin reload. */
    public void clearCaches() {
        lookupCache.clear();
    }

    /**
     * Returns (and caches) the immutable precomputed {@link WorldLookupTable}
     * for the given settings and dimension environment.
     */
    public WorldLookupTable lookupTable(WorldSettings settings, World.Environment environment) {
        World.Environment env = environment == null ? World.Environment.NORMAL : environment;
        return lookupCache.computeIfAbsent(
                new TableKey(settings, env),
                k -> WorldLookupTable.build(registry, k.settings(), k.environment()));
    }

    private record TableKey(WorldSettings settings, World.Environment environment) {
    }

    /**
     * Result of a PacketEvents {@link Column} obfuscation pass.
     */
    public static final class ColumnResult {

        private final boolean modified;
        private final int hiddenCount;
        private final int storageHiddenCount;
        private final int fakeCount;
        private final TileEntity[] filteredTileEntities;

        ColumnResult(boolean modified,
                     int hiddenCount,
                     int storageHiddenCount,
                     int fakeCount,
                     TileEntity[] filteredTileEntities) {
            this.modified = modified;
            this.hiddenCount = hiddenCount;
            this.storageHiddenCount = storageHiddenCount;
            this.fakeCount = fakeCount;
            this.filteredTileEntities = filteredTileEntities;
        }

        static ColumnResult untouched() {
            return new ColumnResult(false, 0, 0, 0, null);
        }

        public boolean modified() {
            return modified;
        }

        public int hiddenCount() {
            return hiddenCount;
        }

        public int storageHiddenCount() {
            return storageHiddenCount;
        }

        public int fakeCount() {
            return fakeCount;
        }

        /** Non-null only when one or more concealed TileEntities were stripped. */
        public TileEntity[] filteredTileEntities() {
            return filteredTileEntities;
        }
    }

    /**
     * Result of a raw wire {@code byte[]} chunk rewrite.
     */
    public static final class Result {

        private final byte[] buffer;
        private final int hiddenCount;
        private final int fakeCount;
        private final int originX;
        private final int originZ;
        private final int minY;
        private final long[] concealedBitset;
        private final int sectionCount;
        private final int[] concealedPackedIndices;

        Result(byte[] buffer,
               int hiddenCount,
               int fakeCount,
               int originX,
               int originZ,
               int minY,
               long[] concealedBitset,
               int sectionCount,
               int[] concealedPackedIndices) {
            this.buffer = buffer;
            this.hiddenCount = hiddenCount;
            this.fakeCount = fakeCount;
            this.originX = originX;
            this.originZ = originZ;
            this.minY = minY;
            this.concealedBitset = concealedBitset;
            this.sectionCount = sectionCount;
            this.concealedPackedIndices = concealedPackedIndices;
        }

        static Result untouched(byte[] buffer) {
            return new Result(buffer, 0, 0, 0, 0, 0, null, 0, null);
        }

        public byte[] buffer() {
            return buffer;
        }

        public int hiddenCount() {
            return hiddenCount;
        }

        public int fakeCount() {
            return fakeCount;
        }

        public boolean isConcealedAt(int x, int y, int z) {
            if (concealedBitset == null || hiddenCount <= 0) {
                return false;
            }
            int lx = x - originX;
            int lz = z - originZ;
            int relY = y - minY;
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || relY < 0) {
                return false;
            }
            int s = relY >> 4;
            if (s < 0 || s >= sectionCount) {
                return false;
            }
            int bitIdx = (s << 12) | ((relY & 15) << 8) | (lz << 4) | lx;
            int word = bitIdx >>> 6;
            return word < concealedBitset.length && (concealedBitset[word] & (1L << (bitIdx & 63))) != 0L;
        }

        public Set<BlockPos> hiddenPositions() {
            if (hiddenCount <= 0 || concealedPackedIndices == null) {
                return Collections.emptySet();
            }
            return new AbstractSet<>() {
                @Override
                public Iterator<BlockPos> iterator() {
                    return new Iterator<>() {
                        private int cursor;

                        @Override
                        public boolean hasNext() {
                            return cursor < hiddenCount;
                        }

                        @Override
                        public BlockPos next() {
                            int packed = concealedPackedIndices[cursor++];
                            int s = packed >>> 12;
                            int idx = packed & 0xFFF;
                            return new BlockPos(
                                    originX + (idx & 15),
                                    minY + (s << 4) + ((idx >> 8) & 15),
                                    originZ + ((idx >> 4) & 15));
                        }
                    };
                }

                @Override
                public boolean contains(Object o) {
                    if (!(o instanceof BlockPos pos)) {
                        return false;
                    }
                    return isConcealedAt(pos.x(), pos.y(), pos.z());
                }

                @Override
                public int size() {
                    return hiddenCount;
                }
            };
        }
    }

    // =========================================================================
    //  PacketEvents Column / Chunk_v1_18 Zero-GC Production Path (Netty-Safe)
    // =========================================================================

    /**
     * Rewrites a PacketEvents {@link Column} in place using precomputed
     * {@link WorldLookupTable} primitive arrays. Strictly Netty-safe: never
     * invokes Bukkit {@code World} or {@code Block} APIs.
     */
    public ColumnResult obfuscateColumn(Column column,
                                        UUID worldId,
                                        int minY,
                                        int maxY,
                                        World.Environment environment,
                                        WorldSettings settings,
                                        WorldSettings.EngineMode effectiveMode,
                                        ChunkBorderCache borderCache,
                                        HiddenStorageTracker storageTracker,
                                        double playerX,
                                        double playerY,
                                        double playerZ,
                                        boolean hasPlayerPos,
                                        Set<BlockPos> playerPlacedExclusions) {
        if (column == null || settings == null || !settings.enabled()
                || effectiveMode == null || effectiveMode == WorldSettings.EngineMode.OFF) {
            return ColumnResult.untouched();
        }
        BaseChunk[] rawChunks = column.getChunks();
        if (rawChunks == null || rawChunks.length == 0) {
            return ColumnResult.untouched();
        }

        World.Environment env = environment == null ? World.Environment.NORMAL : environment;
        WorldLookupTable table = lookupTable(settings, env);
        boolean checkDecoys = effectiveMode == WorldSettings.EngineMode.DECOY;
        if (!table.hasAnyTargets() && !checkDecoys) {
            return ColumnResult.untouched();
        }

        int sectionCount = rawChunks.length;
        int chunkX = column.getX();
        int chunkZ = column.getZ();

        Scratch scratch = SCRATCH.get();
        scratch.prepareColumnSections(sectionCount);

        boolean anyPotentialWork = false;
        for (int s = 0; s < sectionCount; s++) {
            BaseChunk base = rawChunks[s];
            Chunk_v1_18 sec = (base instanceof Chunk_v1_18 c) ? c : null;
            DataPalette dp = sec != null ? sec.getChunkData() : null;
            int baseY = minY + (s << 4);
            boolean inOreY = baseY + 15 >= settings.minY() && baseY <= settings.maxY();
            boolean inDecoyY = checkDecoys
                    && baseY + 15 >= settings.decoyMinY() && baseY <= settings.decoyMaxY();
            boolean checkStorage = table.hasAnyStorageTargets();

            boolean hasOre = false;
            boolean hasStorage = false;
            boolean hasHost = false;

            if (sec != null && !sec.isEmpty() && dp != null && dp.palette != null) {
                Palette pal = dp.palette;
                if (pal instanceof SingletonPalette) {
                    int singleId = pal.idToState(0);
                    hasOre = inOreY && table.isOreTarget(singleId);
                    hasStorage = checkStorage && table.isStorageTarget(singleId);
                    hasHost = inDecoyY && table.isHostRock(singleId);
                } else if (pal instanceof GlobalPalette) {
                    hasOre = inOreY && table.hasAnyTargets();
                    hasStorage = checkStorage;
                    hasHost = inDecoyY;
                } else {
                    int palSize = pal.size();
                    for (int p = 0; p < palSize; p++) {
                        int sid = pal.idToState(p);
                        if (!hasOre && inOreY && table.isOreTarget(sid)) {
                            hasOre = true;
                        }
                        if (!hasStorage && checkStorage && table.isStorageTarget(sid)) {
                            hasStorage = true;
                        }
                        if (!hasHost && inDecoyY && table.isHostRock(sid)) {
                            hasHost = true;
                        }
                        if ((hasOre || !inOreY) && (hasStorage || !checkStorage) && (hasHost || !inDecoyY)) {
                            break;
                        }
                    }
                }
            }
            if (hasOre || hasStorage || hasHost) {
                anyPotentialWork = true;
            }
            scratch.colSections[s] = sec;
            scratch.colPalettes[s] = dp;
            scratch.colHasOre[s] = hasOre;
            scratch.colHasStorage[s] = hasStorage;
            scratch.colHasHost[s] = hasHost;
        }

        // Always snapshot border occlusion walls before mutation (for neighboring chunks).
        if (borderCache != null && worldId != null) {
            recordColumnBorders(borderCache, worldId, chunkX, chunkZ, minY, scratch, sectionCount, table);
        }

        if (!anyPotentialWork) {
            if (storageTracker != null && worldId != null && settings.storageHidingEnabled()) {
                storageTracker.evictChunk(worldId, chunkX, chunkZ);
            }
            return ColumnResult.untouched();
        }

        ChunkBorderCache.ChunkEdges westEdge = null;
        ChunkBorderCache.ChunkEdges eastEdge = null;
        ChunkBorderCache.ChunkEdges northEdge = null;
        ChunkBorderCache.ChunkEdges southEdge = null;
        if (borderCache != null && worldId != null) {
            westEdge = borderCache.get(worldId, chunkX - 1, chunkZ);
            eastEdge = borderCache.get(worldId, chunkX + 1, chunkZ);
            northEdge = borderCache.get(worldId, chunkX, chunkZ - 1);
            southEdge = borderCache.get(worldId, chunkX, chunkZ + 1);
        }

        ColumnContext ctx = scratch.colContext;
        ctx.init(scratch.colSections, scratch.colPalettes, scratch.colHasOre, scratch.colHasStorage,
                scratch.colHasHost, sectionCount, chunkX, chunkZ, minY, maxY,
                table, settings, westEdge, eastEdge, northEdge, southEdge,
                playerX, playerY, playerZ, hasPlayerPos, playerPlacedExclusions);

        int hiddenOres = concealColumnOres(ctx);
        int hiddenStorage = table.hasAnyStorageTargets() ? concealColumnStorage(ctx) : 0;
        int totalHidden = hiddenOres + hiddenStorage;
        int fakeCount = checkDecoys ? injectColumnDecoyVeins(ctx) : 0;

        if (storageTracker != null && worldId != null && settings.storageHidingEnabled()) {
            storageTracker.replaceChunk(worldId, chunkX, chunkZ,
                    ctx.concealedStoragePacked, ctx.concealedStorageCount);
        }

        if (totalHidden == 0 && fakeCount == 0) {
            return ColumnResult.untouched();
        }

        TileEntity[] filteredTiles = filterColumnTileEntities(column, ctx, totalHidden);
        return new ColumnResult(true, totalHidden, hiddenStorage, fakeCount, filteredTiles);
    }

    private void recordColumnBorders(ChunkBorderCache cache,
                                     UUID worldId,
                                     int chunkX,
                                     int chunkZ,
                                     int minY,
                                     Scratch scratch,
                                     int sectionCount,
                                     WorldLookupTable table) {
        ChunkBorderCache.ChunkEdges edges = new ChunkBorderCache.ChunkEdges(minY, sectionCount);
        for (int s = 0; s < sectionCount; s++) {
            Chunk_v1_18 sec = scratch.colSections[s];
            DataPalette dp = scratch.colPalettes[s];
            if (sec == null || sec.isEmpty() || dp == null || dp.palette == null) {
                markEntireSectionWallTransparent(edges, s);
                continue;
            }
            if (dp.palette instanceof SingletonPalette) {
                int singleId = dp.palette.idToState(0);
                if (!table.isOccludingSolid(singleId)) {
                    markEntireSectionWallTransparent(edges, s);
                }
                continue;
            }
            for (int ly = 0; ly < 16; ly++) {
                for (int c = 0; c < 16; c++) {
                    if (!table.isOccludingSolid(dp.get(0, ly, c))) {
                        edges.markWestTransparent(s, ly, c);
                    }
                    if (!table.isOccludingSolid(dp.get(15, ly, c))) {
                        edges.markEastTransparent(s, ly, c);
                    }
                    if (!table.isOccludingSolid(dp.get(c, ly, 0))) {
                        edges.markNorthTransparent(s, ly, c);
                    }
                    if (!table.isOccludingSolid(dp.get(c, ly, 15))) {
                        edges.markSouthTransparent(s, ly, c);
                    }
                }
            }
        }
        cache.put(worldId, chunkX, chunkZ, edges);
    }

    private static void markEntireSectionWallTransparent(ChunkBorderCache.ChunkEdges edges, int sectionIdx) {
        for (int ly = 0; ly < 16; ly++) {
            for (int c = 0; c < 16; c++) {
                edges.markWestTransparent(sectionIdx, ly, c);
                edges.markEastTransparent(sectionIdx, ly, c);
                edges.markNorthTransparent(sectionIdx, ly, c);
                edges.markSouthTransparent(sectionIdx, ly, c);
            }
        }
    }

    private int concealColumnOres(ColumnContext ctx) {
        WorldLookupTable table = ctx.table;
        WorldSettings settings = ctx.settings;
        boolean checkExclusions = ctx.playerPlacedExclusions != null
                && !ctx.playerPlacedExclusions.isEmpty()
                && !settings.hidePlacedBlocks();

        int oreCount = 0;
        for (int s = 0; s < ctx.sectionCount; s++) {
            if (!ctx.hasOre[s]) {
                continue;
            }
            DataPalette dp = ctx.palettes[s];
            if (dp == null) {
                continue;
            }
            int baseY = ctx.minY + (s << 4);
            for (int ly = 0; ly < 16; ly++) {
                int wy = baseY + ly;
                if (wy < settings.minY() || wy > settings.maxY()) {
                    continue;
                }
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int id = dp.get(lx, ly, lz);
                        if (!table.isOreTarget(id)) {
                            continue;
                        }
                        if (checkExclusions
                                && ctx.playerPlacedExclusions.contains(
                                new BlockPos(ctx.originX + lx, wy, ctx.originZ + lz))) {
                            continue;
                        }
                        int packed = packSectionIndex(s, lx, ly, lz);
                        ctx.addOre(packed);
                        ctx.markIsOre(packed);
                        oreCount++;
                    }
                }
            }
        }

        if (oreCount == 0) {
            return 0;
        }

        int hidden = 0;
        WorldSettings.HideMode hideMode = settings.hideMode();
        if (hideMode == WorldSettings.HideMode.ALL) {
            for (int k = 0; k < ctx.oreCount; k++) {
                if (concealColumnPacked(ctx, ctx.orePositions[k], false)) {
                    hidden++;
                }
            }
            return hidden;
        }

        for (int k = 0; k < ctx.oreCount; k++) {
            int startPacked = ctx.orePositions[k];
            if (ctx.isVisited(startPacked)) {
                continue;
            }
            Material targetMat = registry.materialOf(columnStateAtPacked(ctx, startPacked));
            if (targetMat == null) {
                ctx.markVisited(startPacked);
                continue;
            }

            int veinLen = collectColumnVeinPrimitive(ctx, startPacked, targetMat);
            if (hideMode == WorldSettings.HideMode.FULL_VEIN) {
                boolean veinOccluded = false;
                for (int v = 0; v < veinLen; v++) {
                    if (isColumnOccluded(ctx, ctx.veinBuf[v], false)) {
                        veinOccluded = true;
                        break;
                    }
                }
                if (veinOccluded) {
                    for (int v = 0; v < veinLen; v++) {
                        if (concealColumnPacked(ctx, ctx.veinBuf[v], false)) {
                            hidden++;
                        }
                    }
                }
            } else {
                // GRADUALLY / strict Mode 1: hide only strictly 6-face occluded blocks.
                for (int v = 0; v < veinLen; v++) {
                    int member = ctx.veinBuf[v];
                    if (isColumnOccluded(ctx, member, false)) {
                        if (concealColumnPacked(ctx, member, false)) {
                            hidden++;
                        }
                    }
                }
            }
        }
        return hidden;
    }

    private int concealColumnStorage(ColumnContext ctx) {
        WorldLookupTable table = ctx.table;
        WorldSettings settings = ctx.settings;
        double radius = settings.storageRevealRadius();
        double radiusSq = radius * radius;
        boolean checkExclusions = ctx.playerPlacedExclusions != null
                && !ctx.playerPlacedExclusions.isEmpty()
                && !settings.hidePlacedBlocks();

        int hiddenStorage = 0;
        for (int s = 0; s < ctx.sectionCount; s++) {
            if (!ctx.hasStorage[s]) {
                continue;
            }
            DataPalette dp = ctx.palettes[s];
            if (dp == null) {
                continue;
            }
            int baseY = ctx.minY + (s << 4);
            for (int ly = 0; ly < 16; ly++) {
                int wy = baseY + ly;
                for (int lz = 0; lz < 16; lz++) {
                    int wz = ctx.originZ + lz;
                    for (int lx = 0; lx < 16; lx++) {
                        int id = dp.get(lx, ly, lz);
                        if (!table.isStorageTarget(id)) {
                            continue;
                        }
                        int packed = packSectionIndex(s, lx, ly, lz);
                        if (ctx.isConcealedBit(packed)) {
                            continue;
                        }
                        int wx = ctx.originX + lx;
                        if (checkExclusions && ctx.playerPlacedExclusions.contains(new BlockPos(wx, wy, wz))) {
                            continue;
                        }

                        boolean occluded = isColumnOccluded(ctx, packed, false);
                        boolean beyondRadius = false;
                        if (!occluded && ctx.hasPlayerPos) {
                            double dx = (wx + 0.5) - ctx.playerX;
                            double dy = (wy + 0.5) - ctx.playerY;
                            double dz = (wz + 0.5) - ctx.playerZ;
                            beyondRadius = (dx * dx + dy * dy + dz * dz) > radiusSq;
                        }
                        if (occluded || beyondRadius) {
                            if (concealColumnPacked(ctx, packed, true)) {
                                hiddenStorage++;
                            }
                        }
                    }
                }
            }
        }
        return hiddenStorage;
    }

    private int collectColumnVeinPrimitive(ColumnContext ctx, int startPacked, Material targetMat) {
        int qHead = 0;
        int qTail = 0;
        int veinLen = 0;

        ctx.markVisited(startPacked);
        ctx.bfsQueue[qTail++] = startPacked;

        while (qHead < qTail && veinLen < VeinGrouper.DEFAULT_MAX_VEIN_SIZE) {
            int current = ctx.bfsQueue[qHead++];
            ctx.veinBuf[veinLen++] = current;
            if (veinLen >= VeinGrouper.DEFAULT_MAX_VEIN_SIZE) {
                break;
            }
            int s = current >>> 12;
            int idx = current & 0xFFF;
            int lx = idx & 15;
            int ly = (idx >> 8) & 15;
            int lz = (idx >> 4) & 15;

            for (int[] offset : OFFSETS) {
                int nlx = lx + offset[0];
                int nly = ly + offset[1];
                int nlz = lz + offset[2];
                int ns = s;
                if (nly < 0) {
                    ns--;
                    nly += 16;
                } else if (nly >= 16) {
                    ns++;
                    nly -= 16;
                }
                if (nlx < 0 || nlx > 15 || nlz < 0 || nlz > 15 || ns < 0 || ns >= ctx.sectionCount) {
                    continue;
                }
                int nPacked = packSectionIndex(ns, nlx, nly, nlz);
                if (ctx.isVisited(nPacked) || !ctx.isOreBit(nPacked)) {
                    continue;
                }
                if (registry.materialOf(columnStateAtPacked(ctx, nPacked)) != targetMat) {
                    continue;
                }
                ctx.markVisited(nPacked);
                if (qTail < ctx.bfsQueue.length) {
                    ctx.bfsQueue[qTail++] = nPacked;
                }
            }
        }
        return veinLen;
    }

    private int columnStateAtPacked(ColumnContext ctx, int packed) {
        int s = packed >>> 12;
        if (s < 0 || s >= ctx.sectionCount) {
            return 0;
        }
        DataPalette dp = ctx.palettes[s];
        if (dp == null) {
            return 0;
        }
        int idx = packed & 0xFFF;
        return dp.get(idx & 15, (idx >> 8) & 15, (idx >> 4) & 15);
    }

    /**
     * Strictly checks whether all 6 face neighbors of {@code packed} are opaque
     * occluding solid blocks without ever going out of bounds at chunk or
     * section edges.
     */
    private boolean isColumnOccluded(ColumnContext ctx, int packed, boolean forFakeOre) {
        int s = packed >>> 12;
        int idx = packed & 0xFFF;
        int lx = idx & 15;
        int ly = (idx >> 8) & 15;
        int lz = (idx >> 4) & 15;
        WorldLookupTable table = ctx.table;

        for (int[] offset : OFFSETS) {
            int nlx = lx + offset[0];
            int nly = ly + offset[1];
            int nlz = lz + offset[2];
            int ns = s;
            if (nly < 0) {
                ns--;
                nly += 16;
            } else if (nly >= 16) {
                ns++;
                nly -= 16;
            }
            int wy = ctx.minY + (ns << 4) + nly;
            if (wy < ctx.minY || (ctx.maxY > ctx.minY && wy >= ctx.maxY)) {
                // World floor (bedrock/void) or build ceiling never exposes ores.
                continue;
            }
            if (nlx >= 0 && nlx <= 15 && nlz >= 0 && nlz <= 15 && ns >= 0 && ns < ctx.sectionCount) {
                DataPalette dp = ctx.palettes[ns];
                if (dp == null) {
                    return false;
                }
                if (!table.isOccludingSolid(dp.get(nlx, nly, nlz))) {
                    return false;
                }
                continue;
            }

            if (isColumnExternalTransparent(ctx, nlx, wy, nlz, forFakeOre)) {
                return false;
            }
        }
        return true;
    }

    private boolean isColumnExternalTransparent(ColumnContext ctx,
                                                int nlx,
                                                int wy,
                                                int nlz,
                                                boolean forFakeOre) {
        ChunkBorderCache.ChunkEdges edge = null;
        int edgeLx = nlx;
        int edgeLz = nlz;
        if (nlx < 0) {
            edge = ctx.westEdge;
            edgeLx = 15;
        } else if (nlx > 15) {
            edge = ctx.eastEdge;
            edgeLx = 0;
        } else if (nlz < 0) {
            edge = ctx.northEdge;
            edgeLz = 15;
        } else if (nlz > 15) {
            edge = ctx.southEdge;
            edgeLz = 0;
        }
        if (edge != null) {
            return edge.isTransparentAtLocal(edgeLx, wy, edgeLz);
        }
        // Unverified neighbor off-main-thread: protect real ores conservatively,
        // never expose fake decoy ores on unverified chunk borders!
        return forFakeOre;
    }

    private boolean concealColumnPacked(ColumnContext ctx, int packed, boolean isStorage) {
        int s = packed >>> 12;
        if (s < 0 || s >= ctx.sectionCount) {
            return false;
        }
        DataPalette dp = ctx.palettes[s];
        if (dp == null) {
            return false;
        }
        int idx = packed & 0xFFF;
        int lx = idx & 15;
        int ly = (idx >> 8) & 15;
        int lz = (idx >> 4) & 15;
        int oldId = dp.get(lx, ly, lz);
        int wx = ctx.originX + lx;
        int wy = ctx.minY + (s << 4) + ly;
        int wz = ctx.originZ + lz;

        int replId = ctx.table.replacementFor(oldId, wx, wy, wz, sessionSalt);
        if (replId < 0 || replId == oldId) {
            return false;
        }
        dp.set(lx, ly, lz, replId);
        ctx.markConcealed(packed);
        if (isStorage) {
            ctx.recordConcealedStorage(wx, wy, wz);
        }
        return true;
    }

    /**
     * Injects deterministic hash-seeded, natural vein-shaped fake decoy ore
     * clusters into strictly 6-face occluded underground host rock blocks
     * within {@code [decoyMinY, decoyMaxY]}.
     *
     * <p>Never overwrites real ores, never corrupts skylight/blocklight, and
     * strictly guards chunk/section bounds at {@code x/z = 0, 15} and section
     * boundaries.</p>
     */
    private int injectColumnDecoyVeins(ColumnContext ctx) {
        WorldSettings settings = ctx.settings;
        WorldLookupTable table = ctx.table;
        int decoyMinY = settings.decoyMinY();
        int decoyMaxY = settings.decoyMaxY();
        int maxClusterSize = settings.maxDecoyClusterSize();
        // Scale seed rate down proportionally to mean vein cluster size so effective density stays balanced.
        double clusterScale = maxClusterSize <= 1 ? 1.0 : (maxClusterSize == 2 ? 1.6 : (maxClusterSize == 3 ? 2.1 : 2.5));
        int seedThreshold = Math.max(1, (int) Math.round((settings.fakeOreDensity() / clusterScale) * 65536.0));

        int fakeCount = 0;
        for (int s = 0; s < ctx.sectionCount; s++) {
            if (!ctx.hasHost[s]) {
                continue;
            }
            DataPalette dp = ctx.palettes[s];
            if (dp == null) {
                continue;
            }
            int baseY = ctx.minY + (s << 4);
            for (int ly = 0; ly < 16; ly++) {
                int wy = baseY + ly;
                if (wy < decoyMinY || wy > decoyMaxY) {
                    continue;
                }
                for (int lz = 0; lz < 16; lz++) {
                    int wz = ctx.originZ + lz;
                    for (int lx = 0; lx < 16; lx++) {
                        int packed = packSectionIndex(s, lx, ly, lz);
                        if (ctx.isOreBit(packed) || ctx.isConcealedBit(packed) || ctx.isDecoyBit(packed)) {
                            continue;
                        }
                        int hostId = dp.get(lx, ly, lz);
                        if (!table.isHostRock(hostId)) {
                            continue;
                        }
                        int wx = ctx.originX + lx;
                        long hash = Camouflage.mix64(wx, wy, wz, sessionSalt ^ DECOY_SEED_SALT);
                        if ((int) (hash & 0xFFFF) >= seedThreshold) {
                            continue;
                        }
                        int fakeId = table.decoyStateIdFor(hostId, wy, hash >>> 16);
                        if (fakeId < 0 || fakeId == hostId) {
                            continue;
                        }
                        if (!isColumnOccluded(ctx, packed, true)) {
                            continue;
                        }

                        long shapeHash = Camouflage.mix64(wx, wy, wz, sessionSalt ^ DECOY_SHAPE_SALT);
                        int[][] offsets = Camouflage.decoyClusterShape(shapeHash, maxClusterSize);
                        for (int[] off : offsets) {
                            int tlx = lx + off[0];
                            int tly = ly + off[1];
                            int tlz = lz + off[2];
                            int ts = s;
                            if (tly < 0) {
                                ts--;
                                tly += 16;
                            } else if (tly >= 16) {
                                ts++;
                                tly -= 16;
                            }
                            if (tlx < 0 || tlx > 15 || tlz < 0 || tlz > 15 || ts < 0 || ts >= ctx.sectionCount) {
                                continue;
                            }
                            int twy = ctx.minY + (ts << 4) + tly;
                            if (twy < decoyMinY || twy > decoyMaxY) {
                                continue;
                            }
                            DataPalette targetDp = ctx.palettes[ts];
                            if (targetDp == null) {
                                continue;
                            }
                            int targetPacked = packSectionIndex(ts, tlx, tly, tlz);
                            if (ctx.isOreBit(targetPacked) || ctx.isConcealedBit(targetPacked)
                                    || ctx.isDecoyBit(targetPacked)) {
                                continue;
                            }
                            int curId = targetDp.get(tlx, tly, tlz);
                            if (!table.isHostRock(curId) || curId == fakeId) {
                                continue;
                            }
                            if (!isColumnOccluded(ctx, targetPacked, true)) {
                                continue;
                            }
                            targetDp.set(tlx, tly, tlz, fakeId);
                            ctx.markDecoy(targetPacked);
                            fakeCount++;
                        }
                    }
                }
            }
        }
        return fakeCount;
    }

    private TileEntity[] filterColumnTileEntities(Column column, ColumnContext ctx, int totalHidden) {
        if (totalHidden <= 0) {
            return null;
        }
        TileEntity[] tiles = column.getTileEntities();
        if (tiles == null || tiles.length == 0) {
            return null;
        }
        List<TileEntity> kept = null;
        for (int i = 0; i < tiles.length; i++) {
            TileEntity te = tiles[i];
            if (te == null) {
                continue;
            }
            int packedByte = te.getPackedByte() & 0xFF;
            int localX = (packedByte >>> 4) & 0xF;
            int localZ = packedByte & 0xF;
            int wy = te.getYShort();
            if (ctx.isConcealedAtLocal(localX, wy, localZ)) {
                if (kept == null) {
                    kept = new ArrayList<>(tiles.length - 1);
                    for (int prev = 0; prev < i; prev++) {
                        if (tiles[prev] != null) {
                            kept.add(tiles[prev]);
                        }
                    }
                }
            } else if (kept != null) {
                kept.add(te);
            }
        }
        return kept == null ? null : kept.toArray(new TileEntity[0]);
    }

    private static int packSectionIndex(int s, int lx, int ly, int lz) {
        return (s << 12) | (ly << 8) | (lz << 4) | lx;
    }

    // =========================================================================
    //  Raw Wire byte[] Chunk Buffer Path (1.20.2 / 1.21.5-1.21.11 / 26.1+)
    // =========================================================================

    public Result obfuscate(byte[] buffer,
                            int chunkX,
                            int chunkZ,
                            int minY,
                            World world,
                            WorldSettings settings) {
        return obfuscate(buffer, chunkX, chunkZ, minY, world, settings, null);
    }

    public Result obfuscate(byte[] buffer,
                            int chunkX,
                            int chunkZ,
                            int minY,
                            World world,
                            WorldSettings settings,
                            Set<BlockPos> playerPlacedExclusions) {
        if (world == null) {
            return Result.untouched(buffer);
        }
        int maxY = world.getMaxHeight();
        boolean onPrimaryThread = Bukkit.getServer() == null || Bukkit.isPrimaryThread();
        BlockSource external = !onPrimaryThread ? null : (x, y, z) -> {
            if (y < minY || y >= maxY) {
                return Material.BEDROCK;
            }
            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                return null;
            }
            return world.getBlockAt(x, y, z).getType();
        };
        return obfuscate(buffer, world.getUID(), chunkX, chunkZ, minY, maxY,
                world.getEnvironment(), external, null, settings,
                defaultWireFormat, playerPlacedExclusions);
    }

    public Result obfuscate(byte[] buffer,
                            int chunkX,
                            int chunkZ,
                            int minY,
                            int maxY,
                            World.Environment environment,
                            BlockSource externalSource,
                            WorldSettings settings,
                            ServerVersion.ChunkWireFormat format,
                            Set<BlockPos> playerPlacedExclusions) {
        return obfuscate(buffer, null, chunkX, chunkZ, minY, maxY, environment,
                externalSource, null, settings, format, playerPlacedExclusions);
    }

    /**
     * Full Zero-GC wire-buffer obfuscation supporting both Mode 1 ({@code HIDE})
     * and Mode 2 ({@code DECOY}) with precomputed {@link WorldLookupTable} and
     * {@link ChunkBorderCache}.
     */
    public Result obfuscate(byte[] buffer,
                            UUID worldId,
                            int chunkX,
                            int chunkZ,
                            int minY,
                            int maxY,
                            World.Environment environment,
                            BlockSource externalSource,
                            ChunkBorderCache borderCache,
                            WorldSettings settings,
                            ServerVersion.ChunkWireFormat format,
                            Set<BlockPos> playerPlacedExclusions) {
        if (buffer == null || buffer.length == 0 || settings == null || !settings.enabled()) {
            return Result.untouched(buffer);
        }

        World.Environment env = environment == null ? World.Environment.NORMAL : environment;
        WorldLookupTable table = lookupTable(settings, env);
        boolean checkOres = table.hasAnyTargets();
        boolean checkFakes = settings.fakeOresEnabled() && settings.engineMode() != WorldSettings.EngineMode.OFF;
        if (!checkOres && !checkFakes) {
            return Result.untouched(buffer);
        }

        ServerVersion.ChunkWireFormat wire = format == null ? defaultWireFormat : format;
        int expectedSections = maxY > minY ? (maxY - minY) >> 4 : 24;
        boolean prefix = wire.hasLongArrayLengthPrefix();
        boolean hasFluidCount = wire.hasFluidCount();

        ByteCursor reader = new ByteCursor(buffer);
        Scratch scratch = SCRATCH.get();
        scratch.prepareSections(Math.max(24, expectedSections));

        int sectionCount = 0;
        boolean anyPotentialWork = false;
        while (reader.hasRemaining() && (expectedSections <= 0 || sectionCount < expectedSections)) {
            int start = reader.position();
            short blockStateCount = reader.readShort();
            short fluidCount = hasFluidCount ? reader.readShort() : 0;

            PalettedContainer blockStates = PalettedContainer.decodeBlockStates(reader, prefix);
            int biomeStart = reader.position();
            PalettedContainer.skipRawBiomes(reader, prefix);
            int end = reader.position();

            int baseY = minY + (sectionCount << 4);
            boolean inVerticalBounds = baseY + 15 >= settings.minY() && baseY <= settings.maxY();
            boolean inDecoyBounds = baseY + 15 >= settings.decoyMinY() && baseY <= settings.decoyMaxY();
            boolean hasOre = inVerticalBounds && checkOres && containsAnyTarget(blockStates, table);
            boolean hasHost = inDecoyBounds && checkFakes && containsAnyHost(blockStates, table);
            if (hasOre || hasHost) {
                anyPotentialWork = true;
            }
            scratch.setSection(sectionCount, start, end, biomeStart, end - biomeStart,
                    blockStateCount, fluidCount, baseY, blockStates, hasOre, hasHost);
            sectionCount++;
        }

        if (sectionCount == 0) {
            return Result.untouched(buffer);
        }

        int trailingStart = reader.position();
        int trailingLength = buffer.length - trailingStart;

        if (borderCache != null && worldId != null) {
            recordChunkBorders(borderCache, worldId, chunkX, chunkZ, minY, scratch, sectionCount, table);
        }

        if (!anyPotentialWork) {
            return Result.untouched(buffer);
        }

        ChunkBorderCache.ChunkEdges westEdge = null;
        ChunkBorderCache.ChunkEdges eastEdge = null;
        ChunkBorderCache.ChunkEdges northEdge = null;
        ChunkBorderCache.ChunkEdges southEdge = null;
        if (borderCache != null && worldId != null) {
            westEdge = borderCache.get(worldId, chunkX - 1, chunkZ);
            eastEdge = borderCache.get(worldId, chunkX + 1, chunkZ);
            northEdge = borderCache.get(worldId, chunkX, chunkZ - 1);
            southEdge = borderCache.get(worldId, chunkX, chunkZ + 1);
        }

        ConcealContext ctx = scratch.context;
        ctx.init(scratch.sections, sectionCount, chunkX, chunkZ, minY, maxY, env,
                externalSource, westEdge, eastEdge, northEdge, southEdge,
                settings, table, playerPlacedExclusions);

        int hiddenCount = concealOres(ctx);
        int fakeCount = checkFakes ? injectFakeOres(ctx) : 0;

        if (hiddenCount == 0 && fakeCount == 0) {
            return Result.untouched(buffer);
        }

        ByteCursor writer = scratch.encodeCursor;
        writer.position(0);
        writer.ensureCapacity(Math.max(128, buffer.length + 1024));

        int globalBits = Math.max(PalettedContainer.DEFAULT_GLOBAL_BITS, registry.globalBits());
        for (int s = 0; s < sectionCount; s++) {
            Section sec = scratch.sections[s];
            if (!sec.modified) {
                writer.writeBytes(buffer, sec.rawStart, sec.rawEnd - sec.rawStart);
                continue;
            }
            writer.writeShort(sec.blockStateCount);
            if (hasFluidCount) {
                writer.writeShort(sec.fluidCount);
            }
            PalettedContainer rebuilt = sec.blockStates.rebuild(
                    PalettedContainer.MIN_BLOCK_STATE_BITS,
                    Math.max(globalBits, sec.blockStates.bits()));
            rebuilt.encodeInto(writer, prefix);
            writer.writeBytes(buffer, sec.biomeStart, sec.biomeLength);
        }

        if (trailingLength > 0) {
            writer.writeBytes(buffer, trailingStart, trailingLength);
        }

        byte[] resultBytes = new byte[writer.position()];
        System.arraycopy(writer.data(), 0, resultBytes, 0, resultBytes.length);

        long[] concealedBitsetCopy = null;
        int[] concealedPackedCopy = null;
        if (hiddenCount > 0) {
            int wordsNeeded = (sectionCount * 4096) >>> 6;
            concealedBitsetCopy = Arrays.copyOf(ctx.concealedBitset, wordsNeeded);
            concealedPackedCopy = Arrays.copyOf(ctx.concealedPacked, hiddenCount);
        }

        return new Result(resultBytes, hiddenCount, fakeCount,
                ctx.originX, ctx.originZ, minY,
                concealedBitsetCopy, sectionCount, concealedPackedCopy);
    }

    private static boolean containsAnyTarget(PalettedContainer bs, WorldLookupTable table) {
        if (!bs.isDirect()) {
            for (int id : bs.palette()) {
                if (table.isHiddenTarget(id)) {
                    return true;
                }
            }
            return false;
        }
        int[] entries = bs.entries();
        for (int id : entries) {
            if (table.isHiddenTarget(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAnyHost(PalettedContainer bs, WorldLookupTable table) {
        if (bs.isDirect()) {
            return true;
        }
        for (int id : bs.palette()) {
            if (table.isHostRock(id)) {
                return true;
            }
        }
        return false;
    }

    private void recordChunkBorders(ChunkBorderCache cache,
                                    UUID worldId,
                                    int chunkX,
                                    int chunkZ,
                                    int minY,
                                    Scratch scratch,
                                    int sectionCount,
                                    WorldLookupTable table) {
        ChunkBorderCache.ChunkEdges edges = new ChunkBorderCache.ChunkEdges(minY, sectionCount);
        for (int s = 0; s < sectionCount; s++) {
            Section sec = scratch.sections[s];
            PalettedContainer bs = sec.blockStates;
            if (bs.bits() == 0) {
                int singleId = bs.valueAt(0);
                if (!table.isOccludingSolid(singleId)) {
                    markEntireSectionWallTransparent(edges, s);
                }
                continue;
            }
            for (int ly = 0; ly < 16; ly++) {
                int yBase = ly << 8;
                for (int c = 0; c < 16; c++) {
                    if (!table.isOccludingSolid(bs.valueAt(yBase | (c << 4)))) {
                        edges.markWestTransparent(s, ly, c);
                    }
                    if (!table.isOccludingSolid(bs.valueAt(yBase | (c << 4) | 15))) {
                        edges.markEastTransparent(s, ly, c);
                    }
                    if (!table.isOccludingSolid(bs.valueAt(yBase | c))) {
                        edges.markNorthTransparent(s, ly, c);
                    }
                    if (!table.isOccludingSolid(bs.valueAt(yBase | (15 << 4) | c))) {
                        edges.markSouthTransparent(s, ly, c);
                    }
                }
            }
        }
        cache.put(worldId, chunkX, chunkZ, edges);
    }

    private int concealOres(ConcealContext ctx) {
        WorldLookupTable table = ctx.table;
        if (!table.hasAnyTargets()) {
            return 0;
        }

        int oreCount = 0;
        boolean checkExclusions = ctx.playerPlacedExclusions != null
                && !ctx.playerPlacedExclusions.isEmpty()
                && !ctx.settings.hidePlacedBlocks();

        for (int s = 0; s < ctx.sectionCount; s++) {
            Section sec = ctx.sections[s];
            if (!sec.hasOre) {
                continue;
            }
            PalettedContainer bs = sec.blockStates;
            for (int i = 0; i < 4096; i++) {
                int y = sec.baseY + ((i >> 8) & 15);
                if (y < ctx.settings.minY() || y > ctx.settings.maxY()) {
                    continue;
                }
                int id = bs.valueAt(i);
                if (!table.isHiddenTarget(id)) {
                    continue;
                }
                if (checkExclusions) {
                    int wx = ctx.originX + (i & 15);
                    int wz = ctx.originZ + ((i >> 4) & 15);
                    if (ctx.playerPlacedExclusions.contains(new BlockPos(wx, y, wz))) {
                        continue;
                    }
                }
                int packed = (s << 12) | i;
                ctx.addOre(packed);
                ctx.markIsOre(packed);
                oreCount++;
            }
        }

        if (oreCount == 0) {
            return 0;
        }

        int hidden = 0;
        WorldSettings.HideMode hideMode = ctx.settings.hideMode();
        if (hideMode == WorldSettings.HideMode.ALL) {
            for (int k = 0; k < ctx.oreCount; k++) {
                if (concealPacked(ctx, ctx.orePositions[k])) {
                    hidden++;
                }
            }
            return hidden;
        }

        for (int k = 0; k < ctx.oreCount; k++) {
            int startPacked = ctx.orePositions[k];
            if (ctx.isVisited(startPacked)) {
                continue;
            }
            int sStart = startPacked >>> 12;
            int idxStart = startPacked & 0xFFF;
            Material targetMat = registry.materialOf(ctx.sections[sStart].blockStates.valueAt(idxStart));
            if (targetMat == null) {
                ctx.markVisited(startPacked);
                continue;
            }

            int veinLen = collectVeinPrimitive(ctx, startPacked, targetMat);

            if (hideMode == WorldSettings.HideMode.FULL_VEIN) {
                boolean veinBuried = false;
                for (int v = 0; v < veinLen; v++) {
                    if (isBuriedPrimitive(ctx, ctx.veinBuf[v], false)) {
                        veinBuried = true;
                        break;
                    }
                }
                if (!veinBuried && ctx.externalSource != null) {
                    veinBuried = hasBuriedExternalVeinMember(ctx, veinLen, targetMat);
                }
                if (veinBuried) {
                    for (int v = 0; v < veinLen; v++) {
                        if (concealPacked(ctx, ctx.veinBuf[v])) {
                            hidden++;
                        }
                    }
                }
            } else {
                for (int v = 0; v < veinLen; v++) {
                    int member = ctx.veinBuf[v];
                    if (isBuriedPrimitive(ctx, member, false)) {
                        if (concealPacked(ctx, member)) {
                            hidden++;
                        }
                    }
                }
            }
        }
        return hidden;
    }

    private int collectVeinPrimitive(ConcealContext ctx, int startPacked, Material targetMat) {
        int qHead = 0;
        int qTail = 0;
        int veinLen = 0;

        ctx.markVisited(startPacked);
        ctx.bfsQueue[qTail++] = startPacked;

        while (qHead < qTail && veinLen < VeinGrouper.DEFAULT_MAX_VEIN_SIZE) {
            int current = ctx.bfsQueue[qHead++];
            ctx.veinBuf[veinLen++] = current;
            if (veinLen >= VeinGrouper.DEFAULT_MAX_VEIN_SIZE) {
                break;
            }
            int s = current >>> 12;
            int idx = current & 0xFFF;
            int lx = idx & 15;
            int ly = (idx >> 8) & 15;
            int lz = (idx >> 4) & 15;

            for (int[] offset : OFFSETS) {
                int nlx = lx + offset[0];
                int nly = ly + offset[1];
                int nlz = lz + offset[2];
                int ns = s;
                if (nly < 0) {
                    ns--;
                    nly += 16;
                } else if (nly >= 16) {
                    ns++;
                    nly -= 16;
                }
                if (nlx < 0 || nlx > 15 || nlz < 0 || nlz > 15 || ns < 0 || ns >= ctx.sectionCount) {
                    continue;
                }
                int nPacked = (ns << 12) | (nly << 8) | (nlz << 4) | nlx;
                if (ctx.isVisited(nPacked) || !ctx.isOreBit(nPacked)) {
                    continue;
                }
                int nid = ctx.sections[ns].blockStates.valueAt(nPacked & 0xFFF);
                if (registry.materialOf(nid) != targetMat) {
                    continue;
                }
                ctx.markVisited(nPacked);
                if (qTail < ctx.bfsQueue.length) {
                    ctx.bfsQueue[qTail++] = nPacked;
                }
            }
        }
        return veinLen;
    }

    private boolean hasBuriedExternalVeinMember(ConcealContext ctx, int veinLen, Material targetMat) {
        Set<BlockPos> externalVisited = null;
        for (int v = 0; v < veinLen; v++) {
            int packed = ctx.veinBuf[v];
            int idx = packed & 0xFFF;
            int lx = idx & 15;
            int lz = (idx >> 4) & 15;
            if (lx != 0 && lx != 15 && lz != 0 && lz != 15) {
                continue;
            }
            int s = packed >>> 12;
            int y = ctx.sections[s].baseY + ((idx >> 8) & 15);
            int wx = ctx.originX + lx;
            int wz = ctx.originZ + lz;
            for (int[] offset : OFFSETS) {
                int nx = wx + offset[0];
                int ny = y + offset[1];
                int nz = wz + offset[2];
                if (nx >= ctx.originX && nx < ctx.originX + 16
                        && nz >= ctx.originZ && nz < ctx.originZ + 16) {
                    continue;
                }
                if (ny < ctx.minY || (ctx.maxY > ctx.minY && ny >= ctx.maxY)) {
                    continue;
                }
                Material ext = ctx.externalSource.materialAt(nx, ny, nz);
                if (ext != targetMat) {
                    continue;
                }
                if (externalVisited == null) {
                    externalVisited = new HashSet<>();
                }
                BlockPos extSeed = new BlockPos(nx, ny, nz);
                if (!externalVisited.add(extSeed)) {
                    continue;
                }
                boolean extBuried = true;
                for (int[] subOffset : OFFSETS) {
                    int sx = nx + subOffset[0];
                    int sy = ny + subOffset[1];
                    int sz = nz + subOffset[2];
                    if (sy < ctx.minY || (ctx.maxY > ctx.minY && sy >= ctx.maxY)) {
                        continue;
                    }
                    Material m;
                    if (sx >= ctx.originX && sx < ctx.originX + 16
                            && sz >= ctx.originZ && sz < ctx.originZ + 16) {
                        m = internalMaterialAt(ctx, sx, sy, sz);
                    } else {
                        m = ctx.externalSource.materialAt(sx, sy, sz);
                    }
                    if (BlockStateRegistry.isTransparentMaterial(m)) {
                        extBuried = false;
                        break;
                    }
                }
                if (extBuried) {
                    return true;
                }
            }
        }
        return false;
    }

    private Material internalMaterialAt(ConcealContext ctx, int wx, int wy, int wz) {
        int relY = wy - ctx.minY;
        int s = relY >> 4;
        if (s < 0 || s >= ctx.sectionCount) {
            return Material.STONE;
        }
        int idx = ((relY & 15) << 8) | ((wz - ctx.originZ) << 4) | (wx - ctx.originX);
        return registry.materialOf(ctx.sections[s].blockStates.valueAt(idx));
    }

    private boolean isBuriedPrimitive(ConcealContext ctx, int packed, boolean forFakeOre) {
        int s = packed >>> 12;
        int idx = packed & 0xFFF;
        int lx = idx & 15;
        int ly = (idx >> 8) & 15;
        int lz = (idx >> 4) & 15;
        WorldLookupTable table = ctx.table;

        for (int[] offset : OFFSETS) {
            int nlx = lx + offset[0];
            int nly = ly + offset[1];
            int nlz = lz + offset[2];
            int ns = s;
            if (nly < 0) {
                ns--;
                nly += 16;
            } else if (nly >= 16) {
                ns++;
                nly -= 16;
            }
            int wy = ctx.minY + (ns << 4) + nly;
            if (wy < ctx.minY || (ctx.maxY > ctx.minY && wy >= ctx.maxY)) {
                continue;
            }
            if (nlx >= 0 && nlx <= 15 && nlz >= 0 && nlz <= 15 && ns >= 0 && ns < ctx.sectionCount) {
                int nid = ctx.sections[ns].blockStates.valueAt((nly << 8) | (nlz << 4) | nlx);
                if (!table.isOccludingSolid(nid)) {
                    return false;
                }
                continue;
            }

            if (isExternalTransparent(ctx, nlx, wy, nlz, forFakeOre)) {
                return false;
            }
        }
        return true;
    }

    private boolean isExternalTransparent(ConcealContext ctx,
                                          int nlx,
                                          int wy,
                                          int nlz,
                                          boolean forFakeOre) {
        ChunkBorderCache.ChunkEdges edge = null;
        int edgeLx = nlx;
        int edgeLz = nlz;
        if (nlx < 0) {
            edge = ctx.westEdge;
            edgeLx = 15;
        } else if (nlx > 15) {
            edge = ctx.eastEdge;
            edgeLx = 0;
        } else if (nlz < 0) {
            edge = ctx.northEdge;
            edgeLz = 15;
        } else if (nlz > 15) {
            edge = ctx.southEdge;
            edgeLz = 0;
        }
        if (edge != null) {
            return edge.isTransparentAtLocal(edgeLx, wy, edgeLz);
        }
        if (ctx.externalSource != null) {
            Material ext = ctx.externalSource.materialAt(ctx.originX + nlx, wy, ctx.originZ + nlz);
            if (ext != null) {
                return isTransparent(ext);
            }
        }
        return forFakeOre;
    }

    private boolean concealPacked(ConcealContext ctx, int packed) {
        int s = packed >>> 12;
        int idx = packed & 0xFFF;
        Section sec = ctx.sections[s];
        PalettedContainer bs = sec.blockStates;
        int oldId = bs.valueAt(idx);
        int wx = ctx.originX + (idx & 15);
        int wy = sec.baseY + ((idx >> 8) & 15);
        int wz = ctx.originZ + ((idx >> 4) & 15);

        int camouflageId = ctx.table.replacementFor(oldId, wx, wy, wz, sessionSalt);
        if (camouflageId < 0 || oldId == camouflageId) {
            return false;
        }
        if (bs.bits() == 0) {
            bs = bs.ensureMutable();
            sec.blockStates = bs;
        }
        bs.replaceValue(idx, camouflageId);
        sec.modified = true;
        ctx.recordConcealed(packed);
        return true;
    }

    private int injectFakeOres(ConcealContext ctx) {
        WorldSettings settings = ctx.settings;
        WorldLookupTable table = ctx.table;
        int decoyMinY = settings.decoyMinY();
        int decoyMaxY = settings.decoyMaxY();
        int maxClusterSize = settings.maxDecoyClusterSize();
        double clusterScale = maxClusterSize <= 1 ? 1.0 : (maxClusterSize == 2 ? 1.6 : (maxClusterSize == 3 ? 2.1 : 2.5));
        int seedThreshold = Math.max(1, (int) Math.round((settings.fakeOreDensity() / clusterScale) * 65536.0));

        int fakeCount = 0;
        for (int s = 0; s < ctx.sectionCount; s++) {
            Section sec = ctx.sections[s];
            if (!sec.hasHost) {
                continue;
            }
            for (int i = 0; i < 4096; i++) {
                int packed = (s << 12) | i;
                if (ctx.isOreBit(packed) || ctx.isConcealedBit(packed) || ctx.isDecoyBit(packed)) {
                    continue;
                }
                int id = sec.blockStates.valueAt(i);
                if (!table.isHostRock(id)) {
                    continue;
                }
                int ly = (i >> 8) & 15;
                int y = sec.baseY + ly;
                if (y < decoyMinY || y > decoyMaxY) {
                    continue;
                }
                int lx = i & 15;
                int lz = (i >> 4) & 15;
                int wx = ctx.originX + lx;
                int wz = ctx.originZ + lz;
                long hash = Camouflage.mix64(wx, y, wz, sessionSalt ^ DECOY_SEED_SALT);
                if ((int) (hash & 0xFFFF) >= seedThreshold) {
                    continue;
                }
                int fakeId = table.decoyStateIdFor(id, y, hash >>> 16);
                if (fakeId < 0 || fakeId == id) {
                    continue;
                }
                if (!isBuriedPrimitive(ctx, packed, true)) {
                    continue;
                }

                long shapeHash = Camouflage.mix64(wx, y, wz, sessionSalt ^ DECOY_SHAPE_SALT);
                int[][] offsets = Camouflage.decoyClusterShape(shapeHash, maxClusterSize);
                for (int[] off : offsets) {
                    int tlx = lx + off[0];
                    int tly = ly + off[1];
                    int tlz = lz + off[2];
                    int ts = s;
                    if (tly < 0) {
                        ts--;
                        tly += 16;
                    } else if (tly >= 16) {
                        ts++;
                        tly -= 16;
                    }
                    if (tlx < 0 || tlx > 15 || tlz < 0 || tlz > 15 || ts < 0 || ts >= ctx.sectionCount) {
                        continue;
                    }
                    Section tSec = ctx.sections[ts];
                    int twy = tSec.baseY + tly;
                    if (twy < decoyMinY || twy > decoyMaxY) {
                        continue;
                    }
                    int tIdx = (tly << 8) | (tlz << 4) | tlx;
                    int tPacked = (ts << 12) | tIdx;
                    if (ctx.isOreBit(tPacked) || ctx.isConcealedBit(tPacked) || ctx.isDecoyBit(tPacked)) {
                        continue;
                    }
                    int curId = tSec.blockStates.valueAt(tIdx);
                    if (!table.isHostRock(curId) || curId == fakeId) {
                        continue;
                    }
                    if (!isBuriedPrimitive(ctx, tPacked, true)) {
                        continue;
                    }
                    if (tSec.blockStates.bits() == 0) {
                        tSec.blockStates = tSec.blockStates.ensureMutable();
                    }
                    tSec.blockStates.replaceValue(tIdx, fakeId);
                    tSec.modified = true;
                    ctx.markDecoy(tPacked);
                    fakeCount++;
                }
            }
        }
        return fakeCount;
    }

    public Material camouflageFor(WorldSettings settings, World.Environment environment, int y) {
        if (random != null) {
            return Camouflage.forOre(settings, environment, y, random);
        }
        return Camouflage.forOre(settings, environment, y);
    }

    public Material camouflageFor(WorldSettings settings,
                                  World.Environment environment,
                                  int x, int y, int z) {
        return Camouflage.forOre(settings, environment, x, y, z, sessionSalt);
    }

    public static boolean isTransparent(Material material) {
        return BlockStateRegistry.isTransparentMaterial(material);
    }

    // =========================================================================
    //  Thread-Local Zero-GC Scratch Buffers
    // =========================================================================

    private static final class Section {
        int rawStart;
        int rawEnd;
        int biomeStart;
        int biomeLength;
        short blockStateCount;
        short fluidCount;
        int baseY;
        PalettedContainer blockStates;
        boolean hasOre;
        boolean hasHost;
        boolean modified;
    }

    private static final class Scratch {
        Section[] sections = new Section[32];
        final ConcealContext context = new ConcealContext();
        final ByteCursor encodeCursor = new ByteCursor(new byte[65536]);

        Chunk_v1_18[] colSections = new Chunk_v1_18[32];
        DataPalette[] colPalettes = new DataPalette[32];
        boolean[] colHasOre = new boolean[32];
        boolean[] colHasStorage = new boolean[32];
        boolean[] colHasHost = new boolean[32];
        final ColumnContext colContext = new ColumnContext();

        Scratch() {
            for (int i = 0; i < sections.length; i++) {
                sections[i] = new Section();
            }
        }

        void prepareSections(int needed) {
            if (needed <= sections.length) {
                return;
            }
            int oldLen = sections.length;
            sections = Arrays.copyOf(sections, needed);
            for (int i = oldLen; i < needed; i++) {
                sections[i] = new Section();
            }
        }

        void prepareColumnSections(int needed) {
            if (needed <= colSections.length) {
                return;
            }
            colSections = new Chunk_v1_18[needed];
            colPalettes = new DataPalette[needed];
            colHasOre = new boolean[needed];
            colHasStorage = new boolean[needed];
            colHasHost = new boolean[needed];
        }

        void setSection(int index,
                        int rawStart,
                        int rawEnd,
                        int biomeStart,
                        int biomeLength,
                        short blockStateCount,
                        short fluidCount,
                        int baseY,
                        PalettedContainer blockStates,
                        boolean hasOre,
                        boolean hasHost) {
            prepareSections(index + 1);
            Section s = sections[index];
            s.rawStart = rawStart;
            s.rawEnd = rawEnd;
            s.biomeStart = biomeStart;
            s.biomeLength = biomeLength;
            s.blockStateCount = blockStateCount;
            s.fluidCount = fluidCount;
            s.baseY = baseY;
            s.blockStates = blockStates;
            s.hasOre = hasOre;
            s.hasHost = hasHost;
            s.modified = false;
        }
    }

    private static final class ColumnContext {
        Chunk_v1_18[] sections;
        DataPalette[] palettes;
        boolean[] hasOre;
        boolean[] hasStorage;
        boolean[] hasHost;
        int sectionCount;
        int originX;
        int originZ;
        int minY;
        int maxY;
        WorldLookupTable table;
        WorldSettings settings;
        ChunkBorderCache.ChunkEdges westEdge;
        ChunkBorderCache.ChunkEdges eastEdge;
        ChunkBorderCache.ChunkEdges northEdge;
        ChunkBorderCache.ChunkEdges southEdge;
        double playerX;
        double playerY;
        double playerZ;
        boolean hasPlayerPos;
        Set<BlockPos> playerPlacedExclusions;

        int[] orePositions = new int[512];
        int oreCount;
        long[] concealedStoragePacked = new long[64];
        int concealedStorageCount;

        long[] oreBitset = new long[32 * 64];
        long[] visitedBitset = new long[32 * 64];
        long[] concealedBitset = new long[32 * 64];
        long[] decoyBitset = new long[32 * 64];

        final int[] bfsQueue = new int[VeinGrouper.DEFAULT_MAX_VEIN_SIZE];
        final int[] veinBuf = new int[VeinGrouper.DEFAULT_MAX_VEIN_SIZE];

        void init(Chunk_v1_18[] sections,
                  DataPalette[] palettes,
                  boolean[] hasOre,
                  boolean[] hasStorage,
                  boolean[] hasHost,
                  int sectionCount,
                  int chunkX,
                  int chunkZ,
                  int minY,
                  int maxY,
                  WorldLookupTable table,
                  WorldSettings settings,
                  ChunkBorderCache.ChunkEdges westEdge,
                  ChunkBorderCache.ChunkEdges eastEdge,
                  ChunkBorderCache.ChunkEdges northEdge,
                  ChunkBorderCache.ChunkEdges southEdge,
                  double playerX,
                  double playerY,
                  double playerZ,
                  boolean hasPlayerPos,
                  Set<BlockPos> playerPlacedExclusions) {
            this.sections = sections;
            this.palettes = palettes;
            this.hasOre = hasOre;
            this.hasStorage = hasStorage;
            this.hasHost = hasHost;
            this.sectionCount = sectionCount;
            this.originX = chunkX << 4;
            this.originZ = chunkZ << 4;
            this.minY = minY;
            this.maxY = maxY;
            this.table = table;
            this.settings = settings;
            this.westEdge = westEdge;
            this.eastEdge = eastEdge;
            this.northEdge = northEdge;
            this.southEdge = southEdge;
            this.playerX = playerX;
            this.playerY = playerY;
            this.playerZ = playerZ;
            this.hasPlayerPos = hasPlayerPos;
            this.playerPlacedExclusions = playerPlacedExclusions;
            this.oreCount = 0;
            this.concealedStorageCount = 0;

            int wordsNeeded = sectionCount * 64;
            if (wordsNeeded > oreBitset.length) {
                oreBitset = new long[wordsNeeded];
                visitedBitset = new long[wordsNeeded];
                concealedBitset = new long[wordsNeeded];
                decoyBitset = new long[wordsNeeded];
            } else {
                Arrays.fill(oreBitset, 0, wordsNeeded, 0L);
                Arrays.fill(visitedBitset, 0, wordsNeeded, 0L);
                Arrays.fill(concealedBitset, 0, wordsNeeded, 0L);
                Arrays.fill(decoyBitset, 0, wordsNeeded, 0L);
            }
        }

        void addOre(int packed) {
            if (oreCount == orePositions.length) {
                orePositions = Arrays.copyOf(orePositions, orePositions.length * 2);
            }
            orePositions[oreCount++] = packed;
        }

        void recordConcealedStorage(int wx, int wy, int wz) {
            if (concealedStorageCount == concealedStoragePacked.length) {
                concealedStoragePacked = Arrays.copyOf(concealedStoragePacked, concealedStoragePacked.length * 2);
            }
            concealedStoragePacked[concealedStorageCount++] = HiddenStorageTracker.packPos(wx, wy, wz);
        }

        void markIsOre(int packed) {
            oreBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        boolean isOreBit(int packed) {
            return (oreBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }

        void markVisited(int packed) {
            visitedBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        boolean isVisited(int packed) {
            return (visitedBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }

        void markConcealed(int packed) {
            concealedBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        boolean isConcealedBit(int packed) {
            return (concealedBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }

        void markDecoy(int packed) {
            decoyBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        boolean isDecoyBit(int packed) {
            return (decoyBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }

        boolean isConcealedAtLocal(int lx, int wy, int lz) {
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15) {
                return false;
            }
            int relY = wy - minY;
            if (relY < 0) {
                return false;
            }
            int s = relY >> 4;
            if (s < 0 || s >= sectionCount) {
                return false;
            }
            int packed = packSectionIndex(s, lx, relY & 15, lz);
            return isConcealedBit(packed);
        }
    }

    private static final class ConcealContext {
        Section[] sections;
        int sectionCount;
        int originX;
        int originZ;
        int minY;
        int maxY;
        World.Environment environment;
        BlockSource externalSource;
        ChunkBorderCache.ChunkEdges westEdge;
        ChunkBorderCache.ChunkEdges eastEdge;
        ChunkBorderCache.ChunkEdges northEdge;
        ChunkBorderCache.ChunkEdges southEdge;
        WorldSettings settings;
        WorldLookupTable table;
        Set<BlockPos> playerPlacedExclusions;

        int[] orePositions = new int[512];
        int oreCount;
        int[] concealedPacked = new int[512];
        int hiddenCount;

        long[] oreBitset = new long[32 * 64];
        long[] visitedBitset = new long[32 * 64];
        long[] concealedBitset = new long[32 * 64];
        long[] decoyBitset = new long[32 * 64];

        final int[] bfsQueue = new int[VeinGrouper.DEFAULT_MAX_VEIN_SIZE];
        final int[] veinBuf = new int[VeinGrouper.DEFAULT_MAX_VEIN_SIZE];

        void init(Section[] sections,
                  int sectionCount,
                  int chunkX,
                  int chunkZ,
                  int minY,
                  int maxY,
                  World.Environment environment,
                  BlockSource externalSource,
                  ChunkBorderCache.ChunkEdges westEdge,
                  ChunkBorderCache.ChunkEdges eastEdge,
                  ChunkBorderCache.ChunkEdges northEdge,
                  ChunkBorderCache.ChunkEdges southEdge,
                  WorldSettings settings,
                  WorldLookupTable table,
                  Set<BlockPos> playerPlacedExclusions) {
            this.sections = sections;
            this.sectionCount = sectionCount;
            this.originX = chunkX << 4;
            this.originZ = chunkZ << 4;
            this.minY = minY;
            this.maxY = maxY;
            this.environment = environment;
            this.externalSource = externalSource;
            this.westEdge = westEdge;
            this.eastEdge = eastEdge;
            this.northEdge = northEdge;
            this.southEdge = southEdge;
            this.settings = settings;
            this.table = table;
            this.playerPlacedExclusions = playerPlacedExclusions;
            this.oreCount = 0;
            this.hiddenCount = 0;

            int wordsNeeded = sectionCount * 64;
            if (wordsNeeded > oreBitset.length) {
                oreBitset = new long[wordsNeeded];
                visitedBitset = new long[wordsNeeded];
                concealedBitset = new long[wordsNeeded];
                decoyBitset = new long[wordsNeeded];
            } else {
                Arrays.fill(oreBitset, 0, wordsNeeded, 0L);
                Arrays.fill(visitedBitset, 0, wordsNeeded, 0L);
                Arrays.fill(concealedBitset, 0, wordsNeeded, 0L);
                Arrays.fill(decoyBitset, 0, wordsNeeded, 0L);
            }
        }

        void addOre(int packed) {
            if (oreCount == orePositions.length) {
                orePositions = Arrays.copyOf(orePositions, orePositions.length * 2);
            }
            orePositions[oreCount++] = packed;
        }

        void recordConcealed(int packed) {
            if (hiddenCount == concealedPacked.length) {
                concealedPacked = Arrays.copyOf(concealedPacked, concealedPacked.length * 2);
            }
            concealedPacked[hiddenCount++] = packed;
            concealedBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        void markIsOre(int packed) {
            oreBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        boolean isOreBit(int packed) {
            return (oreBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }

        void markVisited(int packed) {
            visitedBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        boolean isVisited(int packed) {
            return (visitedBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }

        boolean isConcealedBit(int packed) {
            return (concealedBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }

        void markDecoy(int packed) {
            decoyBitset[packed >>> 6] |= (1L << (packed & 63));
        }

        boolean isDecoyBit(int packed) {
            return (decoyBitset[packed >>> 6] & (1L << (packed & 63))) != 0L;
        }
    }
}