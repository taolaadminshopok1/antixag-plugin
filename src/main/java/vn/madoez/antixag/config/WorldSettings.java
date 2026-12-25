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
package vn.madoez.antixag.config;

import org.bukkit.Material;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Immutable per-world configuration snapshot supporting dual-mode Anti-Xray
 * ({@link EngineMode#HIDE}, {@link EngineMode#DECOY}, {@link EngineMode#OFF}),
 * occlusion rules, deterministic decoy vein parameters, and opt-in proximity
 * storage / base hiding.
 */
public final class WorldSettings {

    /** Primary per-world Anti-Xray engine mode. */
    public enum EngineMode {
        /** Disabled for this world. */
        OFF,
        /** Mode 1: Hide completely occluded ores/targets using dimension-accurate camouflage. */
        HIDE,
        /** Mode 2: Hide real occluded ores + inject deterministic hash-seeded vein-shaped decoy ores. */
        DECOY
    }

    /** Strategy used to decide which real ores are concealed from clients. */
    public enum HideMode {
        /** Only ores that are strictly 6-face occluded (no non-occluding neighbor) are concealed. */
        GRADUALLY,
        /** If any member of an ore vein is occluded, the entire vein is concealed. */
        FULL_VEIN,
        /** Every configured ore in Y-range is concealed, even when naturally exposed. */
        ALL
    }

    /** Strategy used to decide how many ores are revealed at once. */
    public enum RevealMode {
        /** Only exposed ores within update-radius are revealed. */
        SINGLE,
        /** The whole vein is revealed as soon as one member becomes exposed. */
        VEIN
    }

    private final boolean enabled;
    private final EngineMode engineMode;
    private final int minY;
    private final int maxY;
    private final int decoyMinY;
    private final int decoyMaxY;
    private final int maxDecoyClusterSize;
    private final Set<Material> hiddenBlocks;
    private final HideMode hideMode;
    private final RevealMode revealMode;
    private final boolean randomizeCamouflage;
    private final boolean hidePlacedBlocks;
    private final boolean restoreOnUnload;
    private final boolean fakeOresEnabled;
    private final double fakeOreDensity;
    private final List<Material> fakeOres;
    private final boolean storageHidingEnabled;
    private final int storageRevealRadius;
    private final boolean storageRequireLineOfSight;
    private final Set<Material> storageBlocks;
    private final List<Material> overworldPalette;
    private final List<Material> deepslatePalette;
    private final List<Material> netherPalette;
    private final List<Material> endPalette;

    WorldSettings(boolean enabled,
                  EngineMode engineMode,
                  int minY,
                  int maxY,
                  int decoyMinY,
                  int decoyMaxY,
                  int maxDecoyClusterSize,
                  Set<Material> hiddenBlocks,
                  HideMode hideMode,
                  RevealMode revealMode,
                  boolean randomizeCamouflage,
                  boolean hidePlacedBlocks,
                  boolean restoreOnUnload,
                  boolean fakeOresEnabled,
                  double fakeOreDensity,
                  List<Material> fakeOres,
                  boolean storageHidingEnabled,
                  int storageRevealRadius,
                  boolean storageRequireLineOfSight,
                  Set<Material> storageBlocks,
                  List<Material> overworldPalette,
                  List<Material> deepslatePalette,
                  List<Material> netherPalette,
                  List<Material> endPalette) {
        EngineMode resolvedMode = engineMode;
        if (resolvedMode == null) {
            resolvedMode = !enabled ? EngineMode.OFF : (fakeOresEnabled ? EngineMode.DECOY : EngineMode.HIDE);
        }
        this.engineMode = resolvedMode;
        this.enabled = enabled && resolvedMode != EngineMode.OFF;
        this.minY = Math.min(minY, maxY);
        this.maxY = Math.max(minY, maxY);
        this.decoyMinY = Math.min(decoyMinY, decoyMaxY);
        this.decoyMaxY = Math.max(decoyMinY, decoyMaxY);
        this.maxDecoyClusterSize = Math.max(1, Math.min(6, maxDecoyClusterSize));
        this.hiddenBlocks = hiddenBlocks == null || hiddenBlocks.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(hiddenBlocks));
        this.hideMode = hideMode == null ? HideMode.GRADUALLY : hideMode;
        this.revealMode = revealMode == null ? RevealMode.SINGLE : revealMode;
        this.randomizeCamouflage = randomizeCamouflage;
        this.hidePlacedBlocks = hidePlacedBlocks;
        this.restoreOnUnload = restoreOnUnload;
        this.fakeOresEnabled = this.enabled && (resolvedMode == EngineMode.DECOY || fakeOresEnabled);
        this.fakeOreDensity = Math.max(0.005, Math.min(0.50, fakeOreDensity));
        this.fakeOres = fakeOres == null ? List.of() : List.copyOf(fakeOres);
        this.storageHidingEnabled = this.enabled && storageHidingEnabled;
        this.storageRevealRadius = Math.max(4, Math.min(64, storageRevealRadius));
        this.storageRequireLineOfSight = storageRequireLineOfSight;
        this.storageBlocks = storageBlocks == null || storageBlocks.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(storageBlocks));
        this.overworldPalette = List.copyOf(overworldPalette);
        this.deepslatePalette = List.copyOf(deepslatePalette);
        this.netherPalette = List.copyOf(netherPalette);
        this.endPalette = List.copyOf(endPalette);
    }

    public static WorldSettings defaults() {
        return new WorldSettings(
                true,
                EngineMode.HIDE,
                -64,
                64,
                -64,
                64,
                4,
                AntiXagConfig.defaultHiddenBlocks(),
                HideMode.GRADUALLY,
                RevealMode.SINGLE,
                false,
                true,
                true,
                false,
                0.04,
                List.of(),
                false,
                16,
                true,
                AntiXagConfig.defaultStorageBlocks(),
                List.of(Material.STONE),
                List.of(Material.DEEPSLATE),
                List.of(Material.NETHERRACK),
                List.of(Material.END_STONE)
        );
    }

    public boolean enabled() {
        return enabled;
    }

    public EngineMode engineMode() {
        return engineMode;
    }

    public int minY() {
        return minY;
    }

    public int maxY() {
        return maxY;
    }

    public int decoyMinY() {
        return decoyMinY;
    }

    public int decoyMaxY() {
        return decoyMaxY;
    }

    public int maxDecoyClusterSize() {
        return maxDecoyClusterSize;
    }

    public Set<Material> hiddenBlocks() {
        return hiddenBlocks;
    }

    public HideMode hideMode() {
        return hideMode;
    }

    public RevealMode revealMode() {
        return revealMode;
    }

    public boolean randomizeCamouflage() {
        return randomizeCamouflage;
    }

    public boolean hidePlacedBlocks() {
        return hidePlacedBlocks;
    }

    public boolean restoreOnUnload() {
        return restoreOnUnload;
    }

    public boolean fakeOresEnabled() {
        return fakeOresEnabled;
    }

    public double fakeOreDensity() {
        return fakeOreDensity;
    }

    public List<Material> fakeOres() {
        return fakeOres;
    }

    public boolean storageHidingEnabled() {
        return storageHidingEnabled;
    }

    public int storageRevealRadius() {
        return storageRevealRadius;
    }

    public boolean storageRequireLineOfSight() {
        return storageRequireLineOfSight;
    }

    public Set<Material> storageBlocks() {
        return storageBlocks;
    }

    public List<Material> overworldPalette() {
        return overworldPalette;
    }

    public List<Material> deepslatePalette() {
        return deepslatePalette;
    }

    public List<Material> netherPalette() {
        return netherPalette;
    }

    public List<Material> endPalette() {
        return endPalette;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private boolean enabled = true;
        private EngineMode engineMode = null;
        private int minY = -64;
        private int maxY = 320;
        private int decoyMinY = -64;
        private int decoyMaxY = 64;
        private boolean decoyYExplicit = false;
        private int maxDecoyClusterSize = 4;
        private Set<Material> hiddenBlocks = AntiXagConfig.defaultHiddenBlocks();
        private HideMode hideMode = HideMode.GRADUALLY;
        private RevealMode revealMode = RevealMode.SINGLE;
        private boolean randomizeCamouflage = true;
        private boolean hidePlacedBlocks = true;
        private boolean restoreOnUnload = true;
        private boolean fakeOresEnabled = false;
        private double fakeOreDensity = 0.04;
        private List<Material> fakeOres = List.of();
        private boolean storageHidingEnabled = false;
        private int storageRevealRadius = 16;
        private boolean storageRequireLineOfSight = true;
        private Set<Material> storageBlocks = AntiXagConfig.defaultStorageBlocks();
        private List<Material> overworldPalette = List.of(Material.STONE);
        private List<Material> deepslatePalette = List.of(Material.DEEPSLATE);
        private List<Material> netherPalette = List.of(Material.NETHERRACK);
        private List<Material> endPalette = List.of(Material.END_STONE);

        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            if (!enabled) {
                this.engineMode = EngineMode.OFF;
            }
            return this;
        }

        public Builder engineMode(EngineMode mode) {
            this.engineMode = mode;
            if (mode == EngineMode.OFF) {
                this.enabled = false;
                this.fakeOresEnabled = false;
            } else if (mode == EngineMode.DECOY) {
                this.enabled = true;
                this.fakeOresEnabled = true;
            } else if (mode == EngineMode.HIDE) {
                this.enabled = true;
                this.fakeOresEnabled = false;
            }
            return this;
        }

        public Builder yRange(int minY, int maxY) {
            this.minY = minY;
            this.maxY = maxY;
            return this;
        }

        public Builder decoyYRange(int decoyMinY, int decoyMaxY) {
            this.decoyMinY = decoyMinY;
            this.decoyMaxY = decoyMaxY;
            this.decoyYExplicit = true;
            return this;
        }

        public Builder maxDecoyClusterSize(int maxClusterSize) {
            this.maxDecoyClusterSize = maxClusterSize;
            return this;
        }

        public Builder hiddenBlocks(Set<Material> hiddenBlocks) {
            this.hiddenBlocks = hiddenBlocks;
            return this;
        }

        public Builder hideMode(HideMode hideMode) {
            this.hideMode = hideMode;
            return this;
        }

        public Builder revealMode(RevealMode revealMode) {
            this.revealMode = revealMode;
            return this;
        }

        public Builder randomizeCamouflage(boolean randomizeCamouflage) {
            this.randomizeCamouflage = randomizeCamouflage;
            return this;
        }

        public Builder hidePlacedBlocks(boolean hidePlacedBlocks) {
            this.hidePlacedBlocks = hidePlacedBlocks;
            return this;
        }

        public Builder restoreOnUnload(boolean restoreOnUnload) {
            this.restoreOnUnload = restoreOnUnload;
            return this;
        }

        public Builder fakeOres(boolean enabled, double density, List<Material> ores) {
            this.fakeOresEnabled = enabled;
            this.fakeOreDensity = density;
            this.fakeOres = ores == null ? List.of() : ores;
            if (enabled && this.engineMode != EngineMode.OFF) {
                this.engineMode = EngineMode.DECOY;
            }
            return this;
        }

        public Builder storageHiding(boolean enabled,
                                     int revealRadius,
                                     boolean requireLineOfSight,
                                     Set<Material> blocks) {
            this.storageHidingEnabled = enabled;
            this.storageRevealRadius = revealRadius;
            this.storageRequireLineOfSight = requireLineOfSight;
            if (blocks != null) {
                this.storageBlocks = blocks;
            }
            return this;
        }

        public Builder palettes(List<Material> overworld,
                                List<Material> deepslate,
                                List<Material> nether,
                                List<Material> end) {
            this.overworldPalette = overworld;
            this.deepslatePalette = deepslate;
            this.netherPalette = nether;
            this.endPalette = end;
            return this;
        }

        public WorldSettings build() {
            int resolvedDecoyMin = decoyYExplicit ? decoyMinY : Math.max(minY, -64);
            int resolvedDecoyMax = decoyYExplicit ? decoyMaxY : Math.min(maxY, 128);
            if (resolvedDecoyMin > resolvedDecoyMax) {
                resolvedDecoyMin = minY;
                resolvedDecoyMax = maxY;
            }
            return new WorldSettings(
                    enabled, engineMode, minY, maxY, resolvedDecoyMin, resolvedDecoyMax,
                    maxDecoyClusterSize, hiddenBlocks, hideMode, revealMode,
                    randomizeCamouflage, hidePlacedBlocks, restoreOnUnload,
                    fakeOresEnabled, fakeOreDensity, fakeOres,
                    storageHidingEnabled, storageRevealRadius, storageRequireLineOfSight, storageBlocks,
                    overworldPalette, deepslatePalette, netherPalette, endPalette
            );
        }
    }
}
