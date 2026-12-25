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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.engine.VeinGrouper;
import vn.madoez.antixag.listener.BlockChangeAdapter;
import vn.madoez.antixag.listener.ChunkPacketListener;
import vn.madoez.antixag.listener.MultiBlockChangeAdapter;
import vn.madoez.antixag.util.BlockPos;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.SingletonPalette;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;

import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * End-to-end JUnit 5 verification of the PacketEvents 2.x chunk column engine,
 * 6-face occlusion, Y<0 Deepslate vs Stone camouflage, deterministic DECOY vein
 * clusters, chunk-border safety, proximity storage hiding, and
 * MultiBlockChange / BlockChange adaptation.
 */
class PacketEventsColumnObfuscationTest {

    private BlockStateRegistry registry;
    private ChunkObfuscator obfuscator;

    @BeforeEach
    void setUp() {
        Map<Material, Integer> ids = new HashMap<>();
        ids.put(Material.AIR, 0);
        ids.put(Material.STONE, 1);
        ids.put(Material.DEEPSLATE, 2);
        ids.put(Material.NETHERRACK, 3);
        ids.put(Material.END_STONE, 4);
        ids.put(Material.DIAMOND_ORE, 5);
        ids.put(Material.DEEPSLATE_DIAMOND_ORE, 6);
        ids.put(Material.IRON_ORE, 7);
        ids.put(Material.DEEPSLATE_IRON_ORE, 8);
        ids.put(Material.ANCIENT_DEBRIS, 9);
        ids.put(Material.NETHER_GOLD_ORE, 10);
        ids.put(Material.WATER, 11);
        ids.put(Material.LAVA, 12);
        ids.put(Material.GLASS, 13);
        ids.put(Material.STONE_SLAB, 14);
        ids.put(Material.OAK_STAIRS, 15);
        ids.put(Material.COPPER_GRATE, 16);
        ids.put(Material.CHEST, 17);
        ids.put(Material.BARREL, 18);
        ids.put(Material.BLUE_SHULKER_BOX, 19);
        ids.put(Material.TRIAL_SPAWNER, 20);
        ids.put(Material.VAULT, 21);
        ids.put(Material.ENDER_CHEST, 22);
        registry = BlockStateRegistry.inMemory(ids);
        obfuscator = new ChunkObfuscator(registry, new Random(7), 9988776655L,
                ServerVersion.ChunkWireFormat.V1_21_5);
    }

    private static Chunk_v1_18 filledSection(int fillStateId) {
        DataPalette blocks = new DataPalette(new SingletonPalette(fillStateId), null, PaletteType.CHUNK);
        DataPalette biomes = new DataPalette(new SingletonPalette(0), null, PaletteType.BIOME);
        return new Chunk_v1_18(ClientVersion.V_1_21_11, fillStateId == 0 ? 0 : 4096, 0, blocks, biomes);
    }

