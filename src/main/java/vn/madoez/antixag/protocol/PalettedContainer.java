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

import java.util.Arrays;
import java.util.Set;

/**
 * A decoded paletted container mirroring
 * {@code net.minecraft.world.level.chunk.PalettedContainer}.
 *
 * <p>Supports all three wire representations:</p>
 * <ul>
 *   <li><b>Single-valued</b> ({@code bits == 0}): one global value for every entry.</li>
 *   <li><b>Indirect / local</b> ({@code 1 &lt;= bits &lt;= maxIndirectBits}): local palette
 *       mapping indices to global registry IDs.</li>
 *   <li><b>Direct / global</b> ({@code bits &gt; maxIndirectBits}): raw global registry IDs
 *       packed directly into storage longs with no local palette.</li>
 * </ul>
 *
 * <p>Also supports both Minecraft &lt; 1.21.5 (VarInt-prefixed long array) and
 * Minecraft 1.21.5+ / 26.x (fixed-size long array without length prefix).</p>
 */
public final class PalettedContainer {

    /** Number of entries of a block state container. */
    public static final int BLOCK_STATE_ENTRIES = 4096;

    /** Number of entries of a biome container. */
    public static final int BIOME_ENTRIES = 64;

    /** Minimum bits used by vanilla servers for indirect block state containers. */
    public static final int MIN_BLOCK_STATE_BITS = 4;

    /** Largest amount of bits an indirect block state palette may use. */
    public static final int MAX_PALETTE_BITS = 8;

    /** Largest amount of bits an indirect biome palette may use. */
    public static final int MAX_BIOME_PALETTE_BITS = 3;

    /** Maximum sensible bit width for direct containers. */
    public static final int MAX_DIRECT_BITS = 24;

    /** Default global bit width fallback when registry size is unavailable. */
    public static final int DEFAULT_GLOBAL_BITS = 15;

    private static final int[] EMPTY_INT_ARRAY = new int[0];

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private final int bits;
    private final boolean direct;
    private final int entryCount;
    private int[] palette;
    private final int[] entries;

    private PalettedContainer(int bits, boolean direct, int entryCount, int[] palette, int[] entries) {
        this.bits = bits;
        this.direct = direct;
        this.entryCount = entryCount;
        this.palette = palette;
        this.entries = entries;
    }

    /**
     * Decodes a block state container using the pre-1.21.5 prefixed format.
     */
    public static PalettedContainer decodeBlockStates(ByteCursor cursor) {
        return decode(cursor, BLOCK_STATE_ENTRIES, MAX_PALETTE_BITS, true);
    }

    /**
     * Decodes a block state container using the specified wire format.
     */
    public static PalettedContainer decodeBlockStates(ByteCursor cursor,
                                                      boolean hasLongArrayLengthPrefix) {
        return decode(cursor, BLOCK_STATE_ENTRIES, MAX_PALETTE_BITS, hasLongArrayLengthPrefix);
    }

    public static PalettedContainer decode(ByteCursor cursor, int entryCount) {
        return decode(cursor, entryCount, MAX_PALETTE_BITS, true);
    }

    public static PalettedContainer decode(ByteCursor cursor, int entryCount, int maxIndirectBits) {
        return decode(cursor, entryCount, maxIndirectBits, true);
    }

