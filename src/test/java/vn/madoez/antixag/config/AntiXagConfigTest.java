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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import vn.madoez.antixag.lang.Messages;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

class AntiXagConfigTest {

    @Test
    void defaultConfigHasZeroValidationWarningsAndSane12111Defaults() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        try (var stream = getClass().getClassLoader().getResourceAsStream("config.yml");
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }

        AntiXagConfig cfg = new AntiXagConfig();
        cfg.load(yaml);

        assertTrue(cfg.validationWarnings().isEmpty(),
                "Bundled config.yml should not contain invalid materials: " + cfg.validationWarnings());
        assertEquals(1, cfg.updateRadius());
        assertTrue(cfg.msptThrottleEnabled());
        assertEquals(42.0, cfg.msptThresholdMs(), 0.001);
        assertEquals(36.0, cfg.msptRecoverMs(), 0.001);
        assertEquals(3, cfg.msptRecoverySamples());
        assertTrue(cfg.bypassCreative());
        assertTrue(cfg.bypassSpectator());
        assertTrue(cfg.antiDigSpam());
        assertEquals(16, cfg.maxDigProbesPerSecond());

        // Overworld & Nether configured out of the box
        WorldSettings overworld = cfg.settingsForWorldName("world");
        assertNotNull(overworld);
        assertTrue(overworld.enabled());
        assertEquals(WorldSettings.EngineMode.DECOY, overworld.engineMode());
        assertEquals(-64, overworld.decoyMinY());
        assertEquals(64, overworld.decoyMaxY());
        assertFalse(overworld.storageHidingEnabled());
        assertEquals(16, overworld.storageRevealRadius());
        assertTrue(overworld.storageBlocks().contains(Material.CHEST));
        assertTrue(overworld.storageBlocks().contains(Material.BARREL));
        assertTrue(overworld.storageBlocks().contains(Material.TRIAL_SPAWNER));
        assertTrue(overworld.storageBlocks().contains(Material.VAULT));
        assertTrue(overworld.storageBlocks().contains(Material.ENDER_CHEST));
        assertTrue(overworld.storageBlocks().contains(Material.BLUE_SHULKER_BOX));

        WorldSettings nether = cfg.settingsForWorldName("world_nether");
        assertNotNull(nether);
        assertTrue(nether.enabled());
        assertEquals(WorldSettings.EngineMode.DECOY, nether.engineMode());
        assertEquals(8, nether.decoyMinY());
        assertEquals(119, nether.decoyMaxY());
        assertTrue(nether.hiddenBlocks().contains(Material.ANCIENT_DEBRIS));
        assertFalse(nether.netherPalette().contains(Material.MAGMA_BLOCK));
        assertFalse(nether.netherPalette().contains(Material.SOUL_SAND));

        WorldSettings end = cfg.settingsForWorldName("world_the_end");
        assertNotNull(end);
        assertEquals(WorldSettings.EngineMode.HIDE, end.engineMode());
    }

    @Test
    void clampsUpdateRadiusAndPropagatesSettingsAndWarnings() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.update-radius", 5);
        yaml.set("settings.hide-placed-blocks", false);
        yaml.set("settings.reveal-duration-seconds", 120);
        yaml.set("settings.anti-dig-spam", false);
        yaml.set("settings.max-dig-probes-per-second", 24);
        yaml.set("settings.mspt-throttle.threshold-ms", 45.0);
        yaml.set("settings.mspt-throttle.recover-ms", 38.0);
        yaml.set("defaults.mode", "DECOY");
        yaml.set("defaults.min-y", -32);
        yaml.set("defaults.max-y", 128);
        yaml.set("defaults.decoy.density", 0.08);
        yaml.set("defaults.storage-hiding.enabled", true);
        yaml.set("defaults.storage-hiding.reveal-radius", 20);
        yaml.set("defaults.camouflage.overworld", List.of("STONE", "NOT_A_REAL_BLOCK"));

        AntiXagConfig cfg = new AntiXagConfig();
        cfg.load(yaml);

        assertEquals(2, cfg.updateRadius(), "update-radius must clamp to max 2");
        assertFalse(cfg.hidePlacedBlocks());
        assertFalse(cfg.defaults().hidePlacedBlocks());
        assertEquals(120_000L, cfg.revealDurationMillis());
        assertFalse(cfg.antiDigSpam());
        assertEquals(24, cfg.maxDigProbesPerSecond());
        assertEquals(45.0, cfg.msptThresholdMs(), 0.001);
        assertEquals(38.0, cfg.msptRecoverMs(), 0.001);
        assertEquals(WorldSettings.EngineMode.DECOY, cfg.defaults().engineMode());
        assertTrue(cfg.defaults().fakeOresEnabled());
        assertEquals(0.08, cfg.defaults().fakeOreDensity(), 0.0001);
        assertTrue(cfg.defaults().storageHidingEnabled());
        assertEquals(20, cfg.defaults().storageRevealRadius());
        assertEquals(List.of(Material.STONE), cfg.defaults().overworldPalette());
        assertEquals(1, cfg.validationWarnings().size());
    }

    @Test
    void bundledMessagesSupportHexAndContainZeroEmojis() throws Exception {
        for (String lang : List.of("messages/en.yml", "messages/vi.yml")) {
            YamlConfiguration yaml = new YamlConfiguration();
            try (var stream = getClass().getClassLoader().getResourceAsStream(lang);
                 var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                yaml.load(reader);
            }
            for (String key : yaml.getKeys(true)) {
                if (!yaml.isString(key)) {
                    continue;
                }
                String raw = yaml.getString(key);
                assertNotNull(raw);
                for (int i = 0; i < raw.length(); ) {
                    int cp = raw.codePointAt(i);
                    assertTrue(cp <= 0x024F,
                            "Unexpected non-ASCII/emoji codepoint U+" + Integer.toHexString(cp)
                                    + " in " + lang + " key " + key);
                    i += Character.charCount(cp);
                }
            }
        }
        String colored = Messages.colorize("&#EF4444AntiXag");
        assertTrue(colored.contains("\u00A7x\u00A7E\u00A7F\u00A74\u00A74\u00A74\u00A74AntiXag"));
    }
}
