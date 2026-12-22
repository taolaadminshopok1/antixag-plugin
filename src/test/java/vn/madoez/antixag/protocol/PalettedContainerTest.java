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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Tests the wire format of the paletted container across MC 1.20.2-1.21.4 and 1.21.5+.
 */
class PalettedContainerTest {

    private static byte[] encode(int[] values, int bits, boolean prefix) {
        ByteCursor cursor = new ByteCursor(new byte[16384]);
        cursor.writeUnsignedByte(bits);
        java.util.List<Integer> palette = new java.util.ArrayList<>();
        for (int value : values) {
            if (!palette.contains(value)) {
                palette.add(value);
            }
        }
        cursor.writeVarInt(palette.size());
        for (int value : palette) {
            cursor.writeVarInt(value);
        }
        int valuesPerLong = 64 / bits;
        long[] storage = new long[(values.length + valuesPerLong - 1) / valuesPerLong];
        for (int i = 0; i < values.length; i++) {
            int longIndex = i / valuesPerLong;
            int bitOffset = (i - longIndex * valuesPerLong) * bits;
            storage[longIndex] |= ((long) palette.indexOf(values[i]) & ((1L << bits) - 1L)) << bitOffset;
        }
        if (prefix) {
            cursor.writeVarInt(storage.length);
        }
        for (long value : storage) {
            cursor.writeLong(value);
        }
        byte[] result = new byte[cursor.position()];
        System.arraycopy(cursor.data(), 0, result, 0, result.length);
        return result;
    }

    private static byte[] encodeDirect(int[] values, int bits, boolean prefix) {
        ByteCursor cursor = new ByteCursor(new byte[16384]);
        cursor.writeUnsignedByte(bits);
        int valuesPerLong = 64 / bits;
        long[] storage = new long[(values.length + valuesPerLong - 1) / valuesPerLong];
        long mask = (1L << bits) - 1L;
        for (int i = 0; i < values.length; i++) {
            int longIndex = i / valuesPerLong;
            int bitOffset = (i - longIndex * valuesPerLong) * bits;
            storage[longIndex] |= ((long) values[i] & mask) << bitOffset;
        }
        if (prefix) {
            cursor.writeVarInt(storage.length);
        }
        for (long value : storage) {
            cursor.writeLong(value);
        }
        byte[] result = new byte[cursor.position()];
        System.arraycopy(cursor.data(), 0, result, 0, result.length);
        return result;
    }

    @Test
    void decodesALocalPalette() {
        int[] values = new int[4096];
        for (int i = 0; i < values.length; i++) {
            values[i] = i % 5;
        }
        byte[] encoded = encode(values, 4, true);

        ByteCursor cursor = new ByteCursor(encoded);
        PalettedContainer container = PalettedContainer.decodeBlockStates(cursor);

        assertEquals(4, container.bits());
        assertEquals(5, container.palette().length);
        for (int i = 0; i < values.length; i++) {
            assertEquals(values[i], container.valueAt(i), "entry " + i);
        }
    }

    @Test
    void rebuildKeepsEveryValue() {
        int[] values = new int[4096];
        for (int i = 0; i < values.length; i++) {
            values[i] = i % 7;
        }
        byte[] encoded = encode(values, 4, true);

        ByteCursor cursor = new ByteCursor(encoded);
        PalettedContainer container = PalettedContainer.decodeBlockStates(cursor);
        container.replaceValue(0, 999);

        PalettedContainer rebuilt = container.rebuild(PalettedContainer.MIN_BLOCK_STATE_BITS);
        assertEquals(999, rebuilt.valueAt(0));
        assertEquals(1, rebuilt.valueAt(1));

        byte[] reEncoded = rebuilt.encode();
        PalettedContainer decoded = PalettedContainer.decodeBlockStates(new ByteCursor(reEncoded));
        assertEquals(999, decoded.valueAt(0));
        for (int i = 1; i < values.length; i++) {
            assertEquals(values[i], decoded.valueAt(i), "entry " + i);
        }
    }

