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
import vn.madoez.antixag.engine.Camouflage;

import org.bukkit.Material;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Immutable, precomputed primitive lookup tables built once at startup/reload
 * for a {@link WorldSettings} + {@link World.Environment} pair.
 *
 * <p>Every Netty packet hot-path check reduces to O(1) bounds-checked indexing
 * into {@code boolean[]} and {@code int[]} arrays with zero object allocations
 * and zero Bukkit world/block API calls.</p>
 */
public final class WorldLookupTable {

    private static final int MIN_BAND_Y = -64;
    private static final int MAX_BAND_Y = 320;
    private static final int BAND_COUNT = (MAX_BAND_Y - MIN_BAND_Y) >> 4;

    private final WorldSettings settings;
    private final World.Environment environment;
    private final int tableLength;

    /** O(1) hidden target flag (ores OR enabled storage blocks) indexed by global state ID. */
    private final boolean[] isHiddenTarget;
    /** O(1) ore target flag (hidden-blocks only) indexed by global state ID. */
    private final boolean[] isOreTarget;
    /** O(1) storage/base-ESP target flag indexed by global state ID. */
    private final boolean[] isStorageTarget;
    /** O(1) strictly opaque full-cube occluding solid flag indexed by global state ID. */
    private final boolean[] isOccludingSolid;
    /** O(1) eligible underground host rock flag for DECOY mode indexed by global state ID. */
    private final boolean[] isHostRock;
    /** O(1) deepslate/deep-tuff host flag for Y-matched DECOY selection. */
    private final boolean[] isDeepslateHost;
    /** O(1) primary replacement state ID (Y >= 0 / Nether / End / deepslate-variant ores). */
    private final int[] replacementStateId;
    /** O(1) deep replacement state ID (Overworld Y < 0 -> DEEPSLATE palette). */
    private final int[] deepReplacementStateId;

    private final boolean randomizeCamouflage;
    private final int[] overworldPaletteIds;
    private final int[] deepslatePaletteIds;
    private final int[] netherPaletteIds;
    private final int[] endPaletteIds;
    private final int defaultOverworldId;
    private final int defaultDeepslateId;
    private final int defaultNetherId;
    private final int defaultEndId;

    private final int[] customDecoyIds;
    private final int[][] stoneDecoyBands;
    private final int[][] deepslateDecoyBands;
    private final int[][] netherDecoyBands;

    private final boolean hasAnyOreTargets;
    private final boolean hasAnyStorageTargets;

    private WorldLookupTable(WorldSettings settings,
                             World.Environment environment,
                             int tableLength,
                             boolean[] isHiddenTarget,
                             boolean[] isOreTarget,
                             boolean[] isStorageTarget,
                             boolean[] isOccludingSolid,
                             boolean[] isHostRock,
                             boolean[] isDeepslateHost,
                             int[] replacementStateId,
                             int[] deepReplacementStateId,
                             boolean randomizeCamouflage,
                             int[] overworldPaletteIds,
                             int[] deepslatePaletteIds,
                             int[] netherPaletteIds,
                             int[] endPaletteIds,
                             int defaultOverworldId,
                             int defaultDeepslateId,
                             int defaultNetherId,
                             int defaultEndId,
                             int[] customDecoyIds,
                             int[][] stoneDecoyBands,
                             int[][] deepslateDecoyBands,
                             int[][] netherDecoyBands,
                             boolean hasAnyOreTargets,
                             boolean hasAnyStorageTargets) {
        this.settings = settings;
        this.environment = environment;
        this.tableLength = tableLength;
        this.isHiddenTarget = isHiddenTarget;
        this.isOreTarget = isOreTarget;
        this.isStorageTarget = isStorageTarget;
        this.isOccludingSolid = isOccludingSolid;
        this.isHostRock = isHostRock;
        this.isDeepslateHost = isDeepslateHost;
        this.replacementStateId = replacementStateId;
        this.deepReplacementStateId = deepReplacementStateId;
        this.randomizeCamouflage = randomizeCamouflage;
        this.overworldPaletteIds = overworldPaletteIds;
        this.deepslatePaletteIds = deepslatePaletteIds;
        this.netherPaletteIds = netherPaletteIds;
        this.endPaletteIds = endPaletteIds;
        this.defaultOverworldId = defaultOverworldId;
        this.defaultDeepslateId = defaultDeepslateId;
        this.defaultNetherId = defaultNetherId;
        this.defaultEndId = defaultEndId;
        this.customDecoyIds = customDecoyIds;
        this.stoneDecoyBands = stoneDecoyBands;
        this.deepslateDecoyBands = deepslateDecoyBands;
        this.netherDecoyBands = netherDecoyBands;
        this.hasAnyOreTargets = hasAnyOreTargets;
        this.hasAnyStorageTargets = hasAnyStorageTargets;
    }

