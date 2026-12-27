package com.ucs.server.protocol;

import org.junit.jupiter.api.Test;

import java.nio.BufferUnderflowException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ByteReaderTest {

    @Test
    void readsAllNumericTypesAndAdvancesPosition() {
        byte[] data = new ByteWriter()
                .writeByte(0xFF)                   // unsigned byte
                .writeBoolean(false)
                .writeBoolean(true)
                .writeUShort(0xFFFF)               // int16 = -1 / uint16
                .writeUShort(0x8000)               // uint16 = 32768
                .writeInt24(0x800000)              // int24 = -8388608
                .writeInt24(0xFFFFFF)              // uint24 = 16777215
                .writeInt(Integer.MIN_VALUE)
                .writeUInt(0xFFFFFFFFL)
                .writeLong(0x0102030405060708L)
                .writeLong(-2L)
                .writeLong(-2L)
                .toByteArray();

        ByteReader reader = new ByteReader(data);
        assertEquals(0, reader.position());

        assertEquals(255, reader.readByte());
        assertEquals(1, reader.position());

        assertFalse(reader.readBoolean());
        assertTrue(reader.readBoolean());

        assertEquals(-1, reader.readInt16());
        assertEquals(0x8000, reader.readUShort());

        assertEquals(-8_388_608, reader.readInt24());
        assertEquals(0xFF_FFFF, reader.readUInt24());

        assertEquals(Integer.MIN_VALUE, reader.readInt());
        assertEquals(0xFFFF_FFFFL, reader.readUInt());

        assertEquals(0x0102030405060708L, reader.readLong());
        assertEquals(-2L, reader.readLong());
        assertEquals(-2L, reader.readULong());

        assertTrue(reader.endOfStream());
        assertEquals(0, reader.remaining());
        assertEquals(data.length, reader.position());
    }

    @Test
    void readsPositiveAndNegativeInt24Correctly() {
        byte[] data = HexFormat.of().parseHex("7FFFFF800000000000000001FFFFFF");
        ByteReader reader = new ByteReader(data);

        assertEquals(0x7F_FFFF, reader.readInt24());
        assertEquals(-8_388_608, reader.readInt24());
        assertEquals(0, reader.readInt24());
        assertEquals(1, reader.readInt24());
        assertEquals(0xFF_FFFF, reader.readUInt24());
        assertTrue(reader.endOfStream());
    }

    @Test
    void rejectsBooleanOtherThanZeroOrOne() {
        ByteReader reader = new ByteReader(new byte[]{2});
        assertThrows(ProtocolException.class, reader::readBoolean);

        ByteReader negative = new ByteReader(new byte[]{(byte) 0xFF});
        assertThrows(ProtocolException.class, negative::readBoolean);
    }

    @Test
    void readsLengthPrefixedStringsAndArrays() {
        String unicode = "Деревня №1";
        byte[] unicodeBytes = unicode.getBytes(StandardCharsets.UTF_8);

        byte[] data = new ByteWriter()
                .writeString(null)
                .writeString("")
                .writeString(unicode)
                .writeByteArray(null)
                .writeByteArray(new byte[0])
                .writeByteArray(new byte[]{0x10, 0x20, 0x30})
                .toByteArray();

        ByteReader reader = new ByteReader(data);

        assertNull(reader.readString());
        assertEquals("", reader.readString());
        assertEquals(unicode, reader.readString());
        assertNull(reader.readByteArray());
        assertArrayEquals(new byte[0], reader.readArray());
        assertArrayEquals(new byte[]{0x10, 0x20, 0x30}, reader.readByteArray());
        assertTrue(reader.endOfStream());

        // Raw UTF-8 payload was length-prefixed by byte count, not character count.
        byte[] prefix = new ByteWriter().writeString(unicode).toByteArray();
        assertEquals(unicodeBytes.length, new ByteReader(prefix).readInt());
    }

    @Test
    void handlesOffsetAndLengthSlice() {
        byte[] data = HexFormat.of().parseHex("00FF0102030405FF");
        ByteReader reader = new ByteReader(data, 1, 6);

        assertEquals(6, reader.remaining());
        assertEquals(0xFF, reader.readByte());
        assertEquals(0x0102, reader.readUShort());
        assertEquals(0x0304, reader.readUShort());
        assertEquals(0x05, reader.readByte());
        assertTrue(reader.endOfStream());
    }

    @Test
    void skipAndBoundsChecksWork() {
        ByteReader reader = new ByteReader(new byte[]{1, 2, 3, 4});
        assertEquals(4, reader.remaining());
        assertThrows(IllegalArgumentException.class, () -> reader.skip(-1));
        reader.skip(2);
        assertEquals(2, reader.position());
        assertEquals(2, reader.remaining());
        assertThrows(BufferUnderflowException.class, () -> reader.skip(3));
        assertEquals(2, reader.remaining());
        assertThrows(BufferUnderflowException.class, () -> reader.readBytes(3));
        assertEquals(2, reader.remaining());
        assertArrayEquals(new byte[]{3, 4}, reader.readBytes(2));
        assertTrue(reader.endOfStream());
    }

    @Test
    void rejectsMalformedOrTruncatedLengthPrefixedValues() {
        ByteReader negativeLength = new ByteReader(new ByteWriter().writeInt(-2).toByteArray());
        assertThrows(ProtocolException.class, negativeLength::readByteArray);

        ByteReader truncated = new ByteReader(new ByteWriter().writeInt(5).writeBytes(new byte[]{'a', 'b'}).toByteArray());
        assertThrows(BufferUnderflowException.class, truncated::readString);

        ByteReader truncatedNull = new ByteReader(new byte[]{0, 0, 0});
        assertThrows(BufferUnderflowException.class, truncatedNull::readInt);
    }
}