    @Test
    void directGlobalPaletteRoundTripsAndPromotesCleanly() {
        int[] values = new int[4096];
        for (int i = 0; i < values.length; i++) {
            // 300 distinct global block state IDs (> 256 -> forces 15-bit direct palette).
            values[i] = 100 + (i % 300);
        }
        byte[] encoded = encodeDirect(values, 15, true);

        PalettedContainer direct = PalettedContainer.decodeBlockStates(new ByteCursor(encoded), true);
        assertTrue(direct.isDirect());
        assertEquals(15, direct.bits());
        for (int i = 0; i < values.length; i++) {
            assertEquals(values[i], direct.valueAt(i));
        }

        direct.replaceValue(5, 1);
        PalettedContainer rebuilt = direct.rebuild(4, 15);
        assertTrue(rebuilt.isDirect());
        byte[] reEncoded = rebuilt.encode(true);
        PalettedContainer reDecoded = PalettedContainer.decodeBlockStates(new ByteCursor(reEncoded), true);
        assertEquals(1, reDecoded.valueAt(5));
        assertEquals(values[42], reDecoded.valueAt(42));
    }

    @Test
    void promotes8BitIndirectToDirectWhenExceeding256UniqueStates() {
        int[] values = new int[4096];
        for (int i = 0; i < values.length; i++) {
            values[i] = 500 + (i % 256);
        }
        byte[] encoded = encode(values, 8, false);

        PalettedContainer indirect = PalettedContainer.decodeBlockStates(new ByteCursor(encoded), false);
        assertFalse(indirect.isDirect());

        // Adding a 257th unique ID must promote cleanly to direct global palette.
        indirect.replaceValue(0, 9999);
        PalettedContainer rebuilt = indirect.rebuild(4, 15);
        assertTrue(rebuilt.isDirect());
        assertEquals(15, rebuilt.bits());

        byte[] wire = rebuilt.encode(false);
        PalettedContainer decoded = PalettedContainer.decodeBlockStates(new ByteCursor(wire), false);
        assertEquals(9999, decoded.valueAt(0));
        assertEquals(values[1], decoded.valueAt(1));
    }

    @Test
    void singleValueContainerRoundTripsBothWithAndWithoutLengthPrefix() {
        // Legacy (< 1.21.5): includes trailing VarInt(0).
        ByteCursor legacyCursor = new ByteCursor(new byte[16]);
        legacyCursor.writeUnsignedByte(0);
        legacyCursor.writeVarInt(42);
        legacyCursor.writeVarInt(0);
        byte[] legacy = new byte[legacyCursor.position()];
        System.arraycopy(legacyCursor.data(), 0, legacy, 0, legacy.length);

        PalettedContainer container = PalettedContainer.decodeBlockStates(new ByteCursor(legacy), true);
        assertEquals(0, container.bits());
        assertEquals(42, container.valueAt(0));
        assertEquals(42, container.valueAt(4095));
        assertArrayEquals(legacy, container.encode(true));

        // 1.21.5+: no trailing VarInt(0).
        byte[] modern = container.encode(false);
        assertEquals(2, modern.length);
        PalettedContainer modernDecoded = PalettedContainer.decodeBlockStates(new ByteCursor(modern), false);
        assertEquals(42, modernDecoded.valueAt(1234));
    }