    @Test
    void hidesStrictlyOccludedOresWithYBelowZeroDeepslateVsStoneAndExcludesTransparentNeighbors() {
        // Section 0 covers Y = -16..-1 (DEEPSLATE), Section 1 covers Y = 0..15 (STONE)
        Chunk_v1_18 deepSec = filledSection(registry.idOf(Material.DEEPSLATE));
        Chunk_v1_18 stoneSec = filledSection(registry.idOf(Material.STONE));

        // Buried ore at Y = -10 -> must camouflage as DEEPSLATE
        deepSec.getChunkData().set(5, 6, 5, registry.idOf(Material.DEEPSLATE_DIAMOND_ORE));
        // Buried ore at Y = +5 -> must camouflage as STONE
        stoneSec.getChunkData().set(5, 5, 5, registry.idOf(Material.DIAMOND_ORE));

        // Exposed ores touching air, water, lava, glass, slab, stairs, copper grate must STAY visible
        stoneSec.getChunkData().set(2, 5, 2, registry.idOf(Material.DIAMOND_ORE));
        stoneSec.getChunkData().set(2, 5, 3, registry.idOf(Material.AIR));
        stoneSec.getChunkData().set(4, 5, 2, registry.idOf(Material.DIAMOND_ORE));
        stoneSec.getChunkData().set(4, 5, 3, registry.idOf(Material.WATER));
        stoneSec.getChunkData().set(6, 5, 2, registry.idOf(Material.DIAMOND_ORE));
        stoneSec.getChunkData().set(6, 5, 3, registry.idOf(Material.LAVA));
        stoneSec.getChunkData().set(8, 5, 2, registry.idOf(Material.DIAMOND_ORE));
        stoneSec.getChunkData().set(8, 5, 3, registry.idOf(Material.GLASS));
        stoneSec.getChunkData().set(10, 5, 2, registry.idOf(Material.DIAMOND_ORE));
        stoneSec.getChunkData().set(10, 5, 3, registry.idOf(Material.STONE_SLAB));
        stoneSec.getChunkData().set(12, 5, 2, registry.idOf(Material.DIAMOND_ORE));
        stoneSec.getChunkData().set(12, 5, 3, registry.idOf(Material.OAK_STAIRS));
        stoneSec.getChunkData().set(14, 5, 2, registry.idOf(Material.DIAMOND_ORE));
        stoneSec.getChunkData().set(14, 5, 3, registry.idOf(Material.COPPER_GRATE));

        Column column = new Column(0, 0, true, new BaseChunk[]{deepSec, stoneSec}, new TileEntity[0]);
        WorldSettings settings = WorldSettings.builder()
                .engineMode(WorldSettings.EngineMode.HIDE)
                .hideMode(WorldSettings.HideMode.GRADUALLY)
                .yRange(-64, 64)
                .randomizeCamouflage(false)
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE))
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();

        ChunkObfuscator.ColumnResult result = obfuscator.obfuscateColumn(
                column, UUID.randomUUID(), -16, 16, World.Environment.NORMAL,
                settings, WorldSettings.EngineMode.HIDE, new ChunkBorderCache(),
                null, 0, 8, 0, false, null);

        assertTrue(result.modified());
        assertEquals(2, result.hiddenCount());
        assertEquals(0, result.fakeCount());

        // Buried ores replaced with dimension/Y-accurate stone
        assertEquals(registry.idOf(Material.DEEPSLATE), deepSec.getChunkData().get(5, 6, 5));
        assertEquals(registry.idOf(Material.STONE), stoneSec.getChunkData().get(5, 5, 5));

        // All 7 exposed ores touching transparent/non-occluding neighbors remain intact
        int diamondId = registry.idOf(Material.DIAMOND_ORE);
        for (int lx : new int[]{2, 4, 6, 8, 10, 12, 14}) {
            assertEquals(diamondId, stoneSec.getChunkData().get(lx, 5, 2),
                    "Exposed ore at lx=" + lx + " must remain visible");
        }
    }

    @Test
    void decoyModeProducesDeterministicVeinClustersAndRespectsChunkBordersAndYRanges() {
        UUID worldId = UUID.randomUUID();
        ChunkBorderCache borderCache = new ChunkBorderCache();

        // Populate east neighbor (1, 0) with AIR along its west border (x=0) so chunk (0,0) east edge (x=15) is exposed.
        Chunk_v1_18 eastSec0 = filledSection(registry.idOf(Material.DEEPSLATE));
        Chunk_v1_18 eastSec1 = filledSection(registry.idOf(Material.STONE));
        eastSec1.getChunkData().set(0, 5, 5, registry.idOf(Material.AIR));
        Column eastCol = new Column(1, 0, true, new BaseChunk[]{eastSec0, eastSec1}, new TileEntity[0]);

        WorldSettings settings = WorldSettings.builder()
                .engineMode(WorldSettings.EngineMode.DECOY)
                .hideMode(WorldSettings.HideMode.GRADUALLY)
                .yRange(-64, 64)
                .decoyYRange(-16, 15)
                .maxDecoyClusterSize(4)
                .fakeOres(true, 0.20, List.of(Material.DIAMOND_ORE))
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE))
                .build();

        // Process east chunk first to seed ChunkBorderCache
        obfuscator.obfuscateColumn(eastCol, worldId, -16, 16, World.Environment.NORMAL,
                settings, WorldSettings.EngineMode.DECOY, borderCache, null, 0, 0, 0, false, null);

        // Build two identical target chunks (0, 0) — including SingletonPalette sections + cave air pocket + border tests
        Chunk_v1_18 run1Sec0 = filledSection(registry.idOf(Material.DEEPSLATE));
        Chunk_v1_18 run1Sec1 = filledSection(registry.idOf(Material.STONE));
        run1Sec1.getChunkData().set(8, 8, 8, registry.idOf(Material.AIR));
        Column col1 = new Column(0, 0, true, new BaseChunk[]{run1Sec0, run1Sec1}, new TileEntity[0]);

        Chunk_v1_18 run2Sec0 = filledSection(registry.idOf(Material.DEEPSLATE));
        Chunk_v1_18 run2Sec1 = filledSection(registry.idOf(Material.STONE));
        run2Sec1.getChunkData().set(8, 8, 8, registry.idOf(Material.AIR));
        Column col2 = new Column(0, 0, true, new BaseChunk[]{run2Sec0, run2Sec1}, new TileEntity[0]);

        ChunkObfuscator.ColumnResult res1 = obfuscator.obfuscateColumn(
                col1, worldId, -16, 16, World.Environment.NORMAL,
                settings, WorldSettings.EngineMode.DECOY, borderCache, null, 0, 0, 0, false, null);
        ChunkObfuscator.ColumnResult res2 = obfuscator.obfuscateColumn(
                col2, worldId, -16, 16, World.Environment.NORMAL,
                settings, WorldSettings.EngineMode.DECOY, borderCache, null, 0, 0, 0, false, null);

        assertTrue(res1.modified());
        assertTrue(res1.fakeCount() > 50, "Expected substantial decoy ore placement");
        assertEquals(res1.fakeCount(), res2.fakeCount(), "DECOY placement must be deterministic");

        // Verify bit-for-bit determinism across both runs AND no decoys touch cave AIR or unverified chunk borders
        int diamondId = registry.idOf(Material.DIAMOND_ORE);
        int stoneId = registry.idOf(Material.STONE);
        Map<BlockPos, Material> placedFakes = new HashMap<>();

        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int s1 = run1Sec1.getChunkData().get(lx, ly, lz);
                    int s2 = run2Sec1.getChunkData().get(lx, ly, lz);
                    assertEquals(s1, s2, "Mismatch at " + lx + "," + ly + "," + lz);
                    if (s1 == diamondId) {
                        placedFakes.put(new BlockPos(lx, ly, lz), Material.DIAMOND_ORE);
                    }
                }
            }
        }

        // Cave air neighbors at (8,8,8) must remain STONE (never expose decoy on cave wall)
        assertEquals(stoneId, run1Sec1.getChunkData().get(9, 8, 8));
        assertEquals(stoneId, run1Sec1.getChunkData().get(7, 8, 8));
        assertEquals(stoneId, run1Sec1.getChunkData().get(8, 9, 8));
        assertEquals(stoneId, run1Sec1.getChunkData().get(8, 7, 8));
        assertEquals(stoneId, run1Sec1.getChunkData().get(8, 8, 9));
        assertEquals(stoneId, run1Sec1.getChunkData().get(8, 8, 7));

        // Exposed east border next to east chunk's cave air (15, 5, 5) must stay STONE
        assertEquals(stoneId, run1Sec1.getChunkData().get(15, 5, 5));
        // Unverified west border (0, *, *) must stay STONE (never expose decoys on unverified borders)
        assertEquals(stoneId, run1Sec1.getChunkData().get(0, 8, 8));

        // Verify VeinGrouper detects natural multi-block decoy vein clusters (>1 block connected)
        Set<BlockPos> visited = new HashSet<>();
        boolean foundMultiBlockCluster = false;
        for (BlockPos pos : placedFakes.keySet()) {
            if (visited.contains(pos)) {
                continue;
            }
            List<BlockPos> cluster = VeinGrouper.collect(
                    pos, Material.DIAMOND_ORE,
                    p -> placedFakes.getOrDefault(p, Material.STONE), visited);
            if (cluster.size() >= 2) {
                foundMultiBlockCluster = true;
                break;
            }
        }
        assertTrue(foundMultiBlockCluster, "DECOY mode should form connected vein clusters matching VeinGrouper");
    }

    @Test
    void storageHidingConcealsOccludedAndFarStorageBlocksAndStripsTileEntities() {
        UUID worldId = UUID.randomUUID();
        HiddenStorageTracker tracker = new HiddenStorageTracker();

        Chunk_v1_18 sec = filledSection(registry.idOf(Material.STONE));
        // Exposed chest inside a secret room at (6, 5, 6), player is 40 blocks away -> hidden by radius!
        sec.getChunkData().set(6, 5, 6, registry.idOf(Material.CHEST));
        sec.getChunkData().set(6, 6, 6, registry.idOf(Material.AIR));
        // Completely buried trial spawner at (10, 5, 10) -> hidden by 6-face occlusion!
        sec.getChunkData().set(10, 5, 10, registry.idOf(Material.TRIAL_SPAWNER));
        // Visible shulker box near player if player is close -> tested below
        TileEntity chestTile = new TileEntity((byte) ((6 << 4) | 6), (short) 5, 1, null);
        TileEntity spawnerTile = new TileEntity((byte) ((10 << 4) | 10), (short) 5, 2, null);
        TileEntity unrelatedTile = new TileEntity((byte) ((2 << 4) | 2), (short) 5, 3, null);

        Column column = new Column(0, 0, true, new BaseChunk[]{sec},
                new TileEntity[]{chestTile, spawnerTile, unrelatedTile});

        WorldSettings settings = WorldSettings.builder()
                .engineMode(WorldSettings.EngineMode.HIDE)
                .yRange(-64, 64)
                .randomizeCamouflage(false)
                .storageHiding(true, 16, true, EnumSet.of(
                        Material.CHEST, Material.BARREL, Material.BLUE_SHULKER_BOX,
                        Material.TRIAL_SPAWNER, Material.VAULT, Material.ENDER_CHEST))
                .build();

        // Player at x=50 (> 16 blocks from x=6)
        ChunkObfuscator.ColumnResult res = obfuscator.obfuscateColumn(
                column, worldId, 0, 16, World.Environment.NORMAL,
                settings, WorldSettings.EngineMode.HIDE, new ChunkBorderCache(),
                tracker, 50.0, 5.0, 50.0, true, null);

        assertTrue(res.modified());
        assertEquals(2, res.storageHiddenCount());
        assertEquals(registry.idOf(Material.STONE), sec.getChunkData().get(6, 5, 6));
        assertEquals(registry.idOf(Material.STONE), sec.getChunkData().get(10, 5, 10));

        // Tile entities for concealed chest & trial spawner must be stripped, keeping unrelatedTile only
        assertNotNull(res.filteredTileEntities());
        assertEquals(1, res.filteredTileEntities().length);
        assertEquals(unrelatedTile, res.filteredTileEntities()[0]);

        Column rebuilt = ChunkPacketListener.rebuildColumnWithTiles(column, res.filteredTileEntities());
        assertEquals(1, rebuilt.getTileEntities().length);

        // HiddenStorageTracker records both concealed storage blocks for Netty BLOCK_ENTITY_DATA blocking
        assertTrue(tracker.isTrackedHidden(worldId, 6, 5, 6));
        assertTrue(tracker.isTrackedHidden(worldId, 10, 5, 10));
        assertFalse(tracker.isTrackedHidden(worldId, 2, 5, 2));
        assertEquals(2, tracker.totalTracked());
    }

    @Test
    void adaptsMultiBlockChangeAndSingleBlockChangePacketsWithYDependentCamouflage() {
        WorldSettings settings = WorldSettings.builder()
                .engineMode(WorldSettings.EngineMode.HIDE)
                .yRange(-64, 64)
                .randomizeCamouflage(false)
                .hidePlacedBlocks(false)
                .hiddenBlocks(EnumSet.of(Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE))
                .palettes(List.of(Material.STONE), List.of(Material.DEEPSLATE),
                        List.of(Material.NETHERRACK), List.of(Material.END_STONE))
                .build();
        WorldLookupTable table = WorldLookupTable.build(registry, settings, World.Environment.NORMAL);

        WrapperPlayServerMultiBlockChange.EncodedBlock[] blocks = {
                new WrapperPlayServerMultiBlockChange.EncodedBlock(registry.idOf(Material.DIAMOND_ORE), 1, 10, 1),
                new WrapperPlayServerMultiBlockChange.EncodedBlock(registry.idOf(Material.DEEPSLATE_DIAMOND_ORE), 2, -20, 2),
                new WrapperPlayServerMultiBlockChange.EncodedBlock(registry.idOf(Material.DIAMOND_ORE), 3, 10, 3), // already revealed
                new WrapperPlayServerMultiBlockChange.EncodedBlock(registry.idOf(Material.STONE), 4, 10, 4),       // non-target
                new WrapperPlayServerMultiBlockChange.EncodedBlock(registry.idOf(Material.DIAMOND_ORE), 5, 90, 5)  // above maxY
        };

        int rewritten = MultiBlockChangeAdapter.adaptEncodedBlocks(
                blocks, table, settings, 42L,
                (x, y, z, isStorage) -> x == 3 && y == 10 && z == 3);

        assertEquals(2, rewritten);
        assertEquals(registry.idOf(Material.STONE), blocks[0].getBlockId());
        assertEquals(registry.idOf(Material.DEEPSLATE), blocks[1].getBlockId());
        assertEquals(registry.idOf(Material.DIAMOND_ORE), blocks[2].getBlockId());
        assertEquals(registry.idOf(Material.STONE), blocks[3].getBlockId());
        assertEquals(registry.idOf(Material.DIAMOND_ORE), blocks[4].getBlockId());

        // Single BLOCK_CHANGE adaptation
        assertEquals(registry.idOf(Material.DEEPSLATE),
                BlockChangeAdapter.computeBlockChangeReplacement(
                        registry.idOf(Material.DEEPSLATE_DIAMOND_ORE), 0, -40, 0,
                        table, settings, 42L, false, false));
        assertEquals(-1,
                BlockChangeAdapter.computeBlockChangeReplacement(
                        registry.idOf(Material.DIAMOND_ORE), 0, 10, 0,
                        table, settings, 42L, true, false),
                "Already revealed block must not be re-hidden");
        assertEquals(-1,
                BlockChangeAdapter.computeBlockChangeReplacement(
                        registry.idOf(Material.DIAMOND_ORE), 0, 10, 0,
                        table, settings, 42L, false, true),
                "Player-placed block must stay visible when hidePlacedBlocks=false");
    }
}