    /**
     * Builds immutable precomputed primitive arrays for the given world settings
     * and dimension environment.
     */
    public static WorldLookupTable build(BlockStateRegistry registry,
                                         WorldSettings settings,
                                         World.Environment environment) {
        World.Environment env = environment == null ? World.Environment.NORMAL : environment;
        Material[] matTable = registry.materialTable();
        boolean[] occluding = registry.occludingSolidTable();
        int len = Math.max(matTable.length, registry.registrySize());

        boolean[] hiddenTarget = new boolean[len];
        boolean[] oreTarget = new boolean[len];
        boolean[] storageTarget = new boolean[len];
        boolean[] hostRock = new boolean[len];
        boolean[] deepslateHost = new boolean[len];
        int[] primaryRepl = new int[len];
        int[] deepRepl = new int[len];
        Arrays.fill(primaryRepl, -1);
        Arrays.fill(deepRepl, -1);

        int[] owPal = toStateIds(registry, settings.overworldPalette());
        int[] dsPal = toStateIds(registry, settings.deepslatePalette());
        int[] nePal = toStateIds(registry, settings.netherPalette());
        int[] enPal = toStateIds(registry, settings.endPalette());

        int defStone = owPal.length > 0 ? owPal[0] : registry.idOf(Material.STONE);
        int defDeep = dsPal.length > 0 ? dsPal[0]
                : (registry.idOf(Material.DEEPSLATE) >= 0 ? registry.idOf(Material.DEEPSLATE) : defStone);
        int defNether = nePal.length > 0 ? nePal[0]
                : (registry.idOf(Material.NETHERRACK) >= 0 ? registry.idOf(Material.NETHERRACK) : defStone);
        int defEnd = enPal.length > 0 ? enPal[0]
                : (registry.idOf(Material.END_STONE) >= 0 ? registry.idOf(Material.END_STONE) : defStone);

        Set<Material> hiddenMaterials = settings.hiddenBlocks();
        boolean storageEnabled = settings.storageHidingEnabled();
        Set<Material> storageMaterials = storageEnabled ? settings.storageBlocks() : Set.of();

        boolean anyOre = false;
        boolean anyStorage = false;

        for (int id = 0; id < len; id++) {
            Material mat = id < matTable.length ? matTable[id] : null;
            if (mat == null) {
                continue;
            }
            boolean isOre = hiddenMaterials.contains(mat);
            boolean isStorage = storageEnabled && storageMaterials.contains(mat);
            if (isOre) {
                oreTarget[id] = true;
                hiddenTarget[id] = true;
                anyOre = true;
            }
            if (isStorage) {
                storageTarget[id] = true;
                hiddenTarget[id] = true;
                anyStorage = true;
            }
            if (hiddenTarget[id]) {
                if (env == World.Environment.NETHER) {
                    primaryRepl[id] = defNether;
                    deepRepl[id] = defNether;
                } else if (env == World.Environment.THE_END) {
                    primaryRepl[id] = defEnd;
                    deepRepl[id] = defEnd;
                } else {
                    boolean dsOre = mat.name().startsWith("DEEPSLATE_");
                    primaryRepl[id] = dsOre ? defDeep : defStone;
                    deepRepl[id] = defDeep;
                }
            }
            if (Camouflage.isHostBlock(mat, env)) {
                hostRock[id] = true;
                if (mat == Material.DEEPSLATE) {
                    deepslateHost[id] = true;
                }
            }
        }

        // Also cover default IDs of materials not scanned (e.g., sparse test registries).
        for (Material mat : hiddenMaterials) {
            int id = registry.idOf(mat);
            if (id >= 0 && id < len) {
                oreTarget[id] = true;
                hiddenTarget[id] = true;
                anyOre = true;
                if (primaryRepl[id] < 0) {
                    if (env == World.Environment.NETHER) {
                        primaryRepl[id] = defNether;
                        deepRepl[id] = defNether;
                    } else if (env == World.Environment.THE_END) {
                        primaryRepl[id] = defEnd;
                        deepRepl[id] = defEnd;
                    } else {
                        primaryRepl[id] = mat.name().startsWith("DEEPSLATE_") ? defDeep : defStone;
                        deepRepl[id] = defDeep;
                    }
                }
            }
        }
        if (storageEnabled) {
            for (Material mat : storageMaterials) {
                int id = registry.idOf(mat);
                if (id >= 0 && id < len) {
                    storageTarget[id] = true;
                    hiddenTarget[id] = true;
                    anyStorage = true;
                    if (primaryRepl[id] < 0) {
                        if (env == World.Environment.NETHER) {
                            primaryRepl[id] = defNether;
                            deepRepl[id] = defNether;
                        } else if (env == World.Environment.THE_END) {
                            primaryRepl[id] = defEnd;
                            deepRepl[id] = defEnd;
                        } else {
                            primaryRepl[id] = defStone;
                            deepRepl[id] = defDeep;
                        }
                    }
                }
            }
        }

        // Precompute decoy global block state IDs by Y-band (zero allocation on Netty).
        int[] customDecoys = null;
        int[][] stoneBands = null;
        int[][] deepBands = null;
        int[][] netherBands = null;
        if (!settings.fakeOres().isEmpty()) {
            customDecoys = toStateIds(registry, settings.fakeOres());
        } else {
            stoneBands = new int[BAND_COUNT][];
            deepBands = new int[BAND_COUNT][];
            netherBands = new int[BAND_COUNT][];
            for (int b = 0; b < BAND_COUNT; b++) {
                int sampleY = MIN_BAND_Y + (b << 4) + 8;
                stoneBands[b] = toStateIds(registry,
                        Camouflage.fakeOrePool(settings, World.Environment.NORMAL, Material.STONE, sampleY));
                deepBands[b] = toStateIds(registry,
                        Camouflage.fakeOrePool(settings, World.Environment.NORMAL, Material.DEEPSLATE, sampleY));
                netherBands[b] = toStateIds(registry,
                        Camouflage.fakeOrePool(settings, World.Environment.NETHER, Material.NETHERRACK, sampleY));
            }
        }

        return new WorldLookupTable(
                settings, env, len,
                hiddenTarget, oreTarget, storageTarget, occluding, hostRock, deepslateHost,
                primaryRepl, deepRepl,
                settings.randomizeCamouflage(),
                owPal, dsPal, nePal, enPal,
                defStone, defDeep, defNether, defEnd,
                customDecoys, stoneBands, deepBands, netherBands,
                anyOre, anyStorage
        );
    }

