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

/**
 * A cursor over a byte array that reads and writes the primitive types of the
 * Minecraft network protocol.
 *
 * <p>All methods operate on the same underlying array. The cursor keeps track
 * of the current position, which makes it possible to decode a packet
 * section by section and re-encode it afterwards.</p>
 *
 * <p>The backing array grows automatically when a write would exceed its
 * capacity.</p>
 */
public final class ByteCursor {

    private byte[] data;
    private int position;

    public ByteCursor(byte[] data) {
        this(data, 0);
    }

    public ByteCursor(byte[] data, int position) {
        this.data = data == null ? new byte[0] : data;
        this.position = position;
    }

    public int position() {
        return position;
    }

    public void position(int position) {
        if (position < 0) {
            throw new IllegalArgumentException("Negative position: " + position);
        }
        this.position = position;
        ensureCapacity(0);
    }

    public int remaining() {
        return data.length - position;
    }

    public boolean hasRemaining() {
        return position < data.length;
    }

    public int readUnsignedByte() {
        require(1);
        return data[position++] & 0xFF;
    }

    public short readShort() {
        require(2);
        int value = ((data[position] & 0xFF) << 8) | (data[position + 1] & 0xFF);
        position += 2;
        return (short) value;
    }

    public long readLong() {
        require(8);
        long value = 0L;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (data[position++] & 0xFFL);
        }
        return value;
    }

    public byte[] data() {
        return data;
    }

    public int readVarInt() {
        int value = 0;
        int shift = 0;
        while (true) {
            if (shift >= 35) {
                throw new IllegalStateException("VarInt is too big");
            }
            require(1);
            int current = data[position++] & 0xFF;
            value |= (current & 0x7F) << shift;
            if ((current & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
    }

    /**
     * Reads a VarInt-length-prefixed array of longs (Minecraft &lt; 1.21.5).
     *
     * @return the decoded longs
     */
    public long[] readLongArray() {
        int count = readVarInt();
        return readFixedLongArray(count);
    }

    /**
     * Reads a fixed number of big-endian longs (Minecraft 1.21.5+).
     *
     * @param count number of longs to read
     * @return the decoded longs
     */
    public long[] readFixedLongArray(int count) {
        if (count < 0) {
            throw new IllegalStateException("Invalid length of a long array: " + count);
        }
        long byteCount = (long) count * 8L;
        if (byteCount > remaining()) {
            throw new IllegalStateException("Tried to read " + byteCount
                    + " bytes at position " + position + " but only "
                    + remaining() + " are left");
        }
        long[] result = new long[count];
        for (int i = 0; i < count; i++) {
            result[i] = readLong();
        }
        return result;
    }

    public void skipBytes(int count) {
        require(count);
        position += count;
    }

    public byte[] readBytes(int count) {
        require(count);
        byte[] result = new byte[count];
        System.arraycopy(data, position, result, 0, count);
        position += count;
        return result;
    }

    public void writeUnsignedByte(int value) {
        ensureCapacity(1);
        data[position++] = (byte) value;
    }

    public void writeShort(int value) {
        ensureCapacity(2);
        data[position++] = (byte) (value >>> 8);
        data[position++] = (byte) value;
    }

    public void writeLong(long value) {
        ensureCapacity(8);
        for (int i = 7; i >= 0; i--) {
            data[position++] = (byte) (value >>> (i * 8));
        }
    }

    public void writeVarInt(int value) {
        int remaining = value;
        while (true) {
            ensureCapacity(1);
            if ((remaining & ~0x7F) == 0) {
                data[position++] = (byte) remaining;
                return;
            }
            data[position++] = (byte) ((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
    }

    public void writeBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        writeBytes(bytes, 0, bytes.length);
    }

    public void writeBytes(byte[] bytes, int offset, int length) {
        if (bytes == null || length <= 0) {
            return;
        }
        ensureCapacity(length);
        System.arraycopy(bytes, offset, data, position, length);
        position += length;
    }

    public void ensureCapacity(int extra) {
        int required = position + extra;
        if (required <= data.length) {
            return;
        }
        int capacity = Math.max(64, data.length);
        while (capacity < required) {
            capacity *= 2;
        }
        byte[] grown = new byte[capacity];
        System.arraycopy(data, 0, grown, 0, Math.min(position, data.length));
        data = grown;
    }

    private void require(int count) {
        if (count < 0 || count > remaining()) {
            throw new IllegalStateException("Tried to read " + count
                    + " bytes at position " + position + " but only "
                    + remaining() + " are left");
        }
    }
}