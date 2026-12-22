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

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rewrites outgoing chunk section buffers with Zero-GC hot-path loops so
 * hidden ores (across all block state variants) are replaced by deterministic
 * camouflage rocks and buried host rocks optionally receive depth-matched
 * decoy ores (Engine Mode 2).
 */
public final class ChunkObfuscator {

    /** The six face neighbours of a block. */
    private static final int[][] OFFSETS = {
            {1, 0, 0}, {-1, 0, 0},
            {0, 1, 0}, {0, -1, 0},
            {0, 0, 1}, {0, 0, -1}
    };

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private final BlockStateRegistry registry;
    private final Random random;
    private final long sessionSalt;
    private final ServerVersion.ChunkWireFormat defaultWireFormat;
    private final Map<WorldSettings, long[]> hiddenMaskCache = new ConcurrentHashMap<>();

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
                ? ServerVersion.ChunkWireFormat.V1_20_2
                : defaultWireFormat;
    }

    /** Clears internal state-mask caches cleanly on plugin reload. */
    public void clearCaches() {
        hiddenMaskCache.clear();
    }

    /**
     * The result of a chunk rewrite.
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

        /**
         * O(1) Zero-GC check used by block-entity filtering to determine whether
         * the given world coordinate was concealed in this chunk.
         */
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

        /**
         * Returns a read-only view of all concealed positions (allocates only
         * when iterated or queried directly).
         */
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

    /**
     * Rewrites the given chunk section buffer for a Bukkit world.
     */
    public Result obfuscate(byte[] buffer,
                            int chunkX,
                            int chunkZ,
                            int minY,
                            World world,
                            WorldSettings settings) {
        return obfuscate(buffer, chunkX, chunkZ, minY, world, settings, null);
    }

    /**
     * Rewrites the given chunk section buffer for a Bukkit world, honoring
     * optional player-placed exclusions.
     */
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

    /**
     * Testable core entry point operating on abstract {@link BlockSource} and
     * {@link ServerVersion.ChunkWireFormat}.
     */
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
     * Full Zero-GC chunk obfuscation entry point supporting async worker
     * boundary lookups via {@link ChunkBorderCache}.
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
        if (buffer == null || buffer.length == 0 || settings == null || !settings.enabled()
                || (settings.hiddenBlocks().isEmpty() && !settings.fakeOresEnabled())) {
            return Result.untouched(buffer);
        }

        long[] hiddenMask = hiddenMaskCache.computeIfAbsent(
                settings, s -> registry.buildHiddenStateMask(s.hiddenBlocks()));
        boolean checkOres = hiddenMask.length > 0;
        boolean checkFakes = settings.fakeOresEnabled();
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

            int bits = reader.data()[reader.position()] & 0xFF;
            PalettedContainer blockStates = PalettedContainer.decodeBlockStates(reader, prefix);
            int biomeStart = reader.position();
            PalettedContainer.skipRawBiomes(reader, prefix);
            int end = reader.position();

            int baseY = minY + (sectionCount << 4);
            boolean inVerticalBounds = baseY + 15 >= settings.minY() && baseY <= settings.maxY();
            boolean hasOre = inVerticalBounds && checkOres && blockStates.containsAny(hiddenMask);
            boolean hasHost = inVerticalBounds && checkFakes && blockStates.containsAnyHost(registry);
            if (hasOre || hasHost) {
                anyPotentialWork = true;
            }
            if (bits == 0 && !hasOre && !hasHost) {
                // Keep raw section untouched; no entries array allocated.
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

        World.Environment env = environment == null ? World.Environment.NORMAL : environment;

        // Always update border transparency snapshot cleanly on first read (even before mutation).
        if (borderCache != null && worldId != null) {
            recordChunkBorders(borderCache, worldId, chunkX, chunkZ, minY, scratch, sectionCount);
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
                settings, hiddenMask, playerPlacedExclusions);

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

    private void recordChunkBorders(ChunkBorderCache cache,
                                    UUID worldId,
                                    int chunkX,
                                    int chunkZ,
                                    int minY,
                                    Scratch scratch,
                                    int sectionCount) {
        ChunkBorderCache.ChunkEdges edges = new ChunkBorderCache.ChunkEdges(minY, sectionCount);
        for (int s = 0; s < sectionCount; s++) {
            Section sec = scratch.sections[s];
            PalettedContainer bs = sec.blockStates;
            if (bs.bits() == 0) {
                int singleId = bs.valueAt(0);
                if (registry.isTransparentId(singleId)) {
                    for (int ly = 0; ly < 16; ly++) {
                        for (int c = 0; c < 16; c++) {
                            edges.markWestTransparent(s, ly, c);
                            edges.markEastTransparent(s, ly, c);
                            edges.markNorthTransparent(s, ly, c);
                            edges.markSouthTransparent(s, ly, c);
                        }
                    }
                }
                continue;
            }
            for (int ly = 0; ly < 16; ly++) {
                int yBase = ly << 8;
                for (int c = 0; c < 16; c++) {
                    // West: x=0, z=c
                    if (registry.isTransparentId(bs.valueAt(yBase | (c << 4)))) {
                        edges.markWestTransparent(s, ly, c);
                    }
                    // East: x=15, z=c
                    if (registry.isTransparentId(bs.valueAt(yBase | (c << 4) | 15))) {
                        edges.markEastTransparent(s, ly, c);
                    }
                    // North: z=0, x=c
                    if (registry.isTransparentId(bs.valueAt(yBase | c))) {
                        edges.markNorthTransparent(s, ly, c);
                    }
                    // South: z=15, x=c
                    if (registry.isTransparentId(bs.valueAt(yBase | (15 << 4) | c))) {
                        edges.markSouthTransparent(s, ly, c);
                    }
                }
            }
        }
        cache.put(worldId, chunkX, chunkZ, edges);
    }

    private int concealOres(ConcealContext ctx) {
        if (ctx.hiddenMask.length == 0) {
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
                if (!BlockStateRegistry.matchesMask(ctx.hiddenMask, id)) {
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
                    // Check across chunk borders when vein touches a chunk wall.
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
                // Check if this external ore member is buried.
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
                // World floor (bedrock/void) or sky limit never exposes ores downward.
                continue;
            }
            if (nlx >= 0 && nlx <= 15 && nlz >= 0 && nlz <= 15 && ns >= 0 && ns < ctx.sectionCount) {
                int nid = ctx.sections[ns].blockStates.valueAt((nly << 8) | (nlz << 4) | nlx);
                if (registry.isTransparentId(nid)) {
                    return false;
                }
                continue;
            }

            // Boundary check: first try lock-free ChunkBorderCache, then externalSource.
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
        // Unverified neighbor off-main-thread: protect real ores conservatively,
        // never expose fake decoys on unverified borders.
        return forFakeOre;
    }

    private boolean concealPacked(ConcealContext ctx, int packed) {
        int s = packed >>> 12;
        int idx = packed & 0xFFF;
        Section sec = ctx.sections[s];
        PalettedContainer bs = sec.blockStates;
        int oldId = bs.valueAt(idx);
        Material original = registry.materialOf(oldId);
        int wx = ctx.originX + (idx & 15);
        int wy = sec.baseY + ((idx >> 8) & 15);
        int wz = ctx.originZ + ((idx >> 4) & 15);

        Material camouflage = Camouflage.forOre(ctx.settings, ctx.environment, original,
                wx, wy, wz, sessionSalt);
        if (camouflage == null) {
            return false;
        }
        int camouflageId = registry.idOf(camouflage);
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
        int fakeCount = 0;
        for (int s = 0; s < ctx.sectionCount; s++) {
            Section sec = ctx.sections[s];
            if (!sec.hasHost) {
                continue;
            }
            for (int i = 0; i < 4096; i++) {
                int packed = (s << 12) | i;
                if (ctx.isOreBit(packed) || ctx.isConcealedBit(packed)) {
                    continue;
                }
                int id = sec.blockStates.valueAt(i);
                if (!registry.isHostId(id)) {
                    continue;
                }
                int y = sec.baseY + ((i >> 8) & 15);
                if (y < ctx.settings.minY() || y > ctx.settings.maxY()) {
                    continue;
                }
                Material hostMat = registry.materialOf(id);
                if (!Camouflage.isHostBlock(hostMat, ctx.environment)) {
                    continue;
                }
                int wx = ctx.originX + (i & 15);
                int wz = ctx.originZ + ((i >> 4) & 15);
                Material fakeOre = Camouflage.fakeOreFor(
                        ctx.settings, ctx.environment, hostMat, wx, y, wz, sessionSalt);
                if (fakeOre == null) {
                    continue;
                }
                int fakeId = registry.idOf(fakeOre);
                if (fakeId < 0 || fakeId == id) {
                    continue;
                }
                if (!isBuriedPrimitive(ctx, packed, true)) {
                    continue;
                }
                if (sec.blockStates.bits() == 0) {
                    sec.blockStates = sec.blockStates.ensureMutable();
                }
                sec.blockStates.replaceValue(i, fakeId);
                sec.modified = true;
                fakeCount++;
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

    /**
     * Checks whether the given material lets light and sight through or does
     * not form a full opaque cube.
     */
    public static boolean isTransparent(Material material) {
        return BlockStateRegistry.isTransparentMaterial(material);
    }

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
        long[] hiddenMask;
        Set<BlockPos> playerPlacedExclusions;

        int[] orePositions = new int[512];
        int oreCount;
        int[] concealedPacked = new int[512];
        int hiddenCount;

        long[] oreBitset = new long[32 * 64];
        long[] visitedBitset = new long[32 * 64];
        long[] concealedBitset = new long[32 * 64];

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
                  long[] hiddenMask,
                  Set<BlockPos> playerPlacedExclusions) {
            this.sections = sections;
            this.sectionCount = sectionCount;
            this.originX = chunkX * 16;
            this.originZ = chunkZ * 16;
            this.minY = minY;
            this.maxY = maxY;
            this.environment = environment;
            this.externalSource = externalSource;
            this.westEdge = westEdge;
            this.eastEdge = eastEdge;
            this.northEdge = northEdge;
            this.southEdge = southEdge;
            this.settings = settings;
            this.hiddenMask = hiddenMask;
            this.playerPlacedExclusions = playerPlacedExclusions;
            this.oreCount = 0;
            this.hiddenCount = 0;

            int wordsNeeded = sectionCount * 64;
            if (wordsNeeded > oreBitset.length) {
                oreBitset = new long[wordsNeeded];
                visitedBitset = new long[wordsNeeded];
                concealedBitset = new long[wordsNeeded];
            } else {
                Arrays.fill(oreBitset, 0, wordsNeeded, 0L);
                Arrays.fill(visitedBitset, 0, wordsNeeded, 0L);
                Arrays.fill(concealedBitset, 0, wordsNeeded, 0L);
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
    }
}