    /**
     * Decodes a paletted container.
     */
    public static PalettedContainer decode(ByteCursor cursor,
                                           int entryCount,
                                           int maxIndirectBits,
                                           boolean hasLongArrayLengthPrefix) {
        int bits = cursor.readUnsignedByte();

        if (bits == 0) {
            int value = cursor.readVarInt();
            if (hasLongArrayLengthPrefix) {
                int longCount = cursor.readVarInt();
                if (longCount > 0) {
                    cursor.skipBytes(longCount * 8);
                } else if (longCount < 0) {
                    throw new IllegalStateException("Invalid single-value long array length: " + longCount);
                }
            }
            return new PalettedContainer(0, false, entryCount, new int[]{value}, EMPTY_INT_ARRAY);
        }

        if (bits <= maxIndirectBits) {
            int paletteSize = cursor.readVarInt();
            if (paletteSize < 0 || paletteSize > (1 << bits)) {
                throw new IllegalStateException("Invalid palette size " + paletteSize
                        + " for " + bits + " bits");
            }
            int[] decodedPalette = new int[paletteSize];
            for (int i = 0; i < paletteSize; i++) {
                decodedPalette[i] = cursor.readVarInt();
            }
            int expectedLongs = requiredLongCount(entryCount, bits);
            int actualLongs = hasLongArrayLengthPrefix ? cursor.readVarInt() : expectedLongs;
            if (actualLongs < expectedLongs) {
                throw new IllegalStateException("Truncated storage: expected at least "
                        + expectedLongs + " longs but got " + actualLongs);
            }
            int[] decodedEntries = unpackFromCursor(cursor, actualLongs, entryCount, bits);
            return new PalettedContainer(bits, false, entryCount, decodedPalette, decodedEntries);
        }

        // Direct / global palette variant (no local palette array transmitted).
        if (bits > MAX_DIRECT_BITS) {
            throw new IllegalStateException("Unsupported amount of palette bits: " + bits
                    + ", at most " + MAX_DIRECT_BITS + " are allowed");
        }
        int expectedLongs = requiredLongCount(entryCount, bits);
        int actualLongs = hasLongArrayLengthPrefix ? cursor.readVarInt() : expectedLongs;
        if (actualLongs < expectedLongs) {
            throw new IllegalStateException("Truncated direct storage: expected at least "
                    + expectedLongs + " longs for " + bits + " bits but got " + actualLongs);
        }
        int[] decodedEntries = unpackFromCursor(cursor, actualLongs, entryCount, bits);
        return new PalettedContainer(bits, true, entryCount, EMPTY_INT_ARRAY, decodedEntries);
    }

    /**
     * Reads the raw bytes of a biome container without decoding it (pre-1.21.5).
     */
    public static byte[] readRawBiomes(ByteCursor cursor) {
        return readRawBiomes(cursor, true);
    }

    /**
     * Reads the raw bytes of a biome container without decoding it.
     * Supports single-value, indirect (1..3 bits), and direct (&gt;3 bits) biome containers.
     */
    public static byte[] readRawBiomes(ByteCursor cursor, boolean hasLongArrayLengthPrefix) {
        int start = cursor.position();
        skipRawBiomes(cursor, hasLongArrayLengthPrefix);
        int end = cursor.position();
        byte[] raw = new byte[end - start];
        System.arraycopy(cursor.data(), start, raw, 0, raw.length);
        return raw;
    }

    /**
     * Advances the cursor past a biome container without copying intermediate arrays.
     */
    public static void skipRawBiomes(ByteCursor cursor, boolean hasLongArrayLengthPrefix) {
        int bits = cursor.readUnsignedByte();
        if (bits == 0) {
            cursor.readVarInt();
            if (hasLongArrayLengthPrefix) {
                int longCount = cursor.readVarInt();
                if (longCount < 0) {
                    throw new IllegalStateException("Invalid biome long array length: " + longCount);
                }
                if (longCount > 0) {
                    cursor.skipBytes(longCount * 8);
                }
            }
        } else if (bits <= MAX_BIOME_PALETTE_BITS) {
            int paletteSize = cursor.readVarInt();
            if (paletteSize < 0 || paletteSize > (1 << bits)) {
                throw new IllegalStateException("Invalid biome palette size " + paletteSize
                        + " for " + bits + " bits");
            }
            for (int i = 0; i < paletteSize; i++) {
                cursor.readVarInt();
            }
            int longCount = hasLongArrayLengthPrefix
                    ? cursor.readVarInt()
                    : requiredLongCount(BIOME_ENTRIES, bits);
            if (longCount < 0) {
                throw new IllegalStateException("Invalid biome long array length: " + longCount);
            }
            cursor.skipBytes(longCount * 8);
        } else {
            if (bits > MAX_DIRECT_BITS) {
                throw new IllegalStateException("Unsupported biome palette bits: " + bits);
            }
            int longCount = hasLongArrayLengthPrefix
                    ? cursor.readVarInt()
                    : requiredLongCount(BIOME_ENTRIES, bits);
            if (longCount < 0) {
                throw new IllegalStateException("Invalid biome long array length: " + longCount);
            }
            cursor.skipBytes(longCount * 8);
        }
    }

