package com.ucs.server.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.Deflater;

/**
 * Big-endian protocol writer, ported from {@code Helpers/List/Writter.cs}.
 *
 * <p>Primitive integers, string lengths, array lengths and slot counts are big-endian.
 * The only little-endian field is the 4-byte uncompressed length inside {@link #writeCompressed(String)},
 * matching the original {@code AddCompressed} implementation.</p>
 */
public final class ByteWriter {

    private static final int DEFAULT_CAPACITY = 64;

    private byte[] buffer;
    private int size;

    public ByteWriter() {
        this(DEFAULT_CAPACITY);
    }

    public ByteWriter(int initialCapacity) {
        if (initialCapacity < 0) {
            throw new IllegalArgumentException("initialCapacity must be non-negative, got " + initialCapacity);
        }
        this.buffer = new byte[Math.max(initialCapacity, 1)];
    }

    /** Writes the low 8 bits of {@code value}, like C# {@code AddByte(int)}. */
    public ByteWriter writeByte(int value) {
        ensureCapacity(1);
        buffer[size++] = (byte) value;
        return this;
    }

    public ByteWriter writeBoolean(boolean value) {
        return writeByte(value ? 1 : 0);
    }

    /** Writes an unsigned 16-bit integer in big-endian order. */
    public ByteWriter writeUShort(int value) {
        if (value < 0 || value > 0xFFFF) {
            throw new IllegalArgumentException("uint16 value out of range: " + value);
        }
        ensureCapacity(2);
        buffer[size++] = (byte) (value >>> 8);
        buffer[size++] = (byte) value;
        return this;
    }

    /** Writes the low 24 bits of {@code value} in big-endian order. */
    public ByteWriter writeInt24(int value) {
        ensureCapacity(3);
        buffer[size++] = (byte) (value >>> 16);
        buffer[size++] = (byte) (value >>> 8);
        buffer[size++] = (byte) value;
        return this;
    }

    /** Writes a signed 32-bit integer in big-endian order. */
    public ByteWriter writeInt(int value) {
        ensureCapacity(4);
        buffer[size++] = (byte) (value >>> 24);
        buffer[size++] = (byte) (value >>> 16);
        buffer[size++] = (byte) (value >>> 8);
        buffer[size++] = (byte) value;
        return this;
    }

    /**
     * Writes a big-endian integer after dropping {@code skipBytes} most significant bytes,
     * matching C# {@code AddInt(value, skip)} (for example skip=1 writes the low 24 bits).
     */
    public ByteWriter writeInt(int value, int skipBytes) {
        if (skipBytes < 0 || skipBytes > 3) {
            throw new IllegalArgumentException("skipBytes must be in range 0..3, got " + skipBytes);
        }
        ensureCapacity(4 - skipBytes);
        for (int i = skipBytes; i < 4; i++) {
            buffer[size++] = (byte) (value >>> ((3 - i) * 8));
        }
        return this;
    }

    /** Writes an unsigned 32-bit integer in big-endian order. */
    public ByteWriter writeUInt(long value) {
        if (value < 0 || value > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("uint32 value out of range: " + value);
        }
        return writeInt((int) value);
    }

    /** Writes a signed 64-bit integer in big-endian order. */
    public ByteWriter writeLong(long value) {
        ensureCapacity(8);
        for (int shift = 56; shift >= 0; shift -= 8) {
            buffer[size++] = (byte) (value >>> shift);
        }
        return this;
    }

    /**
     * Writes a big-endian long after dropping {@code skipBytes} most significant bytes,
     * matching C# {@code AddLong(value, skip)}.
     */
    public ByteWriter writeLong(long value, int skipBytes) {
        if (skipBytes < 0 || skipBytes > 7) {
            throw new IllegalArgumentException("skipBytes must be in range 0..7, got " + skipBytes);
        }
        ensureCapacity(8 - skipBytes);
        for (int i = skipBytes; i < 8; i++) {
            buffer[size++] = (byte) (value >>> ((7 - i) * 8));
        }
        return this;
    }

