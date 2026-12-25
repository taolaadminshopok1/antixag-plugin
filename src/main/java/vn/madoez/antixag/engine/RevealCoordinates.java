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

import vn.madoez.antixag.util.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Computes deterministic block update coordinates around an edited or
 * interacted block for a configurable {@code update-radius} (clamped to
 * {@code 1..2}, matching Paper Anti-Xray Manhattan neighborhood semantics).
 */
public final class RevealCoordinates {

    public static final int MIN_RADIUS = 1;
    public static final int MAX_RADIUS = 2;

    private RevealCoordinates() {
    }

    /**
     * Clamps a configured update radius into the safe range {@code [1, 2]}.
     */
    public static int clampRadius(int radius) {
        return Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, radius));
    }

    /**
     * Collects all world coordinates within Manhattan distance {@code <= clampRadius(radius)}
     * of {@code (x, y, z)} bounded vertically by {@code [minY, maxY)}.
     *
     * <p>For radius {@code 1}: 6 face neighbors (7 with center).
     * For radius {@code 2}: 24 neighbors (25 with center).</p>
     */
    public static List<BlockPos> collect(int x,
                                         int y,
                                         int z,
                                         int radius,
                                         boolean includeCenter,
                                         int minY,
                                         int maxY) {
        int r = clampRadius(radius);
        int capacity = r == 1 ? 7 : 25;
        List<BlockPos> result = new ArrayList<>(capacity);
        for (int dx = -r; dx <= r; dx++) {
            int remX = r - Math.abs(dx);
            for (int dy = -remX; dy <= remX; dy++) {
                int ny = y + dy;
                if (ny < minY || ny >= maxY) {
                    continue;
                }
                int remY = remX - Math.abs(dy);
                for (int dz = -remY; dz <= remY; dz++) {
                    if (!includeCenter && dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    result.add(new BlockPos(x + dx, ny, z + dz));
                }
            }
        }
        return result;
    }

    /**
     * Returns whether {@code (ax, ay, az)} is directly face-adjacent to
     * {@code (bx, by, bz)} (Manhattan distance == 1).
     */
    public static boolean isFaceAdjacent(int ax, int ay, int az, int bx, int by, int bz) {
        return Math.abs(ax - bx) + Math.abs(ay - by) + Math.abs(az - bz) == 1;
    }
}
