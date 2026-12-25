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
 * Root configuration holder for AntiXag v2026.2.0.
 */
public final class AntiXagConfig {

    /** Default list of ores concealed out of the box. */
    public static final List<String> DEFAULT_HIDDEN_BLOCKS = List.of(
            "COAL_ORE", "DEEPSLATE_COAL_ORE",
            "COPPER_ORE", "DEEPSLATE_COPPER_ORE",
            "IRON_ORE", "DEEPSLATE_IRON_ORE",
            "GOLD_ORE", "DEEPSLATE_GOLD_ORE",
            "NETHER_GOLD_ORE", "NETHER_QUARTZ_ORE",
            "REDSTONE_ORE", "DEEPSLATE_REDSTONE_ORE",
            "LAPIS_ORE", "DEEPSLATE_LAPIS_ORE",
            "DIAMOND_ORE", "DEEPSLATE_DIAMOND_ORE",
            "EMERALD_ORE", "DEEPSLATE_EMERALD_ORE",
            "ANCIENT_DEBRIS"
    );

    /** Default storage & base-ESP target blocks (opt-in per world). */
    public static final List<String> DEFAULT_STORAGE_BLOCKS = List.of(
            "CHEST", "TRAPPED_CHEST", "BARREL", "ENDER_CHEST",
            "SPAWNER", "TRIAL_SPAWNER", "VAULT",
            "SHULKER_BOX",
            "WHITE_SHULKER_BOX", "ORANGE_SHULKER_BOX", "MAGENTA_SHULKER_BOX",
            "LIGHT_BLUE_SHULKER_BOX", "YELLOW_SHULKER_BOX", "LIME_SHULKER_BOX",
            "PINK_SHULKER_BOX", "GRAY_SHULKER_BOX", "LIGHT_GRAY_SHULKER_BOX",
            "CYAN_SHULKER_BOX", "PURPLE_SHULKER_BOX", "BLUE_SHULKER_BOX",
            "BROWN_SHULKER_BOX", "GREEN_SHULKER_BOX", "RED_SHULKER_BOX",
            "BLACK_SHULKER_BOX"
    );

    private boolean debug;
    private String language = "en";
    private int autosaveSeconds = 60;
    private int updateRadius = 1;
    private boolean restoreOnUnload = true;
    private boolean hidePlacedBlocks = true;
    private boolean protectFromExplosions = true;
    private boolean bypassCreative = true;
    private boolean bypassSpectator = true;
    private boolean hideOnlyInSurvival = false;
    private boolean refreshOnGamemodeChange = true;
    private long revealDurationMillis = 300_000L;
    private boolean antiDigSpam = true;
    private int maxDigProbesPerSecond = 16;

    // Adaptive MSPT throttle settings
    private boolean msptThrottleEnabled = true;
    private double msptThresholdMs = 42.0;
    private double msptRecoverMs = 36.0;
    private int msptRecoverySamples = 3;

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
        updateRadius = Math.max(1, Math.min(2, config.getInt("settings.update-radius", 1)));
        restoreOnUnload = config.getBoolean("settings.restore-on-unload", true);
        hidePlacedBlocks = config.getBoolean("settings.hide-placed-blocks", true);
        protectFromExplosions = config.getBoolean("settings.protect-from-explosions", true);
        bypassCreative = config.getBoolean("settings.bypass-creative", true);
        bypassSpectator = config.getBoolean("settings.bypass-spectator", true);
        hideOnlyInSurvival = config.getBoolean("settings.hide-only-in-survival", false);
        refreshOnGamemodeChange = config.getBoolean("settings.refresh-on-gamemode-change", true);
        int revealSeconds = Math.max(0, config.getInt("settings.reveal-duration-seconds", 300));
        revealDurationMillis = revealSeconds * 1000L;
        antiDigSpam = config.getBoolean("settings.anti-dig-spam", true);
        maxDigProbesPerSecond = Math.max(4, Math.min(128, config.getInt("settings.max-dig-probes-per-second", 16)));

        msptThrottleEnabled = config.getBoolean("settings.mspt-throttle.enabled", true);
        msptThresholdMs = Math.max(10.0, Math.min(200.0,
                config.getDouble("settings.mspt-throttle.threshold-ms", 42.0)));
        msptRecoverMs = Math.max(5.0, Math.min(msptThresholdMs - 1.0,
                config.getDouble("settings.mspt-throttle.recover-ms", Math.max(5.0, msptThresholdMs - 6.0))));
        msptRecoverySamples = Math.max(1, Math.min(30,
                config.getInt("settings.mspt-throttle.recovery-samples", 3)));

