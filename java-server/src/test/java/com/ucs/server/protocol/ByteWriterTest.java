package com.ucs.server.protocol;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ByteWriterTest {

    @Test
    void writesPrimitivesBigEndian() {
        ByteWriter writer = new ByteWriter(1);

        writer.writeByte(0x1FF);                 // low 8 bits -> FF
        writer.writeBoolean(true);               // 01
        writer.writeBoolean(false);              // 00
        writer.writeUShort(0xABCD);              // AB CD
        writer.writeInt24(0x123456);             // 12 34 56
        writer.writeInt(0x01020304);             // 01 02 03 04
        writer.writeInt(0x01020304, 1);          // 02 03 04
        writer.writeInt(0x01020304, 2);          // 03 04
        writer.writeUInt(0xFEDCBA98L);           // FE DC BA 98
        writer.writeLong(0x0102030405060708L);   // 01 02 03 04 05 06 07 08
        writer.writeLong(0x0102030405060708L, 4); // 05 06 07 08
        writer.writeIntLE(0x01020304);           // 04 03 02 01

        byte[] expected = HexFormat.of().parseHex(
                "FF"
                        + "01"
                        + "00"
                        + "ABCD"
                        + "123456"
                        + "01020304"
                        + "020304"
                        + "0304"
                        + "FEDCBA98"
                        + "0102030405060708"
                        + "05060708"
                        + "04030201");

        assertArrayEquals(expected, writer.toByteArray());
        assertEquals(expected.length, writer.size());
    }

    @Test
    void writesStringsAndByteArraysWithLengthPrefixes() {
        String unicode = "Привет, деревня!";
        byte[] unicodeBytes = unicode.getBytes(StandardCharsets.UTF_8);

        ByteWriter writer = new ByteWriter();
        writer.writeString(null);
        writer.writeString("");
        writer.writeString(unicode);
        writer.writeByteArray(null);
        writer.writeByteArray(new byte[0]);
        writer.writeByteArray(new byte[]{1, 2, 3});
        writer.writeBytes(new byte[]{0x7F, (byte) 0x80});

        byte[] actual = writer.toByteArray();
        ByteReader reader = new ByteReader(actual);

        assertEquals(null, reader.readString());
        assertEquals("", reader.readString());
        assertEquals(unicode, reader.readString());
        assertArrayEquals(null, reader.readByteArray());
        assertArrayEquals(new byte[0], reader.readByteArray());
        assertArrayEquals(new byte[]{1, 2, 3}, reader.readByteArray());
        assertArrayEquals(new byte[]{0x7F, (byte) 0x80}, reader.readBytes(2));
        assertTrue(reader.endOfStream());

        // Explicit prefix checks for the null and Unicode values.
        byte[] nullPrefix = HexFormat.of().parseHex("FFFFFFFF");
        assertArrayEquals(nullPrefix, new ByteWriter().writeString(null).toByteArray());

        byte[] unicodePrefix = new ByteWriter().writeString(unicode).toByteArray();
        int encodedLength = ((unicodePrefix[0] & 0xFF) << 24)
                | ((unicodePrefix[1] & 0xFF) << 16)
                | ((unicodePrefix[2] & 0xFF) << 8)
                | (unicodePrefix[3] & 0xFF);
        assertEquals(unicodeBytes.length, encodedLength);
        assertEquals(4 + unicodeBytes.length, unicodePrefix.length);
    }

    @Test
    void compressedBlockMatchesCSharpLayout() throws Exception {
        String value = "{\"village\":\"test\",\"items\":[1,2,3,4,5,6,7,8,9,0],\"note\":\"repeat-repeat-repeat\"}";

        byte[] encoded = new ByteWriter().writeCompressed(value).toByteArray();
        ByteReader reader = new ByteReader(encoded);

        assertTrue(reader.readBoolean(), "leading boolean must be true");
        int blockLength = reader.readInt();
        assertTrue(blockLength > 4, "compressed block must include payload");
        byte[] lengthLe = reader.readBytes(4);
        int uncompressedLength = (lengthLe[0] & 0xFF)
                | ((lengthLe[1] & 0xFF) << 8)
                | ((lengthLe[2] & 0xFF) << 16)
                | ((lengthLe[3] & 0xFF) << 24);
        byte[] compressed = reader.readBytes(blockLength - 4);

        assertTrue(reader.endOfStream());
        // C# writes string.Length (UTF-16 code units) in little-endian.
        assertEquals(value.length(), uncompressedLength);
        assertEquals(value.getBytes(StandardCharsets.UTF_8).length, uncompressedLength);
        assertEquals(value, new String(inflate(compressed), StandardCharsets.UTF_8));
        assertTrue(blockLength == compressed.length + 4);
    }

    @Test
    void compressedBlockWithoutLeadingBooleanOnlyOmitsThatByte() {
        String value = "{\"event\":[]}";

        byte[] withBoolean = new ByteWriter().writeCompressed(value).toByteArray();
        byte[] withoutBoolean = new ByteWriter().writeCompressed(value, false).toByteArray();

        assertArrayEquals(java.util.Arrays.copyOfRange(withBoolean, 1, withBoolean.length), withoutBoolean);
        assertFalse(withoutBoolean.length == 0);
    }

    @Test
    void compressedBlockPreservesCSharpUnicodeLengthQuirk() throws Exception {
        String unicode = "Привет";
        byte[] encoded = new ByteWriter().writeCompressed(unicode).toByteArray();
        ByteReader reader = new ByteReader(encoded);

        assertTrue(reader.readBoolean());
        int blockLength = reader.readInt();
        byte[] lengthLe = reader.readBytes(4);
        int uncompressedLength = (lengthLe[0] & 0xFF)
                | ((lengthLe[1] & 0xFF) << 8)
                | ((lengthLe[2] & 0xFF) << 16)
                | ((lengthLe[3] & 0xFF) << 24);
        byte[] compressed = reader.readBytes(blockLength - 4);

        // C# string.Length counts UTF-16 code units: 6, while UTF-8 occupies 12 bytes.
        assertEquals(6, unicode.length());
        assertEquals(6, uncompressedLength);
        assertEquals(12, unicode.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(unicode, new String(inflate(compressed), StandardCharsets.UTF_8));
    }

    @Test
    void growsBufferAndKeepsAllBytes() {
        ByteWriter writer = new ByteWriter(4);
        for (int i = 0; i < 10_000; i++) {
            writer.writeByte(i);
        }

        byte[] result = writer.toByteArray();
        assertEquals(10_000, result.length);
        for (int i = 0; i < result.length; i++) {
            assertEquals((byte) i, result[i]);
        }
    }

    private static byte[] inflate(byte[] compressed) throws Exception {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] chunk = new byte[256];
            while (!inflater.finished()) {
                int count = inflater.inflate(chunk);
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                output.write(chunk, 0, count);
            }
            return output.toByteArray();
        } finally {
            inflater.end();
        }
    }
}
