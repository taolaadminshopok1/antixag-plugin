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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ServerVersionTest {

    @Test
    void parsesLegacyAndModernVersionStrings() {
        ServerVersion v1204 = ServerVersion.parse("1.20.4-R0.1-SNAPSHOT");
        assertNotNull(v1204);
        assertEquals(new ServerVersion(1, 20, 4), v1204);
        assertTrue(v1204.wireFormat().hasLongArrayLengthPrefix());
        assertFalse(v1204.wireFormat().hasFluidCount());

        ServerVersion v1215 = ServerVersion.parse("git-Paper-45 (MC: 1.21.5)");
        assertNotNull(v1215);
        assertEquals(new ServerVersion(1, 21, 5), v1215);
        assertFalse(v1215.wireFormat().hasLongArrayLengthPrefix());
        assertFalse(v1215.wireFormat().hasFluidCount());

        ServerVersion v12111 = ServerVersion.parse("1.21.11-R0.1-SNAPSHOT");
        assertNotNull(v12111);
        assertFalse(v12111.wireFormat().hasLongArrayLengthPrefix());
        assertFalse(v12111.wireFormat().hasFluidCount());

        ServerVersion v261 = ServerVersion.parse("git-Purpur-12 (MC: 26.1)");
        assertNotNull(v261);
        assertEquals(new ServerVersion(26, 1, 0), v261);
        assertFalse(v261.wireFormat().hasLongArrayLengthPrefix());
        assertTrue(v261.wireFormat().hasFluidCount());
    }
}
