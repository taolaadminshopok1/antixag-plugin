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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.engine.BlockSource;
import vn.madoez.antixag.util.BlockPos;

import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * End-to-end byte-level tests for {@link ChunkObfuscator}.
 */
class ChunkObfuscatorTest {

    private BlockStateRegistry registry;
    private ChunkObfuscator obfuscator;

    @BeforeEach
    void setUp() {
        Map<Material, Integer> ids = new HashMap<>();
        ids.put(Material.AIR, 0);
        ids.put(Material.STONE, 1);
        ids.put(Material.DEEPSLATE, 2);
        ids.put(Material.BEDROCK, 3);
        ids.put(Material.DIAMOND_ORE, 4);
        ids.put(Material.DEEPSLATE_DIAMOND_ORE, 5);
        ids.put(Material.IRON_ORE, 6);
        ids.put(Material.GLASS, 7);
        ids.put(Material.WATER, 8);
        ids.put(Material.GLOW_LICHEN, 9);
        ids.put(Material.NETHERRACK, 10);
        ids.put(Material.ANCIENT_DEBRIS, 11);
        ids.put(Material.CHEST, 12);
        ids.put(Material.OAK_STAIRS, 13);
        ids.put(Material.STONE_SLAB, 14);
        ids.put(Material.SCULK_VEIN, 15);
        ids.put(Material.LAVA, 16);
        ids.put(Material.SPAWNER, 17);
        ids.put(Material.MANGROVE_ROOTS, 18);
        registry = BlockStateRegistry.inMemory(ids);
        obfuscator = new ChunkObfuscator(registry, new Random(42), 123456789L,
                ServerVersion.ChunkWireFormat.V1_20_2);
    }

