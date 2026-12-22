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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import vn.madoez.antixag.config.WorldSettings;

import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;

class CamouflageTest {

    @Test
    void spatialCamouflageIsDeterministicPerCoordinateAndHonorsOreVariant() {
        WorldSettings settings = WorldSettings.builder()
                .palettes(
                        List.of(Material.STONE, Material.ANDESITE, Material.DIORITE, Material.GRANITE),
                        List.of(Material.DEEPSLATE, Material.TUFF),
                        List.of(Material.NETHERRACK, Material.BASALT),
                        List.of(Material.END_STONE))
                .build();

        Material first = Camouflage.forOre(settings, World.Environment.NORMAL, 12, 40, -7, 98765L);
        Material second = Camouflage.forOre(settings, World.Environment.NORMAL, 12, 40, -7, 98765L);
        assertEquals(first, second);
        assertTrue(settings.overworldPalette().contains(first));

        Material deepslate = Camouflage.forOre(settings, World.Environment.NORMAL, 12, -32, -7, 98765L);
        assertTrue(settings.deepslatePalette().contains(deepslate));

        // Deepslate ore pocket at y=2 must disguise using deepslatePalette rather than stone.
        Material deepslateAtBorder = Camouflage.forOre(
                settings, World.Environment.NORMAL, Material.DEEPSLATE_DIAMOND_ORE, 12, 2, -7, 98765L);
        assertTrue(settings.deepslatePalette().contains(deepslateAtBorder));
    }

    @Test
    void fakeOrePoolMatchesDimensionHostRockAndVanillaYBounds() {
        WorldSettings settings = WorldSettings.builder()
                .hiddenBlocks(EnumSet.of(
                        Material.COAL_ORE,
                        Material.DIAMOND_ORE,
                        Material.DEEPSLATE_DIAMOND_ORE,
                        Material.NETHER_GOLD_ORE,
                        Material.ANCIENT_DEBRIS))
                .build();

        // Stone at y=10 can carry DIAMOND_ORE and COAL_ORE.
        List<Material> stoneY10 = Camouflage.fakeOrePool(settings, World.Environment.NORMAL, Material.STONE, 10);
        assertTrue(stoneY10.contains(Material.DIAMOND_ORE));
        assertTrue(stoneY10.contains(Material.COAL_ORE));
        assertFalse(stoneY10.contains(Material.DEEPSLATE_DIAMOND_ORE));

        // Stone high up at y=60 never receives impossible fake diamonds.
        List<Material> stoneY60 = Camouflage.fakeOrePool(settings, World.Environment.NORMAL, Material.STONE, 60);
        assertFalse(stoneY60.contains(Material.DIAMOND_ORE));
        assertTrue(stoneY60.contains(Material.COAL_ORE));

        // Deep deepslate only receives deepslate ore variants.
        List<Material> deep = Camouflage.fakeOrePool(settings, World.Environment.NORMAL, Material.DEEPSLATE, -40);
        assertEquals(List.of(Material.DEEPSLATE_DIAMOND_ORE), deep);

        // Nether debris peak Y=15 includes both nether gold & debris; Soul Sand is ineligible host rock.
        List<Material> nether = Camouflage.fakeOrePool(settings, World.Environment.NETHER, Material.NETHERRACK, 15);
        assertTrue(nether.contains(Material.NETHER_GOLD_ORE));
        assertTrue(nether.contains(Material.ANCIENT_DEBRIS));
        assertFalse(nether.contains(Material.DIAMOND_ORE));
        assertFalse(Camouflage.isHostBlock(Material.SOUL_SAND, World.Environment.NETHER));
    }
}
