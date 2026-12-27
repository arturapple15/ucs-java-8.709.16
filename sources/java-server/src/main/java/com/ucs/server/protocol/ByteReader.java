package com.ucs.server.protocol;

import java.nio.BufferUnderflowException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Big-endian protocol reader, ported from {@code Helpers/Binary/Reader.cs}.
 *
 * <p>All fixed-width integers, string/array length prefixes and booleans use the original
 * layout. Methods returning unsigned values widen them to the next Java signed type
 * ({@code int} for uint16/uint24, {@code long} for uint32).</p>
 */
public final class ByteReader {

    private final byte[] buffer;
    private final int start;
    private final int limit;
    private int index;

    public ByteReader(byte[] data) {
        this(data, 0, data.length);
    }

    public ByteReader(byte[] data, int offset, int length) {
        Objects.requireNonNull(data, "data");
        com.ucs.server.util.Compat.checkFromIndexSize(offset, length, data.length);
        this.buffer = data;
        this.start = offset;
        this.index = offset;
        this.limit = offset + length;
    }

    /** Number of consumed bytes relative to the start of the reader's slice. */
    public int position() {
        return index - start;
    }

    public int remaining() {
        return limit - index;
    }

    public boolean endOfStream() {
        return index == limit;
    }

    /** Skips {@code count} bytes and returns this reader. */
    public ByteReader skip(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be non-negative, got " + count);
        }
        require(count);
        index += count;
        return this;
    }

    /**
     * Reads one unsigned byte (0..255), mirroring C# {@code BinaryReader.ReadByte}.
     */
    public int readByte() {
        require(1);
        return buffer[index++] & 0xFF;
    }

    /** Alias for {@link #readByte()}; the returned value is always 0..255. */
    public int readUnsignedByte() {
        return readByte();
    }

    /** Reads a boolean; only 0 and 1 are accepted, any other value is a protocol error. */
    public boolean readBoolean() {
        int value = readByte();
        return switch (value) {
            case 0 -> false;
            case 1 -> true;
            default -> throw new ProtocolException("Invalid boolean value: " + value);
        };
    }

    /** Reads a signed 16-bit big-endian integer. */
    public short readInt16() {
        return (short) readUShort();
    }

    /** Reads an unsigned 16-bit big-endian integer (0..65535). */
    public int readUShort() {
        require(2);
        int value = ((buffer[index] & 0xFF) << 8) | (buffer[index + 1] & 0xFF);
        index += 2;
        return value;
    }

    /** Reads a signed 24-bit big-endian integer with sign extension. */
    public int readInt24() {
        int value = readUInt24();
        if ((value & 0x80_0000) != 0) {
            value |= 0xFF00_0000;
        }
        return value;
    }

    /** Reads an unsigned 24-bit big-endian integer (0..16777215). */
    public int readUInt24() {
        require(3);
        int value = ((buffer[index] & 0xFF) << 16)
                | ((buffer[index + 1] & 0xFF) << 8)
                | (buffer[index + 2] & 0xFF);
        index += 3;
        return value;
    }

    /** Reads a signed 32-bit big-endian integer. */
    public int readInt() {
        require(4);
        int value = ((buffer[index] & 0xFF) << 24)
                | ((buffer[index + 1] & 0xFF) << 16)
                | ((buffer[index + 2] & 0xFF) << 8)
                | (buffer[index + 3] & 0xFF);
        index += 4;
        return value;
    }

    /** Returns the next signed 32-bit big-endian integer without consuming it. */
    public int peekInt() {
        return peekIntAt(0);
    }

    /** Returns the signed 32-bit big-endian integer {@code offset} bytes ahead without consuming. */
    public int peekIntAt(int offset) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be non-negative, got " + offset);
        }
        require(offset + Integer.BYTES);
        int at = index + offset;
        return ((buffer[at] & 0xFF) << 24)
                | ((buffer[at + 1] & 0xFF) << 16)
                | ((buffer[at + 2] & 0xFF) << 8)
                | (buffer[at + 3] & 0xFF);
    }

    /** Reads an unsigned 32-bit big-endian integer as a non-negative long. */
    public long readUInt() {
        return Integer.toUnsignedLong(readInt());
    }

    /** Reads a signed 64-bit big-endian integer. */
    public long readLong() {
        require(8);
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (buffer[index++] & 0xFFL);
        }
        return value;
    }

    /**
     * Reads an unsigned 64-bit big-endian integer. Java has no unsigned long, so the bit
     * pattern is returned in a {@code long} (use {@link Long#compareUnsigned} for comparisons).
     */
    public long readULong() {
        return readLong();
    }

    /** Reads exactly {@code count} raw bytes. */
    public byte[] readBytes(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be non-negative, got " + count);
        }
        require(count);
        byte[] result = new byte[count];
        System.arraycopy(buffer, index, result, 0, count);
        index += count;
        return result;
    }

    /**
     * Reads {@code int32 BE length + bytes}. A length of {@code -1} means {@code null}.
     * Any other negative length is rejected; a length beyond the remaining buffer is underflow.
     */
    public byte[] readByteArray() {
        int length = readInt();
        if (length == -1) {
            return null;
        }
        if (length < -1) {
            throw new ProtocolException("Invalid byte-array length: " + length);
        }
        return readBytes(length);
    }

    /** Alias for {@link #readByteArray()}, matching C# {@code ReadArray()}. */
    public byte[] readArray() {
        return readByteArray();
    }

    /**
     * Reads {@code int32 BE UTF-8 byte length + UTF-8 bytes}. A length of {@code -1} means {@code null}.
     */
    public String readString() {
        byte[] bytes = readByteArray();
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    private void require(int count) {
        if (count > limit - index) {
            throw new BufferUnderflowException();
        }
    }
}
