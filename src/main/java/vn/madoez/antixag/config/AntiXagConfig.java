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
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Root configuration holder for AntiXag.
 */
public final class AntiXagConfig {

    /** Default list of ores that are concealed out of the box. */
    public static final List<String> DEFAULT_HIDDEN_BLOCKS = List.of(
            "COAL_ORE", "DEEPSLATE_COAL_ORE",
            "COPPER_ORE", "DEEPSLATE_COPPER_ORE",
            "IRON_ORE", "DEEPSLATE_IRON_ORE",
            "GOLD_ORE", "DEEPSLATE_GOLD_ORE",
            "NETHER_GOLD_ORE",
            "REDSTONE_ORE", "DEEPSLATE_REDSTONE_ORE",
            "LAPIS_ORE", "DEEPSLATE_LAPIS_ORE",
            "DIAMOND_ORE", "DEEPSLATE_DIAMOND_ORE",
            "EMERALD_ORE", "DEEPSLATE_EMERALD_ORE",
            "ANCIENT_DEBRIS"
    );

    private boolean debug;
    private String language = "en";
    private int autosaveSeconds = 60;
    private boolean restoreOnUnload = true;
    private boolean hidePlacedBlocks = true;
    private boolean protectFromExplosions = true;
    private boolean hideOnlyInSurvival = false;
    private boolean refreshOnGamemodeChange = true;
    private long revealDurationMillis = 300_000L;
    private int asyncChunkThreads = 2;
    private boolean antiDigSpam = true;
    private int maxDigProbesPerSecond = 16;
    private Set<String> excludedWorlds = new HashSet<>();
    private WorldSettings defaults = WorldSettings.defaults();
    private final Map<String, WorldSettings> worldOverrides = new HashMap<>();
    private final List<String> validationWarnings = new ArrayList<>();

    public void load(FileConfiguration config) {
        load(config, null);
    }