    public static int requiredLongCount(int entryCount, int bits) {
        if (bits <= 0 || entryCount <= 0) {
            return 0;
        }
        int valuesPerLong = 64 / bits;
        return (entryCount + valuesPerLong - 1) / valuesPerLong;
    }

    /**
     * Unpacks packed entries directly from the big-endian wire buffer without
     * allocating an intermediate {@code long[]} array per container.
     */
    private static int[] unpackFromCursor(ByteCursor cursor, int longCount, int entryCount, int bits) {
        if (longCount < 0) {
            throw new IllegalStateException("Invalid length of a long array: " + longCount);
        }
        long byteCount = (long) longCount * 8L;
        if (byteCount > cursor.remaining()) {
            throw new IllegalStateException("Tried to read " + byteCount
                    + " bytes at position " + cursor.position() + " but only "
                    + cursor.remaining() + " are left");
        }
        int[] result = new int[entryCount];
        if (bits <= 0 || longCount == 0) {
            cursor.skipBytes(longCount * 8);
            return result;
        }
        long mask = (1L << bits) - 1L;
        int valuesPerLong = 64 / bits;
        int idx = 0;
        int l = 0;
        while (l < longCount && idx < entryCount) {
            long word = cursor.readLong();
            int inThisWord = Math.min(valuesPerLong, entryCount - idx);
            for (int sub = 0; sub < inThisWord; sub++) {
                result[idx++] = (int) (word & mask);
                word >>>= bits;
            }
            l++;
        }
        if (l < longCount) {
            cursor.skipBytes((longCount - l) * 8);
        }
        return result;
    }

    public int bits() {
        return bits;
    }

    public boolean isDirect() {
        return direct;
    }

    public int entryCount() {
        return entryCount;
    }

    public int[] palette() {
        return palette;
    }

    public int[] entries() {
        if (bits == 0 && entries.length == 0) {
            return new int[entryCount];
        }
        return entries;
    }