    private static int idx(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    private byte[] buildSingleSectionChunk(int[] sectionEntries,
                                           ServerVersion.ChunkWireFormat format,
                                           int trailingZeroBytes) {
        byte[] blockBytes = encodeSection(sectionEntries, format);
        ByteCursor packet = new ByteCursor(new byte[blockBytes.length + 64]);
        packet.writeBytes(blockBytes);
        for (int i = 0; i < trailingZeroBytes; i++) {
            packet.writeUnsignedByte(0);
        }
        return Arrays.copyOf(packet.data(), packet.position());
    }

    private byte[] encodeSection(int[] sectionEntries, ServerVersion.ChunkWireFormat format) {
        ByteCursor raw = new ByteCursor(new byte[16384]);
        raw.writeUnsignedByte(5);
        java.util.List<Integer> palette = new java.util.ArrayList<>();
        for (int val : sectionEntries) {
            if (!palette.contains(val)) {
                palette.add(val);
            }
        }
        raw.writeVarInt(palette.size());
        for (int val : palette) {
            raw.writeVarInt(val);
        }
        int valuesPerLong = 64 / 5;
        long[] storage = new long[(4096 + valuesPerLong - 1) / valuesPerLong];
        for (int i = 0; i < 4096; i++) {
            int longIndex = i / valuesPerLong;
            int bitOffset = (i - longIndex * valuesPerLong) * 5;
            storage[longIndex] |= ((long) palette.indexOf(sectionEntries[i]) & 0x1FL) << bitOffset;
        }
        if (format.hasLongArrayLengthPrefix()) {
            raw.writeVarInt(storage.length);
        }
        for (long l : storage) {
            raw.writeLong(l);
        }
        byte[] blockBytes = Arrays.copyOf(raw.data(), raw.position());

        ByteCursor packet = new ByteCursor(new byte[blockBytes.length + 64]);
        packet.writeShort(4096);
        if (format.hasFluidCount()) {
            packet.writeShort(0);
        }
        packet.writeBytes(blockBytes);
        // Single-value biome (bits=0, value=1)
        packet.writeUnsignedByte(0);
        packet.writeVarInt(1);
        if (format.hasLongArrayLengthPrefix()) {
            packet.writeVarInt(0);
        }
        return Arrays.copyOf(packet.data(), packet.position());
    }

    private PalettedContainer decodeFirstSection(byte[] buffer, ServerVersion.ChunkWireFormat format) {
        ByteCursor cursor = new ByteCursor(buffer);
        cursor.readShort();
        if (format.hasFluidCount()) {
            cursor.readShort();
        }
        return PalettedContainer.decodeBlockStates(cursor, format.hasLongArrayLengthPrefix());
    }

    @Test
    void hidesBuriedOreAtWorldBottomDespiteVoidBelow() {
        int[] blocks = new int[4096];
        Arrays.fill(blocks, registry.idOf(Material.DEEPSLATE));
        blocks[idx(5, 0, 5)] = registry.idOf(Material.DEEPSLATE_DIAMOND_ORE);

        byte[] buffer = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);
        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.DEEPSLATE_DIAMOND_ORE))
                .hideMode(WorldSettings.HideMode.GRADUALLY)
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        BlockSource ext = (x, y, z) -> y < -64 ? Material.VOID_AIR : Material.DEEPSLATE;
        ChunkObfuscator.Result result = obfuscator.obfuscate(buffer, 0, 0, -64, -48,
                World.Environment.NORMAL, ext, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        assertEquals(1, result.hiddenCount());
        PalettedContainer decoded = decodeFirstSection(result.buffer(), ServerVersion.ChunkWireFormat.V1_20_2);
        assertEquals(registry.idOf(Material.DEEPSLATE), decoded.valueAt(idx(5, 0, 5)));
    }

    @Test
    void transparentCaveBlocksExposeAdjacentOresInGraduallyMode() {
        int[] blocks = new int[4096];
        Arrays.fill(blocks, registry.idOf(Material.STONE));
        blocks[idx(2, 5, 2)] = registry.idOf(Material.DIAMOND_ORE);
        blocks[idx(2, 5, 3)] = registry.idOf(Material.GLASS);
        blocks[idx(4, 5, 4)] = registry.idOf(Material.IRON_ORE);
        blocks[idx(4, 5, 5)] = registry.idOf(Material.GLOW_LICHEN);
        blocks[idx(6, 5, 6)] = registry.idOf(Material.DIAMOND_ORE);
        blocks[idx(6, 5, 7)] = registry.idOf(Material.OAK_STAIRS);
        blocks[idx(8, 5, 8)] = registry.idOf(Material.DIAMOND_ORE);
        blocks[idx(8, 5, 9)] = registry.idOf(Material.STONE_SLAB);
        blocks[idx(10, 5, 10)] = registry.idOf(Material.IRON_ORE);
        blocks[idx(10, 5, 11)] = registry.idOf(Material.SCULK_VEIN);
        blocks[idx(12, 5, 12)] = registry.idOf(Material.DIAMOND_ORE);
        blocks[idx(12, 5, 13)] = registry.idOf(Material.WATER);
        blocks[idx(14, 5, 14)] = registry.idOf(Material.IRON_ORE);
        blocks[idx(14, 5, 15)] = registry.idOf(Material.SPAWNER);
        blocks[idx(2, 10, 2)] = registry.idOf(Material.DIAMOND_ORE);
        blocks[idx(2, 10, 3)] = registry.idOf(Material.MANGROVE_ROOTS);
        blocks[idx(12, 12, 12)] = registry.idOf(Material.DIAMOND_ORE); // fully buried

        byte[] buffer = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);
        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE, Material.IRON_ORE))
                .hideMode(WorldSettings.HideMode.GRADUALLY)
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        ChunkObfuscator.Result result = obfuscator.obfuscate(buffer, 0, 0, 0, 16,
                World.Environment.NORMAL, (x, y, z) -> Material.STONE, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        assertEquals(1, result.hiddenCount());
        PalettedContainer decoded = decodeFirstSection(result.buffer(), ServerVersion.ChunkWireFormat.V1_20_2);
        assertEquals(registry.idOf(Material.DIAMOND_ORE), decoded.valueAt(idx(2, 5, 2)));
        assertEquals(registry.idOf(Material.IRON_ORE), decoded.valueAt(idx(4, 5, 4)));
        assertEquals(registry.idOf(Material.DIAMOND_ORE), decoded.valueAt(idx(6, 5, 6)));
        assertEquals(registry.idOf(Material.DIAMOND_ORE), decoded.valueAt(idx(8, 5, 8)));
        assertEquals(registry.idOf(Material.IRON_ORE), decoded.valueAt(idx(10, 5, 10)));
        assertEquals(registry.idOf(Material.DIAMOND_ORE), decoded.valueAt(idx(12, 5, 12)));
        assertEquals(registry.idOf(Material.IRON_ORE), decoded.valueAt(idx(14, 5, 14)));
        assertEquals(registry.idOf(Material.DIAMOND_ORE), decoded.valueAt(idx(2, 10, 2)));
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(12, 12, 12)));
    }

    @Test
    void fullVeinHidesExposedOreWhenPartOfVeinIsBuriedAcrossBorder() {
        int[] blocks = new int[4096];
        Arrays.fill(blocks, registry.idOf(Material.STONE));
        blocks[idx(15, 5, 5)] = registry.idOf(Material.DIAMOND_ORE);
        blocks[idx(14, 5, 5)] = registry.idOf(Material.AIR);

        byte[] buffer = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);
        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE))
                .hideMode(WorldSettings.HideMode.FULL_VEIN)
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        BlockSource ext = (x, y, z) -> (x == 16 && y == 5 && z == 5)
                ? Material.DIAMOND_ORE
                : Material.STONE;
        ChunkObfuscator.Result result = obfuscator.obfuscate(buffer, 0, 0, 0, 16,
                World.Environment.NORMAL, ext, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        assertEquals(1, result.hiddenCount());
        PalettedContainer decoded = decodeFirstSection(result.buffer(), ServerVersion.ChunkWireFormat.V1_20_2);
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(15, 5, 5)));
    }

    @Test
    void hidesNonDefaultBlockStateVariantsLikeLitRedstoneOreAndRotatedChest() {
        Map<Integer, Material> states = new HashMap<>();
        states.put(0, Material.AIR);
        states.put(1, Material.STONE);
        states.put(10, Material.REDSTONE_ORE); // lit=false
        states.put(11, Material.REDSTONE_ORE); // lit=true (different wire ID!)
        states.put(12, Material.CHEST);        // facing=north
        states.put(13, Material.CHEST);        // facing=east (different wire ID!)
        BlockStateRegistry multiStateReg = BlockStateRegistry.inMemoryStates(states, Map.of(
                Material.AIR, 0,
                Material.STONE, 1,
                Material.REDSTONE_ORE, 10,
                Material.CHEST, 12
        ));
        ChunkObfuscator multiObfuscator = new ChunkObfuscator(multiStateReg, new Random(1), 555L,
                ServerVersion.ChunkWireFormat.V1_20_2);

        int[] blocks = new int[4096];
        Arrays.fill(blocks, 1); // STONE
        blocks[idx(4, 5, 4)] = 11; // lit=true redstone ore
        blocks[idx(8, 5, 8)] = 13; // rotated east chest

        byte[] buffer = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);
        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.REDSTONE_ORE, Material.CHEST))
                .hideMode(WorldSettings.HideMode.GRADUALLY)
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        ChunkObfuscator.Result result = multiObfuscator.obfuscate(buffer, 0, 0, 0, 16,
                World.Environment.NORMAL, (x, y, z) -> Material.STONE, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        assertEquals(2, result.hiddenCount());
        assertTrue(result.isConcealedAt(4, 5, 4));
        assertTrue(result.isConcealedAt(8, 5, 8));
        PalettedContainer decoded = decodeFirstSection(result.buffer(), ServerVersion.ChunkWireFormat.V1_20_2);
        assertEquals(1, decoded.valueAt(idx(4, 5, 4)));
        assertEquals(1, decoded.valueAt(idx(8, 5, 8)));
    }

    @Test
    void chunkBorderCachePreventsAsyncEdgeLeakAndFakeOreExposure() {
        ChunkBorderCache borderCache = new ChunkBorderCache();
        UUID worldId = UUID.randomUUID();

        // Neighbor chunk (1, 0) has a cave opening (AIR) along its west wall x=16 at y=5, z=5.
        int[] eastChunkBlocks = new int[4096];
        Arrays.fill(eastChunkBlocks, registry.idOf(Material.STONE));
        eastChunkBlocks[idx(0, 5, 5)] = registry.idOf(Material.AIR);
        byte[] eastBuffer = buildSingleSectionChunk(eastChunkBlocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);

        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE))
                .hideMode(WorldSettings.HideMode.GRADUALLY)
                .fakeOres(true, 0.50, List.of(Material.DIAMOND_ORE))
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        // Async worker processes chunk (1,0) first -> populates ChunkBorderCache.
        obfuscator.obfuscate(eastBuffer, worldId, 1, 0, 0, 16,
                World.Environment.NORMAL, null, borderCache, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        // Now chunk (0,0) has a diamond ore right at x=15, y=5, z=5 touching east cave AIR!
        int[] westChunkBlocks = new int[4096];
        Arrays.fill(westChunkBlocks, registry.idOf(Material.STONE));
        westChunkBlocks[idx(15, 5, 5)] = registry.idOf(Material.DIAMOND_ORE);
        byte[] westBuffer = buildSingleSectionChunk(westChunkBlocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);

        ChunkObfuscator.Result westResult = obfuscator.obfuscate(westBuffer, worldId, 0, 0, 0, 16,
                World.Environment.NORMAL, null, borderCache, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        // Diamond ore exposed to neighbor chunk cave stays visible, and neighbor stone border at x=15,z=6 stays stone.
        PalettedContainer decoded = decodeFirstSection(westResult.buffer(), ServerVersion.ChunkWireFormat.V1_20_2);
        assertEquals(registry.idOf(Material.DIAMOND_ORE), decoded.valueAt(idx(15, 5, 5)));
        // Unverified west/north/south chunk borders must never get fake ores!
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(0, 5, 5)));
        assertFalse(westResult.isConcealedAt(15, 5, 5));
    }

    @Test
    void supports1215WithTrailingZeroPaddingAnd261FluidCount() {
        int[] blocks = new int[4096];
        Arrays.fill(blocks, registry.idOf(Material.STONE));
        blocks[idx(3, 3, 3)] = registry.idOf(Material.CHEST);

        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.CHEST))
                .hideMode(WorldSettings.HideMode.ALL)
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        byte[] buf1215 = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V1_21_5, 4);
        ChunkObfuscator.Result res1215 = obfuscator.obfuscate(buf1215, 0, 0, 0, 16,
                World.Environment.NORMAL, (x, y, z) -> Material.STONE, settings,
                ServerVersion.ChunkWireFormat.V1_21_5, null);
        assertEquals(1, res1215.hiddenCount());
        assertTrue(res1215.hiddenPositions().contains(new BlockPos(3, 3, 3)));
        PalettedContainer d1215 = decodeFirstSection(res1215.buffer(), ServerVersion.ChunkWireFormat.V1_21_5);
        assertEquals(registry.idOf(Material.STONE), d1215.valueAt(idx(3, 3, 3)));

        byte[] buf261 = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V26_1, 0);
        ChunkObfuscator.Result res261 = obfuscator.obfuscate(buf261, 0, 0, 0, 16,
                World.Environment.NORMAL, (x, y, z) -> Material.STONE, settings,
                ServerVersion.ChunkWireFormat.V26_1, null);
        assertEquals(1, res261.hiddenCount());
        PalettedContainer d261 = decodeFirstSection(res261.buffer(), ServerVersion.ChunkWireFormat.V26_1);
        assertEquals(registry.idOf(Material.STONE), d261.valueAt(idx(3, 3, 3)));
    }

    @Test
    void fakeOresOnlyModifyBuriedHostBlocksAndNeverExposeInCaves() {
        int[] blocks = new int[4096];
        Arrays.fill(blocks, registry.idOf(Material.STONE));
        blocks[idx(8, 8, 8)] = registry.idOf(Material.AIR);

        byte[] buffer = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);
        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE, Material.IRON_ORE))
                .fakeOres(true, 0.50, List.of(Material.DIAMOND_ORE))
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        ChunkObfuscator.Result result = obfuscator.obfuscate(buffer, 0, 0, 0, 16,
                World.Environment.NORMAL, (x, y, z) -> Material.STONE, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        assertTrue(result.fakeCount() > 100);
        PalettedContainer decoded = decodeFirstSection(result.buffer(), ServerVersion.ChunkWireFormat.V1_20_2);
        assertEquals(registry.idOf(Material.AIR), decoded.valueAt(idx(8, 8, 8)));
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(9, 8, 8)));
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(7, 8, 8)));
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(8, 9, 8)));
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(8, 7, 8)));
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(8, 8, 9)));
        assertEquals(registry.idOf(Material.STONE), decoded.valueAt(idx(8, 8, 7)));
    }

    @Test
    void skipsSingleValueAirSectionsWithoutTouchingBytes() {
        ByteCursor emptyAir = new ByteCursor(new byte[32]);
        emptyAir.writeShort(0);
        emptyAir.writeUnsignedByte(0);
        emptyAir.writeVarInt(registry.idOf(Material.AIR));
        emptyAir.writeVarInt(0);
        emptyAir.writeUnsignedByte(0);
        emptyAir.writeVarInt(1);
        emptyAir.writeVarInt(0);
        byte[] section0Air = Arrays.copyOf(emptyAir.data(), emptyAir.position());

        int[] sec1Blocks = new int[4096];
        Arrays.fill(sec1Blocks, registry.idOf(Material.STONE));
        sec1Blocks[idx(5, 5, 5)] = registry.idOf(Material.DIAMOND_ORE);
        byte[] section1Stone = encodeSection(sec1Blocks, ServerVersion.ChunkWireFormat.V1_20_2);

        byte[] combined = new byte[section0Air.length + section1Stone.length];
        System.arraycopy(section0Air, 0, combined, 0, section0Air.length);
        System.arraycopy(section1Stone, 0, combined, section0Air.length, section1Stone.length);

        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE))
                .fakeOres(true, 0.10, List.of(Material.DIAMOND_ORE))
                .hideMode(WorldSettings.HideMode.GRADUALLY)
                .build();

        ChunkObfuscator.Result result = obfuscator.obfuscate(combined, 0, 0, 0, 32,
                World.Environment.NORMAL, (x, y, z) -> Material.STONE, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, null);

        assertEquals(1, result.hiddenCount());
        // Raw single-value AIR section bytes stay identical at front of buffer.
        for (int i = 0; i < section0Air.length; i++) {
            assertEquals(section0Air[i], result.buffer()[i]);
        }
    }

    @Test
    void respectsVerticalBoundsAndPlayerPlacedExclusions() {
        int[] blocks = new int[4096];
        Arrays.fill(blocks, registry.idOf(Material.STONE));
        blocks[idx(2, 2, 2)] = registry.idOf(Material.DIAMOND_ORE);
        blocks[idx(6, 12, 6)] = registry.idOf(Material.DIAMOND_ORE);

        byte[] buffer = buildSingleSectionChunk(blocks, ServerVersion.ChunkWireFormat.V1_20_2, 0);
        WorldSettings settings = WorldSettings.builder()
                .yRange(0, 10)
                .hidePlacedBlocks(false)
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE))
                .hideMode(WorldSettings.HideMode.ALL)
                .build();

        Set<BlockPos> placed = Set.of(new BlockPos(2, 2, 2));
        ChunkObfuscator.Result result = obfuscator.obfuscate(buffer, 0, 0, 0, 16,
                World.Environment.NORMAL, (x, y, z) -> Material.STONE, settings,
                ServerVersion.ChunkWireFormat.V1_20_2, placed);

        assertEquals(0, result.hiddenCount());
        assertNotEquals(0, registry.idOf(Material.DIAMOND_ORE));
    }
}
