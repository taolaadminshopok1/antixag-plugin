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
package vn.madoez.antixag.engine;

import vn.madoez.antixag.config.WorldSettings;

import org.bukkit.Material;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Decides camouflage rock states for real concealed ores and depth/host-matched
 * decoy ores for Engine Mode 2 without heap churn in chunk hot paths.
 *
 * <p>Fake ores are strictly paired with natural host rock (never placing stone
 * ore inside deepslate, never placing deepslate ore high inside regular stone,
 * and never placing bedrock-depth diamonds near the surface) to foil smart X-Ray
 * and Baritone heuristic reverse filters.</p>
 */
public final class Camouflage {

    private static final Set<Material> OVERWORLD_HOSTS = EnumSet.of(
            Material.STONE, Material.DEEPSLATE, Material.ANDESITE,
            Material.DIORITE, Material.GRANITE, Material.TUFF
    );

    private static final Set<Material> NETHER_HOSTS = EnumSet.of(
            Material.NETHERRACK, Material.BASALT, Material.BLACKSTONE
    );

    private static final Set<Material> END_HOSTS = EnumSet.of(
            Material.END_STONE
    );

    /**
     * Natural 6-face-connected ore cluster shapes (1..4 blocks) matching
     * {@link VeinGrouper} adjacency so DECOY fake ores mimic authentic vanilla
     * ore veins rather than uniform noise.
     */
    public static final int[][][] VEIN_CLUSTER_SHAPES = {
            // 1-block pocket
            {{0, 0, 0}},
            // 2-block horizontal / vertical pairs
            {{0, 0, 0}, {1, 0, 0}},
            {{0, 0, 0}, {0, 0, 1}},
            {{0, 0, 0}, {0, 1, 0}},
            // 3-block L-bends (connected on 6 faces)
            {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}},
            {{0, 0, 0}, {0, 1, 0}, {1, 1, 0}},
            {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}},
            // 4-block compact natural pockets
            {{0, 0, 0}, {1, 0, 0}, {0, 0, 1}, {1, 0, 1}},
            {{0, 0, 0}, {1, 0, 0}, {0, 1, 0}, {1, 1, 0}},
            {{0, 0, 0}, {0, 0, 1}, {0, 1, 0}, {0, 1, 1}}
    };

    private static final Map<Material, int[]> ORE_Y_RANGE = buildOreYRanges();
    private static final Map<WorldSettings, FakeOreLookup> FAKE_CACHE = new ConcurrentHashMap<>();

    private Camouflage() {
    }

    /**
     * Deterministically picks a natural 6-face-connected vein cluster shape
     * bounded by {@code maxClusterSize}.
     */
    public static int[][] decoyClusterShape(long hash, int maxClusterSize) {
        int maxIdx;
        if (maxClusterSize <= 1) {
            maxIdx = 1;
        } else if (maxClusterSize == 2) {
            maxIdx = 4;
        } else if (maxClusterSize == 3) {
            maxIdx = 7;
        } else {
            maxIdx = VEIN_CLUSTER_SHAPES.length;
        }
        int idx = (int) Long.remainderUnsigned(hash, maxIdx);
        return VEIN_CLUSTER_SHAPES[idx];
    }

    private static Map<Material, int[]> buildOreYRanges() {
        Map<Material, int[]> map = new EnumMap<>(Material.class);
        map.put(Material.COAL_ORE, new int[]{0, 256});
        map.put(Material.DEEPSLATE_COAL_ORE, new int[]{-8, 8});
        map.put(Material.COPPER_ORE, new int[]{-8, 112});
        map.put(Material.DEEPSLATE_COPPER_ORE, new int[]{-16, 4});
        map.put(Material.IRON_ORE, new int[]{-8, 256});
        map.put(Material.DEEPSLATE_IRON_ORE, new int[]{-64, 8});
        map.put(Material.GOLD_ORE, new int[]{-16, 32});
        map.put(Material.DEEPSLATE_GOLD_ORE, new int[]{-64, 8});
        map.put(Material.LAPIS_ORE, new int[]{-16, 64});
        map.put(Material.DEEPSLATE_LAPIS_ORE, new int[]{-64, 8});
        map.put(Material.REDSTONE_ORE, new int[]{-16, 16});
        map.put(Material.DEEPSLATE_REDSTONE_ORE, new int[]{-64, 8});
        map.put(Material.DIAMOND_ORE, new int[]{-16, 16});
        map.put(Material.DEEPSLATE_DIAMOND_ORE, new int[]{-64, 8});
        map.put(Material.EMERALD_ORE, new int[]{0, 256});
        map.put(Material.DEEPSLATE_EMERALD_ORE, new int[]{-16, 4});
        map.put(Material.NETHER_GOLD_ORE, new int[]{10, 117});
        map.put(Material.NETHER_QUARTZ_ORE, new int[]{10, 117});
        map.put(Material.ANCIENT_DEBRIS, new int[]{8, 24});
        return map;
    }

    /** Clears precomputed decoy lookup caches (called cleanly on config reload). */
    public static void clearCaches() {
        FAKE_CACHE.clear();
    }

    /**
     * Returns the camouflage material for an ore.
     */
    public static Material forOre(WorldSettings settings, World.Environment environment, int y) {
        return forOre(settings, environment, y, ThreadLocalRandom.current());
    }

    /**
     * Returns the camouflage material for an ore using an explicit RNG.
     */
    public static Material forOre(WorldSettings settings,
                                  World.Environment environment,
                                  int y,
                                  Random random) {
        List<Material> palette = paletteFor(settings, environment, null, y);
        if (palette.isEmpty()) {
            return fallbackStone(environment, y);
        }
        if (!settings.randomizeCamouflage() || palette.size() == 1) {
            return palette.get(0);
        }
        return palette.get(random.nextInt(palette.size()));
    }

    /**
     * Returns a deterministic position-hashed camouflage material for an ore.
     */
    public static Material forOre(WorldSettings settings,
                                  World.Environment environment,
                                  int x,
                                  int y,
                                  int z,
                                  long salt) {
        return forOre(settings, environment, null, x, y, z, salt);
    }

    /**
     * Returns a deterministic position-hashed camouflage material that honors both
     * depth {@code y} and natural ore rock variant (so {@code DEEPSLATE_DIAMOND_ORE}
     * at {@code y = 2} camouflages as deepslate instead of stone).
     */
    public static Material forOre(WorldSettings settings,
                                  World.Environment environment,
                                  Material originalHidden,
                                  int x,
                                  int y,
                                  int z,
                                  long salt) {
        List<Material> palette = paletteFor(settings, environment, originalHidden, y);
        if (palette.isEmpty()) {
            return fallbackStone(environment, y);
        }
        if (!settings.randomizeCamouflage() || palette.size() == 1) {
            return palette.get(0);
        }
        long hash = mix64(x, y, z, salt);
        int index = (int) Long.remainderUnsigned(hash, palette.size());
        return palette.get(index);
    }

    /**
     * Checks whether a block is a natural terrain host eligible for fake decoy
     * ore injection. Excludes non-ore-bearing blocks such as Soul Sand / Soil.
     */
    public static boolean isHostBlock(Material material, World.Environment environment) {
        if (material == null) {
            return false;
        }
        if (environment == World.Environment.NETHER) {
            return NETHER_HOSTS.contains(material);
        }
        if (environment == World.Environment.THE_END) {
            return END_HOSTS.contains(material);
        }
        return OVERWORLD_HOSTS.contains(material);
    }

    /**
     * Decides whether a buried host block at {@code (x, y, z)} should be
     * disguised as a fake decoy ore and returns that fake ore material, or
     * {@code null} when unchanged.
     */
    public static Material fakeOreFor(WorldSettings settings,
                                      World.Environment environment,
                                      int x,
                                      int y,
                                      int z,
                                      long salt) {
        Material assumedHost = fallbackStone(environment, y);
        return fakeOreFor(settings, environment, assumedHost, x, y, z, salt);
    }

    /**
     * Zero-GC, depth- and host-rock-aware fake decoy ore selection.
     */
    public static Material fakeOreFor(WorldSettings settings,
                                      World.Environment environment,
                                      Material hostMaterial,
                                      int x,
                                      int y,
                                      int z,
                                      long salt) {
        if (settings == null || !settings.fakeOresEnabled()
                || !isHostBlock(hostMaterial, environment)) {
            return null;
        }
        long hash = mix64(x, y, z, salt ^ 0x9E3779B97F4A7C15L);
        int roll = (int) (hash & 0xFFFF);
        int threshold = (int) Math.round(settings.fakeOreDensity() * 65536.0);
        if (roll >= threshold) {
            return null;
        }
        FakeOreLookup lookup = FAKE_CACHE.computeIfAbsent(settings, FakeOreLookup::new);
        return lookup.pick(environment, hostMaterial, y, hash >>> 16);
    }

    /**
     * Returns the depth-matched list of decoy ores for the given environment and height.
     */
    public static List<Material> fakeOrePool(WorldSettings settings,
                                             World.Environment environment,
                                             int y) {
        return fakeOrePool(settings, environment, fallbackStone(environment, y), y);
    }

    /**
     * Returns the depth- and host-rock-matched list of decoy ores.
     */
    public static List<Material> fakeOrePool(WorldSettings settings,
                                             World.Environment environment,
                                             Material hostMaterial,
                                             int y) {
        if (settings == null) {
            return List.of();
        }
        if (!settings.fakeOres().isEmpty()) {
            return settings.fakeOres();
        }
        boolean preferDeepslate = hostMaterial == Material.DEEPSLATE
                || (hostMaterial == Material.TUFF && y < 0)
                || (hostMaterial == null && y < 0);
        List<Material> result = new ArrayList<>();
        for (Material mat : settings.hiddenBlocks()) {
            if (!vn.madoez.antixag.protocol.BlockStateRegistry.isBlockMaterial(mat)
                    || vn.madoez.antixag.protocol.BlockStateRegistry.isAirMaterial(mat)) {
                continue;
            }
            if (isCompatibleFakeOre(mat, environment, preferDeepslate, y)) {
                result.add(mat);
            }
        }
        return result;
    }

    private static boolean isCompatibleFakeOre(Material mat,
                                                 World.Environment environment,
                                                 boolean deepslateHost,
                                                 int y) {
        String name = mat.name();
        if (environment == World.Environment.NETHER) {
            if (!name.startsWith("NETHER_") && mat != Material.ANCIENT_DEBRIS) {
                return false;
            }
            int[] range = ORE_Y_RANGE.get(mat);
            return range == null || (y >= range[0] && y <= range[1]);
        }
        if (environment == World.Environment.THE_END) {
            return false; // Vanilla End has no natural ores unless fake-ores.ores is explicitly customized.
        }
        if (name.startsWith("NETHER_") || mat == Material.ANCIENT_DEBRIS) {
            return false;
        }
        if (!name.endsWith("_ORE")) {
            return false;
        }
        boolean isDeepslateOre = name.startsWith("DEEPSLATE_");
        if (isDeepslateOre != deepslateHost) {
            return false;
        }
        int[] range = ORE_Y_RANGE.get(mat);
        return range == null || (y >= range[0] && y <= range[1]);
    }

    /**
     * Returns the palette that matches the given environment and height.
     */
    public static List<Material> paletteFor(WorldSettings settings,
                                            World.Environment environment,
                                            int y) {
        return paletteFor(settings, environment, null, y);
    }

    /**
     * Returns the camouflage palette matching environment, depth, and optional ore variant.
     */
    public static List<Material> paletteFor(WorldSettings settings,
                                            World.Environment environment,
                                            Material originalHidden,
                                            int y) {
        if (environment == World.Environment.NETHER) {
            return settings.netherPalette().isEmpty()
                    ? settings.overworldPalette()
                    : settings.netherPalette();
        }
        if (environment == World.Environment.THE_END) {
            return settings.endPalette().isEmpty()
                    ? settings.overworldPalette()
                    : settings.endPalette();
        }
        if (originalHidden != null) {
            String name = originalHidden.name();
            if (name.startsWith("DEEPSLATE_")) {
                return settings.deepslatePalette().isEmpty()
                        ? settings.overworldPalette()
                        : settings.deepslatePalette();
            }
            if (name.endsWith("_ORE") && !name.startsWith("NETHER_") && y >= -8) {
                return settings.overworldPalette();
            }
        }
        if (y < 0) {
            return settings.deepslatePalette().isEmpty()
                    ? settings.overworldPalette()
                    : settings.deepslatePalette();
        }
        return settings.overworldPalette();
    }

    private static Material fallbackStone(World.Environment environment, int y) {
        if (environment == World.Environment.NETHER) {
            return Material.NETHERRACK;
        }
        if (environment == World.Environment.THE_END) {
            return Material.END_STONE;
        }
        return y < 0 ? Material.DEEPSLATE : Material.STONE;
    }

    /**
     * 64-bit SplitMix spatial coordinate hash.
     */
    public static long mix64(int x, int y, int z, long salt) {
        long h = salt;
        h ^= (long) x * 0x9E3779B97F4A7C15L;
        h ^= (long) y * 0xBF58476D1CE4E5B9L;
        h ^= (long) z * 0x94D049BB133111EBL;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    /**
     * Precomputed immutable per-settings decoy lookup table eliminating per-block
     * list allocations during chunk scanning.
     *
     * <p>Indexes pools by shifted world Y-section index (covering Y in
     * {@code [-64 .. 320)}) for both Overworld stone and Overworld deepslate,
     * plus Nether and End.</p>
     */
    private static final class FakeOreLookup {
        private static final int MIN_BAND_Y = -64;
        private static final int MAX_BAND_Y = 320;
        private static final int BAND_COUNT = (MAX_BAND_Y - MIN_BAND_Y) >> 4; // 24 bands of 16 blocks

        private final Material[] customOverride;
        private final Material[][] stoneBands;
        private final Material[][] deepslateBands;
        private final Material[][] netherBands;

        FakeOreLookup(WorldSettings settings) {
            if (!settings.fakeOres().isEmpty()) {
                this.customOverride = settings.fakeOres().toArray(new Material[0]);
                this.stoneBands = null;
                this.deepslateBands = null;
                this.netherBands = null;
                return;
            }
            this.customOverride = null;
            this.stoneBands = new Material[BAND_COUNT][];
            this.deepslateBands = new Material[BAND_COUNT][];
            this.netherBands = new Material[BAND_COUNT][];

            for (int b = 0; b < BAND_COUNT; b++) {
                int sampleY = MIN_BAND_Y + b * 16 + 8;
                stoneBands[b] = fakeOrePool(settings, World.Environment.NORMAL,
                        Material.STONE, sampleY).toArray(new Material[0]);
                deepslateBands[b] = fakeOrePool(settings, World.Environment.NORMAL,
                        Material.DEEPSLATE, sampleY).toArray(new Material[0]);
                netherBands[b] = fakeOrePool(settings, World.Environment.NETHER,
                        Material.NETHERRACK, sampleY).toArray(new Material[0]);
            }
        }

        Material pick(World.Environment environment, Material host, int y, long spin) {
            if (customOverride != null) {
                if (customOverride.length == 0) {
                    return null;
                }
                return customOverride[(int) Long.remainderUnsigned(spin, customOverride.length)];
            }
            if (environment == World.Environment.THE_END) {
                return null;
            }
            int band = (y - MIN_BAND_Y) >> 4;
            if (band < 0 || band >= BAND_COUNT) {
                return null;
            }
            Material[] pool;
            if (environment == World.Environment.NETHER) {
                pool = netherBands[band];
            } else {
                boolean deepslateHost = host == Material.DEEPSLATE
                        || (host == Material.TUFF && y < 0);
                pool = deepslateHost ? deepslateBands[band] : stoneBands[band];
            }
            if (pool == null || pool.length == 0) {
                return null;
            }
            return pool[(int) Long.remainderUnsigned(spin, pool.length)];
        }
    }
}