        excludedWorlds = new HashSet<>();
        for (String name : config.getStringList("settings.excluded-worlds")) {
            if (name != null && !name.trim().isEmpty()) {
                excludedWorlds.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }

        WorldSettings baseFallback = WorldSettings.defaults();
        baseFallback = new WorldSettings(
                baseFallback.enabled(),
                baseFallback.engineMode(),
                baseFallback.minY(),
                baseFallback.maxY(),
                baseFallback.decoyMinY(),
                baseFallback.decoyMaxY(),
                baseFallback.maxDecoyClusterSize(),
                baseFallback.hiddenBlocks(),
                baseFallback.hideMode(),
                baseFallback.revealMode(),
                baseFallback.randomizeCamouflage(),
                hidePlacedBlocks,
                restoreOnUnload,
                baseFallback.fakeOresEnabled(),
                baseFallback.fakeOreDensity(),
                baseFallback.fakeOres(),
                baseFallback.storageHidingEnabled(),
                baseFallback.storageRevealRadius(),
                baseFallback.storageRequireLineOfSight(),
                baseFallback.storageBlocks(),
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

        // Support both modern `decoy.*` and legacy `fake-ores.*` sections.
        ConfigurationSection decoySec = section.getConfigurationSection("decoy");
        ConfigurationSection legacyFakeSec = section.getConfigurationSection("fake-ores");

        boolean fakeOresEnabled = fallback.fakeOresEnabled();
        if (legacyFakeSec != null && legacyFakeSec.contains("enabled")) {
            fakeOresEnabled = legacyFakeSec.getBoolean("enabled", fakeOresEnabled);
        }
        if (decoySec != null && decoySec.contains("enabled")) {
            fakeOresEnabled = decoySec.getBoolean("enabled", fakeOresEnabled);
        }

        WorldSettings.EngineMode engineMode = fallback.engineMode();
        String rawEngineMode = section.getString("mode", section.getString("engine-mode"));
        if (rawEngineMode != null) {
            try {
                engineMode = WorldSettings.EngineMode.valueOf(rawEngineMode.trim().toUpperCase(Locale.ROOT));
                if (engineMode == WorldSettings.EngineMode.OFF) {
                    enabled = false;
                    fakeOresEnabled = false;
                } else if (engineMode == WorldSettings.EngineMode.DECOY) {
                    enabled = true;
                    fakeOresEnabled = true;
                } else {
                    enabled = true;
                    fakeOresEnabled = false;
                }
            } catch (IllegalArgumentException exception) {
                warn(logger, "Invalid mode '" + rawEngineMode + "' at " + path + ", keeping " + engineMode);
            }
        } else if (!enabled) {
            engineMode = WorldSettings.EngineMode.OFF;
        } else if (fakeOresEnabled) {
            engineMode = WorldSettings.EngineMode.DECOY;
        }

        double fakeOreDensity = fallback.fakeOreDensity();
        if (legacyFakeSec != null && legacyFakeSec.contains("density")) {
            fakeOreDensity = legacyFakeSec.getDouble("density", fakeOreDensity);
        }
        if (decoySec != null && decoySec.contains("density")) {
            fakeOreDensity = decoySec.getDouble("density", fakeOreDensity);
        }

        int decoyMinY = decoySec != null && decoySec.contains("min-y")
                ? decoySec.getInt("min-y", minY)
                : (section.contains("min-y") ? minY : fallback.decoyMinY());
        int decoyMaxY = decoySec != null && decoySec.contains("max-y")
                ? decoySec.getInt("max-y", maxY)
                : (section.contains("max-y") ? maxY : fallback.decoyMaxY());
        int maxClusterSize = decoySec != null
                ? decoySec.getInt("max-cluster-size", fallback.maxDecoyClusterSize())
                : fallback.maxDecoyClusterSize();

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

        Set<Material> hidden = readMaterialSet(section, "hidden-blocks", path, fallback.hiddenBlocks(), logger);

        List<Material> fakeOres = fallback.fakeOres();
        if (legacyFakeSec != null && legacyFakeSec.isList("ores")) {
            fakeOres = readMaterialList(legacyFakeSec, "ores", path + ".fake-ores", fakeOres, false, logger);
        }
        if (decoySec != null && decoySec.isList("ores")) {
            fakeOres = readMaterialList(decoySec, "ores", path + ".decoy", fakeOres, false, logger);
        }

        // Proximity storage / base hiding (opt-in per world)
        ConfigurationSection storageSec = section.getConfigurationSection("storage-hiding");
        boolean storageEnabled = storageSec != null
                ? storageSec.getBoolean("enabled", fallback.storageHidingEnabled())
                : fallback.storageHidingEnabled();
        int storageRadius = storageSec != null
                ? storageSec.getInt("reveal-radius", fallback.storageRevealRadius())
                : fallback.storageRevealRadius();
        boolean storageLos = storageSec != null
                ? storageSec.getBoolean("require-line-of-sight", fallback.storageRequireLineOfSight())
                : fallback.storageRequireLineOfSight();
        Set<Material> storageBlocks = storageSec != null
                ? readMaterialSet(storageSec, "blocks", path + ".storage-hiding", fallback.storageBlocks(), logger)
                : fallback.storageBlocks();

        ConfigurationSection camouflage = section.getConfigurationSection("camouflage");
        List<Material> overworld = readPalette(camouflage, "overworld", path + ".camouflage",
                fallback.overworldPalette(), logger);
        List<Material> deepslate = readPalette(camouflage, "deepslate", path + ".camouflage",
                fallback.deepslatePalette(), logger);
        List<Material> nether = readPalette(camouflage, "nether", path + ".camouflage",
                fallback.netherPalette(), logger);
        List<Material> end = readPalette(camouflage, "end", path + ".camouflage",
                fallback.endPalette(), logger);

        return new WorldSettings(
                enabled, engineMode, minY, maxY, decoyMinY, decoyMaxY, maxClusterSize,
                hidden, hideMode, revealMode, randomize, placed, restore,
                fakeOresEnabled, fakeOreDensity, fakeOres,
                storageEnabled, storageRadius, storageLos, storageBlocks,
                overworld, deepslate, nether, end
        );
    }

    private Set<Material> readMaterialSet(ConfigurationSection section,
                                          String key,
                                          String path,
                                          Set<Material> fallback,
                                          Logger logger) {
        Set<Material> out = new LinkedHashSet<>();
        if (section != null && section.isList(key)) {
            List<String> raw = section.getStringList(key);
            for (String name : raw) {
                if (name == null || name.trim().isEmpty()) {
                    continue;
                }
                Material material = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
                if (material == null || !vn.madoez.antixag.protocol.BlockStateRegistry.isBlockMaterial(material)) {
                    warn(logger, "Unknown/non-block material '" + name + "' at " + path + "." + key);
                    continue;
                }
                out.add(material);
            }
            if (raw.isEmpty()) {
                out.clear();
            } else if (out.isEmpty()) {
                out.addAll(fallback);
            }
        } else {
            out.addAll(fallback);
        }
        return out;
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
            if (material == null
                    || !vn.madoez.antixag.protocol.BlockStateRegistry.isBlockMaterial(material)
                    || (disallowAir && vn.madoez.antixag.protocol.BlockStateRegistry.isAirMaterial(material))) {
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
     * Resolves the effective settings for a Bukkit world (main-thread safe).
     */
    public WorldSettings settingsFor(World world) {
        return world == null ? null : settingsForWorldName(world.getName());
    }

    /**
     * Netty-safe O(1) lookup by cached world name string (no Bukkit {@link World} access).
     */
    public WorldSettings settingsForWorldName(String worldName) {
        if (worldName == null || isExcluded(worldName)) {
            return null;
        }
        WorldSettings override = worldOverrides.get(worldName.toLowerCase(Locale.ROOT));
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

    public int updateRadius() {
        return updateRadius;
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

    public boolean bypassCreative() {
        return bypassCreative;
    }

    public boolean bypassSpectator() {
        return bypassSpectator;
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

    public boolean antiDigSpam() {
        return antiDigSpam;
    }

    public int maxDigProbesPerSecond() {
        return maxDigProbesPerSecond;
    }

    public boolean msptThrottleEnabled() {
        return msptThrottleEnabled;
    }

    public double msptThresholdMs() {
        return msptThresholdMs;
    }

    public double msptRecoverMs() {
        return msptRecoverMs;
    }

    public int msptRecoverySamples() {
        return msptRecoverySamples;
    }

    public Set<String> excludedWorlds() {
        return excludedWorlds;
    }

    public WorldSettings defaults() {
        return defaults;
    }

    public Map<String, WorldSettings> worldOverrides() {
        return Map.copyOf(worldOverrides);
    }

    public List<String> validationWarnings() {
        return List.copyOf(validationWarnings);
    }

    /**
     * Builds the effective default hidden ore set.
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

    /**
     * Builds the effective default proximity storage / base-ESP block set.
     */
    public static Set<Material> defaultStorageBlocks() {
        Set<Material> materials = EnumSet.noneOf(Material.class);
        for (String name : DEFAULT_STORAGE_BLOCKS) {
            Material material = Material.matchMaterial(name);
            if (material != null) {
                materials.add(material);
            }
        }
        return materials;
    }
}
