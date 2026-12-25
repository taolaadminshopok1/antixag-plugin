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
import vn.madoez.antixag.util.BlockPos;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Unit tests for {@link MsptThrottle} and {@link RevealCoordinates}.
 */
class EngineControlsTest {

    @Test
    void msptThrottleStepsDecoyDownToHideAndRestoresOnceStable() {
        MsptThrottle throttle = new MsptThrottle(true, 42.0, 36.0, 3);

        assertFalse(throttle.isThrottled());
        assertEquals(WorldSettings.EngineMode.DECOY, throttle.effectiveMode(WorldSettings.EngineMode.DECOY));
        assertEquals(WorldSettings.EngineMode.HIDE, throttle.effectiveMode(WorldSettings.EngineMode.HIDE));
        assertEquals(WorldSettings.EngineMode.OFF, throttle.effectiveMode(WorldSettings.EngineMode.OFF));

        // Normal load stays unthrottled.
        assertFalse(throttle.sample(28.5));
        assertFalse(throttle.sample(41.9));
        assertFalse(throttle.isThrottled());

        // Spike at or above 42.0ms immediately steps DECOY -> HIDE.
        assertTrue(throttle.sample(42.0));
        assertTrue(throttle.isThrottled());
        assertEquals(1L, throttle.throttleTransitions());
        assertEquals(WorldSettings.EngineMode.HIDE, throttle.effectiveMode(WorldSettings.EngineMode.DECOY));
        assertEquals(WorldSettings.EngineMode.HIDE, throttle.effectiveMode(WorldSettings.EngineMode.HIDE));
        assertEquals(WorldSettings.EngineMode.OFF, throttle.effectiveMode(WorldSettings.EngineMode.OFF));

        // Hysteresis band (36 < mspt < 42) stays throttled; incomplete recovery streak resets on bounce.
        assertFalse(throttle.sample(39.0));
        assertFalse(throttle.sample(35.0)); // streak 1
        assertFalse(throttle.sample(34.0)); // streak 2
        assertFalse(throttle.sample(38.0)); // bounce resets streak to 0
        assertTrue(throttle.isThrottled());

        // Three consecutive stable samples <= 36.0ms restore DECOY.
        assertFalse(throttle.sample(35.5)); // streak 1
        assertFalse(throttle.sample(32.0)); // streak 2
        assertTrue(throttle.sample(30.0));  // streak 3 -> recovered!
        assertFalse(throttle.isThrottled());
        assertEquals(WorldSettings.EngineMode.DECOY, throttle.effectiveMode(WorldSettings.EngineMode.DECOY));
    }

    @Test
    void disabledMsptThrottleNeverStepsDown() {
        MsptThrottle throttle = new MsptThrottle(false, 42.0, 36.0, 3);
        assertFalse(throttle.sample(99.0));
        assertFalse(throttle.isThrottled());
        assertEquals(WorldSettings.EngineMode.DECOY, throttle.effectiveMode(WorldSettings.EngineMode.DECOY));
    }

    @Test
    void revealCoordinatesMatchUpdateRadius1And2AndClampOutOfRangeValues() {
        assertEquals(1, RevealCoordinates.clampRadius(0));
        assertEquals(1, RevealCoordinates.clampRadius(-3));
        assertEquals(1, RevealCoordinates.clampRadius(1));
        assertEquals(2, RevealCoordinates.clampRadius(2));
        assertEquals(2, RevealCoordinates.clampRadius(5));

        List<BlockPos> r1Excl = RevealCoordinates.collect(10, 20, 30, 1, false, -64, 320);
        assertEquals(6, r1Excl.size());
        assertFalse(r1Excl.contains(new BlockPos(10, 20, 30)));
        assertTrue(r1Excl.contains(new BlockPos(11, 20, 30)));
        assertTrue(r1Excl.contains(new BlockPos(9, 20, 30)));
        assertTrue(r1Excl.contains(new BlockPos(10, 21, 30)));
        assertTrue(r1Excl.contains(new BlockPos(10, 19, 30)));
        assertTrue(r1Excl.contains(new BlockPos(10, 20, 31)));
        assertTrue(r1Excl.contains(new BlockPos(10, 20, 29)));

        List<BlockPos> r1Incl = RevealCoordinates.collect(10, 20, 30, 1, true, -64, 320);
        assertEquals(7, r1Incl.size());

        List<BlockPos> r2Excl = RevealCoordinates.collect(10, 20, 30, 2, false, -64, 320);
        assertEquals(24, r2Excl.size());
        assertEquals(24, new HashSet<>(r2Excl).size(), "All coordinates must be unique");
        for (BlockPos p : r2Excl) {
            int manhattan = Math.abs(p.x() - 10) + Math.abs(p.y() - 20) + Math.abs(p.z() - 30);
            assertTrue(manhattan >= 1 && manhattan <= 2);
        }

        // Clamped vertical world floor check (minY = -64 excludes y = -65)
        List<BlockPos> floor = RevealCoordinates.collect(0, -64, 0, 1, false, -64, 320);
        assertEquals(5, floor.size());
        assertTrue(floor.stream().allMatch(p -> p.y() >= -64));

        // Radius 99 clamps to radius 2 -> 25 with center
        List<BlockPos> clamped = RevealCoordinates.collect(0, 0, 0, 99, true, -64, 320);
        assertEquals(25, clamped.size());
        assertEquals(Set.copyOf(clamped).size(), 25);
    }
}