    /**
     * Fast Zero-GC check against a dense block state bitmask.
     */
    public boolean containsAny(long[] targetMask) {
        if (targetMask == null || targetMask.length == 0) {
            return false;
        }
        if (!direct) {
            for (int id : palette) {
                if (BlockStateRegistry.matchesMask(targetMask, id)) {
                    return true;
                }
            }
            return false;
        }
        for (int id : entries) {
            if (BlockStateRegistry.matchesMask(targetMask, id)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Fast check whether the container might hold any natural host rock for
     * Engine Mode 2 fake ores.
     */
    public boolean containsAnyHost(BlockStateRegistry registry) {
        if (direct) {
            return true;
        }
        for (int id : palette) {
            if (registry.isHostId(id)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks quickly whether any entry in this container matches one of the
     * given global block state IDs.
     */
    public boolean containsAny(Set<Integer> targetIds) {
        if (targetIds == null || targetIds.isEmpty()) {
            return false;
        }
        if (!direct) {
            for (int id : palette) {
                if (targetIds.contains(id)) {
                    return true;
                }
            }
            return false;
        }
        for (int id : entries) {
            if (targetIds.contains(id)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the global block state id stored at the given position.
     */
    public int valueAt(int index) {
        if (bits == 0) {
            return palette.length > 0 ? palette[0] : -1;
        }
        int entry = entries[index];
        if (direct) {
            return entry;
        }
        if (entry < 0 || entry >= palette.length) {
            return -1;
        }
        return palette[entry];
    }

    /**
     * Replaces the block state at the given position with a new global id.
     */
    public void replaceValue(int index, int value) {
        if (direct) {
            entries[index] = value;
            return;
        }
        if (bits == 0 && entries.length == 0) {
            throw new IllegalStateException("Cannot mutate unexpanded single-value container directly");
        }
        int paletteIndex = indexOf(value);
        if (paletteIndex < 0) {
            paletteIndex = palette.length;
            palette = Arrays.copyOf(palette, palette.length + 1);
            palette[paletteIndex] = value;
        }
        entries[index] = paletteIndex;
    }

    /**
     * Expands a single-value container into mutable storage if a decoy ore needs
     * to be inserted into an otherwise uniform host section.
     */
    public PalettedContainer ensureMutable() {
        if (bits != 0 || entries.length == entryCount) {
            return this;
        }
        return new PalettedContainer(MIN_BLOCK_STATE_BITS, false, entryCount,
                Arrays.copyOf(palette, palette.length), new int[entryCount]);
    }

    private int indexOf(int value) {
        for (int i = 0; i < palette.length; i++) {
            if (palette[i] == value) {
                return i;
            }
        }
        return -1;
    }

    public PalettedContainer rebuild(int minBits) {
        return rebuild(minBits, Math.max(DEFAULT_GLOBAL_BITS, direct ? bits : 0));
    }

    /**
     * Rebuilds the container into the most compact valid variant (single-value,
     * indirect local, or direct global when more than 256 unique states exist).
     */
    public PalettedContainer rebuild(int minBits, int globalBits) {
        int count = entryCount;
        if (bits == 0) {
            int only = palette.length > 0 ? palette[0] : 0;
            return new PalettedContainer(0, false, count, new int[]{only}, EMPTY_INT_ARRAY);
        }

        Scratch scratch = SCRATCH.get();
        IntIndexMap unique = scratch.indexMap;
        unique.reset();
        int[] newEntries = new int[count];

        if (!direct && palette.length <= 256) {
            // Fast palette remapping first when local palette is small (at most 256 entries).
            int[] remapped = scratch.paletteRemap;
            for (int p = 0; p < palette.length; p++) {
                remapped[p] = unique.putIfAbsent(palette[p]);
            }
            // Wait: compact away unused palette entries!
            unique.reset();
            int[] seen = scratch.paletteSeen;
            int stamp = ++scratch.stamp;
            for (int i = 0; i < count; i++) {
                int pe = entries[i];
                if (pe < 0 || pe >= palette.length) {
                    int val = valueAt(i);
                    newEntries[i] = unique.putIfAbsent(val);
                    continue;
                }
                if (seen[pe] != stamp) {
                    seen[pe] = stamp;
                    remapped[pe] = unique.putIfAbsent(palette[pe]);
                }
                newEntries[i] = remapped[pe];
            }
        } else {
            for (int i = 0; i < count; i++) {
                int val = valueAt(i);
                newEntries[i] = unique.putIfAbsent(val);
            }
        }

        if (unique.size() == 1) {
            int only = unique.valueAt(0);
            return new PalettedContainer(0, false, count, new int[]{only}, EMPTY_INT_ARRAY);
        }

        int neededBits = ceilLog2(unique.size());
        if (neededBits <= MAX_PALETTE_BITS) {
            int localBits = Math.max(minBits, neededBits);
            return new PalettedContainer(localBits, false, count, unique.toArray(), newEntries);
        }

        // More than 256 distinct block states -> store global IDs directly.
        int[] directValues = newEntries;
        int[] uniqueValues = unique.orderedValues;
        for (int i = 0; i < count; i++) {
            directValues[i] = uniqueValues[newEntries[i]];
        }
        int targetDirectBits = Math.max(MAX_PALETTE_BITS + 1,
                Math.max(globalBits, direct ? this.bits : 0));
        return new PalettedContainer(targetDirectBits, true, count, EMPTY_INT_ARRAY, directValues);
    }

    public byte[] encode() {
        return encode(true);
    }

    /**
     * Encodes the container into a newly allocated byte array.
     */
    public byte[] encode(boolean hasLongArrayLengthPrefix) {
        int estimatedSize = bits == 0 ? 16
                : 16 + (direct ? 0 : palette.length * 5) + requiredLongCount(entryCount, bits) * 8;
        ByteCursor cursor = new ByteCursor(new byte[estimatedSize]);
        encodeInto(cursor, hasLongArrayLengthPrefix);
        byte[] result = new byte[cursor.position()];
        System.arraycopy(cursor.data(), 0, result, 0, result.length);
        return result;
    }

    /**
     * Encodes the container directly into {@code cursor} without allocating
     * intermediate {@code long[]} or {@code byte[]} buffers.
     */
    public void encodeInto(ByteCursor cursor, boolean hasLongArrayLengthPrefix) {
        if (bits == 0) {
            cursor.writeUnsignedByte(0);
            cursor.writeVarInt(palette.length > 0 ? palette[0] : 0);
            if (hasLongArrayLengthPrefix) {
                cursor.writeVarInt(0);
            }
            return;
        }

        int valuesPerLong = 64 / bits;
        int longCount = (entryCount + valuesPerLong - 1) / valuesPerLong;
        long mask = (1L << bits) - 1L;

        cursor.writeUnsignedByte(bits);
        if (!direct) {
            cursor.writeVarInt(palette.length);
            for (int value : palette) {
                cursor.writeVarInt(value);
            }
        }
        if (hasLongArrayLengthPrefix) {
            cursor.writeVarInt(longCount);
        }

        int idx = 0;
        for (int l = 0; l < longCount; l++) {
            long word = 0L;
            int end = Math.min(idx + valuesPerLong, entryCount);
            int bitOffset = 0;
            while (idx < end) {
                word |= ((long) entries[idx++] & mask) << bitOffset;
                bitOffset += bits;
            }
            cursor.writeLong(word);
        }
    }

    public static int ceilLog2(int value) {
        if (value <= 1) {
            return 1;
        }
        return 32 - Integer.numberOfLeadingZeros(value - 1);
    }

    private static final class Scratch {
        final IntIndexMap indexMap = new IntIndexMap(512);
        final int[] paletteRemap = new int[512];
        final int[] paletteSeen = new int[512];
        int stamp;
    }

    /**
     * Open-addressed integer hash map assigning dense palette indices in O(1)
     * amortized time without boxing.
     */
    private static final class IntIndexMap {

        private int[] keys;
        private int[] indices;
        private int[] occupiedStamp;
        private int mask;
        private int[] orderedValues;
        private int size;
        private int mapStamp = 1;

        IntIndexMap(int expectedEntries) {
            int cap = 1024;
            while (cap < expectedEntries * 2) {
                cap <<= 1;
            }
            this.keys = new int[cap];
            this.indices = new int[cap];
            this.occupiedStamp = new int[cap];
            this.mask = cap - 1;
            this.orderedValues = new int[Math.max(256, expectedEntries)];
        }

        void reset() {
            size = 0;
            mapStamp++;
            if (mapStamp == 0) {
                Arrays.fill(occupiedStamp, 0);
                mapStamp = 1;
            }
        }

        int putIfAbsent(int key) {
            if ((size + 1) * 2 >= keys.length) {
                rehash();
            }
            int slot = mix(key) & mask;
            while (occupiedStamp[slot] == mapStamp) {
                if (keys[slot] == key) {
                    return indices[slot];
                }
                slot = (slot + 1) & mask;
            }
            int idx = size++;
            occupiedStamp[slot] = mapStamp;
            keys[slot] = key;
            indices[slot] = idx;
            if (idx == orderedValues.length) {
                orderedValues = Arrays.copyOf(orderedValues, orderedValues.length * 2);
            }
            orderedValues[idx] = key;
            return idx;
        }

        private void rehash() {
            int newCap = keys.length * 2;
            int[] oldKeys = keys;
            int[] oldIndices = indices;
            int[] oldStamp = occupiedStamp;
            int oldCurStamp = mapStamp;

            keys = new int[newCap];
            indices = new int[newCap];
            occupiedStamp = new int[newCap];
            mask = newCap - 1;
            mapStamp = 1;

            for (int i = 0; i < oldKeys.length; i++) {
                if (oldStamp[i] != oldCurStamp) {
                    continue;
                }
                int key = oldKeys[i];
                int slot = mix(key) & mask;
                while (occupiedStamp[slot] == 1) {
                    slot = (slot + 1) & mask;
                }
                occupiedStamp[slot] = 1;
                keys[slot] = key;
                indices[slot] = oldIndices[i];
            }
        }

        private static int mix(int x) {
            x ^= x >>> 16;
            x *= 0x7feb352d;
            x ^= x >>> 15;
            return x;
        }

        int size() {
            return size;
        }

        int valueAt(int index) {
            return orderedValues[index];
        }

        int[] toArray() {
            return Arrays.copyOf(orderedValues, size);
        }
    }
}