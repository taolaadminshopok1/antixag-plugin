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
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

class AntiXagConfigTest {

    @Test
    void defaultConfigHasZeroValidationWarningsAndCleanNetherPalette() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        try (var stream = getClass().getClassLoader().getResourceAsStream("config.yml");
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }

        AntiXagConfig cfg = new AntiXagConfig();
        cfg.load(yaml);

        assertTrue(cfg.validationWarnings().isEmpty(),
                "Bundled config.yml should not contain invalid materials: " + cfg.validationWarnings());
        assertFalse(cfg.defaults().hiddenBlocks().isEmpty());
        assertFalse(cfg.defaults().overworldPalette().isEmpty());
        assertFalse(cfg.defaults().deepslatePalette().isEmpty());
        assertFalse(cfg.defaults().netherPalette().contains(Material.MAGMA_BLOCK));
        assertFalse(cfg.defaults().netherPalette().contains(Material.SOUL_SAND));
        assertEquals(2, cfg.asyncChunkThreads());
        assertTrue(cfg.antiDigSpam());
        assertEquals(16, cfg.maxDigProbesPerSecond());
    }

    @Test
    void settingsHidePlacedBlocksPropagatesAndInvalidMaterialsWarn() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.hide-placed-blocks", false);
        yaml.set("settings.reveal-duration-seconds", 120);
        yaml.set("settings.async-chunk-threads", 4);
        yaml.set("settings.anti-dig-spam", false);
        yaml.set("settings.max-dig-probes-per-second", 24);
        yaml.set("defaults.min-y", -32);
        yaml.set("defaults.max-y", 128);
        yaml.set("defaults.fake-ores.enabled", true);
        yaml.set("defaults.fake-ores.density", 0.08);
        yaml.set("defaults.camouflage.overworld", java.util.List.of("STONE", "NOT_A_REAL_BLOCK"));

        AntiXagConfig cfg = new AntiXagConfig();
        cfg.load(yaml);

        assertFalse(cfg.hidePlacedBlocks());
        assertFalse(cfg.defaults().hidePlacedBlocks());
        assertEquals(120_000L, cfg.revealDurationMillis());
        assertEquals(4, cfg.asyncChunkThreads());
        assertFalse(cfg.antiDigSpam());
        assertEquals(24, cfg.maxDigProbesPerSecond());
        assertEquals(-32, cfg.defaults().minY());
        assertEquals(128, cfg.defaults().maxY());
        assertTrue(cfg.defaults().fakeOresEnabled());
        assertEquals(0.08, cfg.defaults().fakeOreDensity(), 0.0001);
        assertEquals(java.util.List.of(Material.STONE), cfg.defaults().overworldPalette());
        assertEquals(1, cfg.validationWarnings().size());
    }
}