    /** Writes a 32-bit integer in little-endian order (used by the compressed block header). */
    public ByteWriter writeIntLE(int value) {
        ensureCapacity(4);
        buffer[size++] = (byte) value;
        buffer[size++] = (byte) (value >>> 8);
        buffer[size++] = (byte) (value >>> 16);
        buffer[size++] = (byte) (value >>> 24);
        return this;
    }

    /** Writes raw bytes without a length prefix. */
    public ByteWriter writeBytes(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        return writeBytes(bytes, 0, bytes.length);
    }

    /** Writes a slice of raw bytes without a length prefix. */
    public ByteWriter writeBytes(byte[] bytes, int offset, int length) {
        Objects.requireNonNull(bytes, "bytes");
        com.ucs.server.util.Compat.checkFromIndexSize(offset, length, bytes.length);
        ensureCapacity(length);
        System.arraycopy(bytes, offset, buffer, size, length);
        size += length;
        return this;
    }

    /** Writes {@code int32 length + bytes}; {@code null} is encoded as length {@code -1}. */
    public ByteWriter writeByteArray(byte[] bytes) {
        if (bytes == null) {
            return writeInt(-1);
        }
        writeInt(bytes.length);
        return writeBytes(bytes);
    }

    /** Writes {@code int32 UTF-8 byte length + UTF-8 bytes}; {@code null} is encoded as {@code -1}. */
    public ByteWriter writeString(String value) {
        if (value == null) {
            return writeInt(-1);
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        writeInt(utf8.length);
        return writeBytes(utf8);
    }

    /**
     * Writes the compressed value in the same layout as C# {@code AddCompressed}:
     * <pre>
     *   bool          = true
     *   int32 BE      = compressed.length + 4
     *   uint32 LE     = value.length()  // UTF-16 code units, exactly like C# string.Length
     *   byte[]        = zlib stream of UTF-8 bytes (best compression)
     * </pre>
     */
    public ByteWriter writeCompressed(String value) {
        return writeCompressed(value, true);
    }

    /**
     * Same as {@link #writeCompressed(String)} but optionally omits the leading boolean.
     */
    public ByteWriter writeCompressed(String value, boolean addBoolean) {
        Objects.requireNonNull(value, "value");
        if (addBoolean) {
            writeBoolean(true);
        }

        byte[] compressed = zlibCompress(value.getBytes(StandardCharsets.UTF_8));
        writeInt(Math.addExact(compressed.length, 4));
        // C#: BitConverter.GetBytes(_Value.Length) on a little-endian machine.
        writeIntLE(value.length());
        writeBytes(compressed);
        return this;
    }

    public int size() {
        return size;
    }

    public byte[] toByteArray() {
        return Arrays.copyOf(buffer, size);
    }

    private void ensureCapacity(int additionalBytes) {
        if (additionalBytes < 0) {
            throw new IllegalArgumentException("additionalBytes must be non-negative");
        }
        long required = (long) size + additionalBytes;
        if (required > Integer.MAX_VALUE - 8) {
            throw new IllegalStateException("Packet is too large: " + required + " bytes");
        }
        if (required > buffer.length) {
            int grown = Math.max((int) required, buffer.length + (buffer.length >> 1));
            if (grown < required) {
                grown = (int) required;
            }
            buffer = Arrays.copyOf(buffer, grown);
        }
    }

    private static byte[] zlibCompress(byte[] input) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            deflater.setInput(input);
            deflater.finish();

            ByteArrayOutputStream output = new ByteArrayOutputStream(Math.max(32, input.length / 2));
            byte[] chunk = new byte[512];
            while (!deflater.finished()) {
                int written = deflater.deflate(chunk);
                if (written == 0 && deflater.needsInput()) {
                    break;
                }
                output.write(chunk, 0, written);
            }
            return output.toByteArray();
        } finally {
            deflater.end();
        }
    }
}