    @Test
    void biomeContainerIsCopiedVerbatimIncludingDirectAndModern() {
        // Indirect biome (2 bits, prefixed).
        ByteCursor cursor = new ByteCursor(new byte[64]);
        cursor.writeUnsignedByte(2);
        cursor.writeVarInt(3);
        cursor.writeVarInt(1);
        cursor.writeVarInt(2);
        cursor.writeVarInt(3);
        cursor.writeVarInt(1);
        cursor.writeLong(0x0000000000000001L);
        byte[] encoded = new byte[cursor.position()];
        System.arraycopy(cursor.data(), 0, encoded, 0, encoded.length);

        ByteCursor readCursor = new ByteCursor(encoded);
        byte[] raw = PalettedContainer.readRawBiomes(readCursor, true);
        assertArrayEquals(encoded, raw);
        assertEquals(encoded.length, readCursor.position());

        // Direct biome (6 bits, 1.21.5+ fixed-size longs -> ceil(64 / 10) = 7 longs).
        ByteCursor directCursor = new ByteCursor(new byte[128]);
        directCursor.writeUnsignedByte(6);
        for (int i = 0; i < 7; i++) {
            directCursor.writeLong(0x1122334455667788L + i);
        }
        byte[] directEncoded = new byte[directCursor.position()];
        System.arraycopy(directCursor.data(), 0, directEncoded, 0, directEncoded.length);

        ByteCursor directRead = new ByteCursor(directEncoded);
        byte[] directRaw = PalettedContainer.readRawBiomes(directRead, false);
        assertArrayEquals(directEncoded, directRaw);
        assertEquals(directEncoded.length, directRead.position());
    }

    @Test
    void cursorGrowsWhenItIsNeededAndGuardsSkipBounds() {
        ByteCursor cursor = new ByteCursor(new byte[4]);
        for (int i = 0; i < 1000; i++) {
            cursor.writeVarInt(i);
        }
        assertTrue(cursor.position() > 4);
        assertTrue(cursor.data().length >= cursor.position());

        ByteCursor tiny = new ByteCursor(new byte[]{1, 2, 3});
        assertThrows(IllegalStateException.class, () -> tiny.skipBytes(10));
        assertThrows(IllegalStateException.class, () -> tiny.skipBytes(-1));
    }

    @Test
    void aTooLargePaletteIsRejected() {
        byte[] encoded = new byte[]{
                9,
                2,
                1,
                2,
                0
        };
        ByteCursor cursor = new ByteCursor(encoded);
        assertThrows(IllegalStateException.class,
                () -> PalettedContainer.decodeBlockStates(cursor),
                "A truncated or oversized container has to be rejected");
    }

    @Test
    void anInvalidPaletteSizeIsRejected() {
        byte[] encoded = new byte[]{
                2,
                5,
                1,
                2,
                0
        };
        ByteCursor cursor = new ByteCursor(encoded);
        assertThrows(IllegalStateException.class,
                () -> PalettedContainer.decodeBlockStates(cursor),
                "A palette size that does not fit into the bits has to be rejected");
    }

    @Test
    void aTruncatedContainerIsRejected() {
        byte[] encoded = new byte[]{
                2,
                4,
                1,
                2
        };
        ByteCursor cursor = new ByteCursor(encoded);
        assertThrows(IllegalStateException.class,
                () -> PalettedContainer.decodeBlockStates(cursor),
                "A truncated container has to be rejected");
    }

    @Test
    void bitmaskAndZeroCopyEncodeIntoWorkCleanly() {
        ByteCursor legacy = new ByteCursor(new byte[16]);
        legacy.writeUnsignedByte(0);
        legacy.writeVarInt(7);
        legacy.writeVarInt(0);
        byte[] singleBytes = java.util.Arrays.copyOf(legacy.data(), legacy.position());

        PalettedContainer single = PalettedContainer.decodeBlockStates(new ByteCursor(singleBytes), true);
        long[] mask = new long[]{1L << 7};
        assertTrue(single.containsAny(mask));
        assertFalse(single.containsAny(new long[]{1L << 8}));

        PalettedContainer mutable = single.ensureMutable();
        mutable.replaceValue(100, 9);
        assertEquals(9, mutable.valueAt(100));
        assertEquals(7, mutable.valueAt(101));

        PalettedContainer rebuilt = mutable.rebuild(4, 15);
        ByteCursor target = new ByteCursor(new byte[4096]);
        rebuilt.encodeInto(target, false);
        byte[] written = java.util.Arrays.copyOf(target.data(), target.position());
        PalettedContainer decoded = PalettedContainer.decodeBlockStates(new ByteCursor(written), false);
        assertEquals(9, decoded.valueAt(100));
        assertEquals(7, decoded.valueAt(101));
    }
}