    public void load(FileConfiguration config, Logger logger) {
        validationWarnings.clear();

        debug = config.getBoolean("settings.debug", false);
        language = config.getString("settings.language", "en").trim().toLowerCase(Locale.ROOT);
        autosaveSeconds = Math.max(0, config.getInt("settings.autosave-seconds", 60));
        restoreOnUnload = config.getBoolean("settings.restore-on-unload", true);
        hidePlacedBlocks = config.getBoolean("settings.hide-placed-blocks", true);
        protectFromExplosions = config.getBoolean("settings.protect-from-explosions", true);
        hideOnlyInSurvival = config.getBoolean("settings.hide-only-in-survival", false);
        refreshOnGamemodeChange = config.getBoolean("settings.refresh-on-gamemode-change", true);
        int revealSeconds = Math.max(0, config.getInt("settings.reveal-duration-seconds", 300));
        revealDurationMillis = revealSeconds * 1000L;
        asyncChunkThreads = Math.max(0, Math.min(16, config.getInt("settings.async-chunk-threads", 2)));
        antiDigSpam = config.getBoolean("settings.anti-dig-spam", true);
        maxDigProbesPerSecond = Math.max(4, Math.min(128, config.getInt("settings.max-dig-probes-per-second", 16)));

        excludedWorlds = new HashSet<>();
        for (String name : config.getStringList("settings.excluded-worlds")) {
            if (name != null && !name.trim().isEmpty()) {
                excludedWorlds.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }

        WorldSettings baseFallback = WorldSettings.defaults();
        baseFallback = new WorldSettings(
                baseFallback.enabled(),
                baseFallback.minY(),
                baseFallback.maxY(),
                baseFallback.hiddenBlocks(),
                baseFallback.hideMode(),
                baseFallback.revealMode(),
                baseFallback.randomizeCamouflage(),
                hidePlacedBlocks,
                restoreOnUnload,
                baseFallback.fakeOresEnabled(),
                baseFallback.fakeOreDensity(),
                baseFallback.fakeOres(),
                baseFallback.overworldPalette(),
                baseFallback.deepslatePalette(),
                baseFallback.netherPalette(),
                baseFallback.endPalette()
        );

        defaults = readWorldSettings("defaults", config.getConfigurationSection("defaults"), baseFallback, logger);
        worldOverrides.clear();
        ConfigurationSection worlds = config.getConfigurationSection("worlds");
        if (worlds != null) {
            for (String key : worlds.getKeys(false)) {
                ConfigurationSection section = worlds.getConfigurationSection(key);
                if (section == null) {
                    continue;
                }
                WorldSettings resolved = readWorldSettings("worlds." + key, section, defaults, logger);
                worldOverrides.put(key.toLowerCase(Locale.ROOT), resolved);
            }
        }
    }

    private WorldSettings readWorldSettings(String path,
                                            ConfigurationSection section,
                                            WorldSettings fallback,
                                            Logger logger) {
        if (section == null) {
            return fallback;
        }
        boolean enabled = section.getBoolean("enabled", fallback.enabled());
        int minY = section.getInt("min-y", fallback.minY());
        int maxY = section.getInt("max-y", fallback.maxY());
        WorldSettings.HideMode hideMode = fallback.hideMode();
        WorldSettings.RevealMode revealMode = fallback.revealMode();
        boolean randomize = section.getBoolean("camouflage.randomize", fallback.randomizeCamouflage());
        boolean placed = section.getBoolean("hide-placed-blocks", fallback.hidePlacedBlocks());
        boolean restore = section.getBoolean("restore-on-unload", fallback.restoreOnUnload());
        boolean fakeOresEnabled = section.getBoolean("fake-ores.enabled", fallback.fakeOresEnabled());
        double fakeOreDensity = section.getDouble("fake-ores.density", fallback.fakeOreDensity());

        String rawHide = section.getString("hide-mode");
        if (rawHide != null) {
            try {
                hideMode = WorldSettings.HideMode.valueOf(rawHide.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                warn(logger, "Invalid hide-mode '" + rawHide + "' at " + path + ", keeping " + hideMode);
            }
        }
        String rawReveal = section.getString("reveal-mode");
        if (rawReveal != null) {
            try {
                revealMode = WorldSettings.RevealMode.valueOf(rawReveal.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                warn(logger, "Invalid reveal-mode '" + rawReveal + "' at " + path + ", keeping " + revealMode);
            }
        }

        Set<Material> hidden = new LinkedHashSet<>();
        if (section.isList("hidden-blocks")) {
            List<String> rawHidden = section.getStringList("hidden-blocks");
            for (String name : rawHidden) {
                if (name == null || name.trim().isEmpty()) {
                    continue;
                }
                Material material = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
                if (material == null || !material.isBlock()) {
                    warn(logger, "Unknown/non-block hidden material '" + name + "' at " + path + ".hidden-blocks");
                    continue;
                }
                hidden.add(material);
            }
            if (rawHidden.isEmpty()) {
                hidden.clear();
            } else if (hidden.isEmpty()) {
                hidden.addAll(fallback.hiddenBlocks());
            }
        } else {
            hidden.addAll(fallback.hiddenBlocks());
        }

        List<Material> fakeOres = readMaterialList(section.getConfigurationSection("fake-ores"),
                "ores", path + ".fake-ores", fallback.fakeOres(), false, logger);

        ConfigurationSection camouflage = section.getConfigurationSection("camouflage");
        List<Material> overworld = readPalette(camouflage, "overworld", path + ".camouflage",
                fallback.overworldPalette(), logger);
        List<Material> deepslate = readPalette(camouflage, "deepslate", path + ".camouflage",
                fallback.deepslatePalette(), logger);
        List<Material> nether = readPalette(camouflage, "nether", path + ".camouflage",
                fallback.netherPalette(), logger);
        List<Material> end = readPalette(camouflage, "end", path + ".camouflage",
                fallback.endPalette(), logger);

        return new WorldSettings(enabled, minY, maxY, hidden, hideMode, revealMode,
                randomize, placed, restore, fakeOresEnabled, fakeOreDensity, fakeOres,
                overworld, deepslate, nether, end);
    }

    private List<Material> readPalette(ConfigurationSection camouflage,
                                       String key,
                                       String path,
                                       List<Material> fallback,
                                       Logger logger) {
        return readMaterialList(camouflage, key, path, fallback, true, logger);
    }

    private List<Material> readMaterialList(ConfigurationSection section,
                                            String key,
                                            String path,
                                            List<Material> fallback,
                                            boolean disallowAir,
                                            Logger logger) {
        if (section == null || !section.isList(key)) {
            return fallback;
        }
        List<String> raw = section.getStringList(key);
        if (raw.isEmpty()) {
            return disallowAir ? fallback : List.of();
        }
        List<Material> result = new ArrayList<>();
        for (String name : raw) {
            if (name == null || name.trim().isEmpty()) {
                continue;
            }
            Material material = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
            if (material == null || !material.isBlock() || (disallowAir && material.isAir())) {
                warn(logger, "Invalid block material '" + name + "' at " + path + "." + key);
                continue;
            }
            result.add(material);
        }
        return result.isEmpty() ? fallback : result;
    }

    private void warn(Logger logger, String message) {
        validationWarnings.add(message);
        if (logger != null) {
            logger.warning(message);
        }
    }

    /**
     * Resolves the effective settings for a world, taking excluded worlds and
     * per-world overrides into account.
     */
    public WorldSettings settingsFor(World world) {
        if (world == null || isExcluded(world.getName())) {
            return null;
        }
        WorldSettings override = worldOverrides.get(world.getName().toLowerCase(Locale.ROOT));
        return override != null ? override : defaults;
    }

    public boolean isExcluded(String worldName) {
        return worldName != null && excludedWorlds.contains(worldName.toLowerCase(Locale.ROOT));
    }

    public boolean debug() {
        return debug;
    }

    public String language() {
        return language;
    }

    public int autosaveSeconds() {
        return autosaveSeconds;
    }

    public boolean restoreOnUnload() {
        return restoreOnUnload;
    }

    public boolean hidePlacedBlocks() {
        return hidePlacedBlocks;
    }

    public boolean protectFromExplosions() {
        return protectFromExplosions;
    }

    public boolean hideOnlyInSurvival() {
        return hideOnlyInSurvival;
    }

    public boolean refreshOnGamemodeChange() {
        return refreshOnGamemodeChange;
    }

    public long revealDurationMillis() {
        return revealDurationMillis;
    }

    public int asyncChunkThreads() {
        return asyncChunkThreads;
    }

    public boolean antiDigSpam() {
        return antiDigSpam;
    }

    public int maxDigProbesPerSecond() {
        return maxDigProbesPerSecond;
    }

    public Set<String> excludedWorlds() {
        return excludedWorlds;
    }

    public WorldSettings defaults() {
        return defaults;
    }

    public List<String> validationWarnings() {
        return List.copyOf(validationWarnings);
    }

    /**
     * Builds the effective default ore set from the built-in list.
     */
    public static Set<Material> defaultHiddenBlocks() {
        Set<Material> materials = EnumSet.noneOf(Material.class);
        for (String name : DEFAULT_HIDDEN_BLOCKS) {
            Material material = Material.matchMaterial(name);
            if (material != null) {
                materials.add(material);
            }
        }
        return materials;
    }
}