    private static int[] toStateIds(BlockStateRegistry registry, List<Material> materials) {
        if (materials == null || materials.isEmpty()) {
            return new int[0];
        }
        List<Integer> ids = new ArrayList<>(materials.size());
        for (Material mat : materials) {
            if (mat == null) {
                continue;
            }
            int id = registry.idOf(mat);
            if (id >= 0) {
                ids.add(id);
            }
        }
        int[] arr = new int[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            arr[i] = ids.get(i);
        }
        return arr;
    }

    public WorldSettings settings() {
        return settings;
    }

    public World.Environment environment() {
        return environment;
    }

    /** Direct read-only access to the immutable hidden-target lookup array. */
    public boolean[] isHiddenTargetArray() {
        return isHiddenTarget;
    }

    /** Direct read-only access to the immutable occluding-solid lookup array. */
    public boolean[] isOccludingSolidArray() {
        return isOccludingSolid;
    }

    /** Direct read-only access to the immutable primary replacement state ID array. */
    public int[] replacementStateIdArray() {
        return replacementStateId;
    }

    public boolean isHiddenTarget(int stateId) {
        return stateId >= 0 && stateId < isHiddenTarget.length && isHiddenTarget[stateId];
    }

    public boolean isOreTarget(int stateId) {
        return stateId >= 0 && stateId < isOreTarget.length && isOreTarget[stateId];
    }

