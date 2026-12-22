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
 * Immutable per-world configuration snapshot.
 */
public final class WorldSettings {

    /** Strategy used to decide which ores are concealed from clients. */
    public enum HideMode {
        /** Only ores that are fully buried (no open neighbour) are concealed. */
        GRADUALLY,
        /** If a single member of an ore vein is buried, the entire vein is concealed. */
        FULL_VEIN,
        /** Every configured ore is concealed, even when naturally exposed. */
        ALL
    }

    /** Strategy used to decide how many ores are revealed at once. */
    public enum RevealMode {
        /** Only the ore that became exposed is revealed. */
        SINGLE,
        /** The whole vein is revealed as soon as one member becomes exposed. */
        VEIN
    }

    private final boolean enabled;
    private final int minY;
    private final int maxY;
    private final Set<Material> hiddenBlocks;
    private final HideMode hideMode;
    private final RevealMode revealMode;
    private final boolean randomizeCamouflage;
    private final boolean hidePlacedBlocks;
    private final boolean restoreOnUnload;
    private final boolean fakeOresEnabled;
    private final double fakeOreDensity;
    private final List<Material> fakeOres;
    private final List<Material> overworldPalette;
    private final List<Material> deepslatePalette;
    private final List<Material> netherPalette;
    private final List<Material> endPalette;

    WorldSettings(boolean enabled,
                  int minY,
                  int maxY,
                  Set<Material> hiddenBlocks,
                  HideMode hideMode,
                  RevealMode revealMode,
                  boolean randomizeCamouflage,
                  boolean hidePlacedBlocks,
                  boolean restoreOnUnload,
                  boolean fakeOresEnabled,
                  double fakeOreDensity,
                  List<Material> fakeOres,
                  List<Material> overworldPalette,
                  List<Material> deepslatePalette,
                  List<Material> netherPalette,
                  List<Material> endPalette) {
        this.enabled = enabled;
        this.minY = Math.min(minY, maxY);
        this.maxY = Math.max(minY, maxY);
        this.hiddenBlocks = hiddenBlocks.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(hiddenBlocks));
        this.hideMode = hideMode;
        this.revealMode = revealMode;
        this.randomizeCamouflage = randomizeCamouflage;
        this.hidePlacedBlocks = hidePlacedBlocks;
        this.restoreOnUnload = restoreOnUnload;
        this.fakeOresEnabled = fakeOresEnabled;
        this.fakeOreDensity = Math.max(0.005, Math.min(0.50, fakeOreDensity));
        this.fakeOres = List.copyOf(fakeOres);
        this.overworldPalette = List.copyOf(overworldPalette);
        this.deepslatePalette = List.copyOf(deepslatePalette);
        this.netherPalette = List.copyOf(netherPalette);
        this.endPalette = List.copyOf(endPalette);
    }

    public static WorldSettings defaults() {
        return new WorldSettings(
                true,
                -64,
                320,
                AntiXagConfig.defaultHiddenBlocks(),
                HideMode.GRADUALLY,
                RevealMode.SINGLE,
                true,
                true,
                true,
                false,
                0.05,
                List.of(),
                List.of(Material.STONE, Material.ANDESITE, Material.DIORITE, Material.GRANITE, Material.TUFF),
                List.of(Material.DEEPSLATE, Material.TUFF),
                List.of(Material.NETHERRACK, Material.BASALT, Material.BLACKSTONE),
                List.of(Material.END_STONE)
        );
    }

    public boolean enabled() {
        return enabled;
    }

    public int minY() {
        return minY;
    }

    public int maxY() {
        return maxY;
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
        private int minY = -64;
        private int maxY = 320;
        private Set<Material> hiddenBlocks = AntiXagConfig.defaultHiddenBlocks();
        private HideMode hideMode = HideMode.GRADUALLY;
        private RevealMode revealMode = RevealMode.SINGLE;
        private boolean randomizeCamouflage = true;
        private boolean hidePlacedBlocks = true;
        private boolean restoreOnUnload = true;
        private boolean fakeOresEnabled = false;
        private double fakeOreDensity = 0.05;
        private List<Material> fakeOres = List.of();
        private List<Material> overworldPalette = List.of(Material.STONE);
        private List<Material> deepslatePalette = List.of(Material.DEEPSLATE);
        private List<Material> netherPalette = List.of(Material.NETHERRACK);
        private List<Material> endPalette = List.of(Material.END_STONE);

        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        public Builder yRange(int minY, int maxY) {
            this.minY = minY;
            this.maxY = maxY;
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
            return new WorldSettings(enabled, minY, maxY, hiddenBlocks, hideMode, revealMode,
                    randomizeCamouflage, hidePlacedBlocks, restoreOnUnload,
                    fakeOresEnabled, fakeOreDensity, fakeOres,
                    overworldPalette, deepslatePalette, netherPalette, endPalette);
        }
    }
}