    public boolean isStorageTarget(int stateId) {
        return stateId >= 0 && stateId < isStorageTarget.length && isStorageTarget[stateId];
    }

    public boolean isOccludingSolid(int stateId) {
        return stateId >= 0 && stateId < isOccludingSolid.length && isOccludingSolid[stateId];
    }

    public boolean isHostRock(int stateId) {
        return stateId >= 0 && stateId < isHostRock.length && isHostRock[stateId];
    }

    public boolean hasAnyTargets() {
        return hasAnyOreTargets || hasAnyStorageTargets;
    }

    public boolean hasAnyStorageTargets() {
        return hasAnyStorageTargets;
    }

    public int tableLength() {
        return tableLength;
    }

    /**
     * Resolves the camouflage replacement global block state ID in O(1) with
     * zero object allocation, honoring dimension, Y-level ({@code Y < 0}
     * Deepslate vs {@code Y >= 0} Stone), ore rock variant, and optional
     * deterministic palette randomization.
     */
    public int replacementFor(int originalStateId, int x, int y, int z, long salt) {
        if (!randomizeCamouflage) {
            if (originalStateId >= 0 && originalStateId < replacementStateId.length) {
                int id = (environment == World.Environment.NORMAL && y < 0)
                        ? deepReplacementStateId[originalStateId]
                        : replacementStateId[originalStateId];
                if (id >= 0) {
                    return id;
                }
            }
            return fallbackReplacement(y);
        }

        int[] palette = paletteFor(originalStateId, y);
        if (palette.length == 0) {
            return fallbackReplacement(y);
        }
        if (palette.length == 1) {
            return palette[0];
        }
        long hash = Camouflage.mix64(x, y, z, salt);
        int idx = (int) Long.remainderUnsigned(hash, palette.length);
        return palette[idx];
    }

    private int[] paletteFor(int originalStateId, int y) {
        if (environment == World.Environment.NETHER) {
            return netherPaletteIds.length > 0 ? netherPaletteIds : overworldPaletteIds;
        }
        if (environment == World.Environment.THE_END) {
            return endPaletteIds.length > 0 ? endPaletteIds : overworldPaletteIds;
        }
        // Deepslate ore pocket at Y >= 0 still camouflages using deepslate palette.
        if (originalStateId >= 0 && originalStateId < replacementStateId.length
                && replacementStateId[originalStateId] == defaultDeepslateId
                && defaultDeepslateId != defaultOverworldId
                && deepslatePaletteIds.length > 0) {
            return deepslatePaletteIds;
        }
        if (y < 0 && deepslatePaletteIds.length > 0) {
            return deepslatePaletteIds;
        }
        return overworldPaletteIds;
    }

    private int fallbackReplacement(int y) {
        if (environment == World.Environment.NETHER) {
            return defaultNetherId;
        }
        if (environment == World.Environment.THE_END) {
            return defaultEndId;
        }
        return y < 0 ? defaultDeepslateId : defaultOverworldId;
    }

    /**
     * Resolves a depth- and host-rock-matched decoy global block state ID in
     * O(1) with zero object allocation, or {@code -1} if no decoy fits.
     */
    public int decoyStateIdFor(int hostStateId, int y, long spin) {
        if (customDecoyIds != null) {
            if (customDecoyIds.length == 0) {
                return -1;
            }
            return customDecoyIds[(int) Long.remainderUnsigned(spin, customDecoyIds.length)];
        }
        if (environment == World.Environment.THE_END) {
            return -1;
        }
        int band = (y - MIN_BAND_Y) >> 4;
        if (band < 0 || band >= BAND_COUNT) {
            return -1;
        }
        int[] pool;
        if (environment == World.Environment.NETHER) {
            pool = netherDecoyBands[band];
        } else {
            boolean deep = (hostStateId >= 0 && hostStateId < isDeepslateHost.length
                    && isDeepslateHost[hostStateId]) || y < 0;
            pool = deep ? deepslateDecoyBands[band] : stoneDecoyBands[band];
        }
        if (pool == null || pool.length == 0) {
            return -1;
        }
        return pool[(int) Long.remainderUnsigned(spin, pool.length)];
    }
}
