package com.ucs.server.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameCodecTest {

    @Test
    void encodesAndDecodesSingleFrameWithExactSevenByteHeader() {
        Frame input = new Frame(0x1234, 0x0001, new byte[]{0x0A, 0x0B, 0x0C, 0x0D, 0x0E});

        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(), new FrameEncoder());
        try {
            assertTrue(channel.writeOutbound(input));
            ByteBuf outbound = channel.readOutbound();
            assertNotNull(outbound);

            byte[] wire = new byte[outbound.readableBytes()];
            outbound.readBytes(wire);
            outbound.release();

            // messageId=0x1234, length=5 encoded in 3 bytes, version=0x0001, payload.
            assertArrayEquals(HexFormat.of().parseHex("123400000500010A0B0C0D0E"), wire);

            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(wire)));
            Frame decoded = channel.readInbound();
            assertNotNull(decoded);
            assertEquals(0x1234, decoded.messageId());
            assertEquals(0x0001, decoded.version());
            assertArrayEquals(new byte[]{0x0A, 0x0B, 0x0C, 0x0D, 0x0E}, decoded.payload());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void decodesCoalescedFramesWrittenInOneBuffer() {
        byte[] payloadA = new byte[]{1, 2, 3};
        byte[] payloadB = new byte[0];
        byte[] payloadC = new byte[300];
        for (int i = 0; i < payloadC.length; i++) {
            payloadC[i] = (byte) (i * 7);
        }

        Frame frameA = new Frame(10100, 0, payloadA);
        Frame frameB = new Frame(10101, 7, payloadB);
        Frame frameC = new Frame(65535, 65535, payloadC);

        byte[] wire = concat(encode(frameA), encode(frameB), encode(frameC));
        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder());
        try {
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(wire)));

            Frame decodedA = channel.readInbound();
            Frame decodedB = channel.readInbound();
            Frame decodedC = channel.readInbound();
            assertNull(channel.readInbound());

            assertFrameEquals(frameA, decodedA);
            assertFrameEquals(frameB, decodedB);
            assertFrameEquals(frameC, decodedC);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void decodesFrameFedOneByteAtATime() {
        byte[] payload = new byte[256];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (255 - i);
        }
        Frame expected = new Frame(24101, 3, payload);
        byte[] wire = encode(expected);

        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder());
        try {
            Frame decoded = null;
            for (int i = 0; i < wire.length; i++) {
                channel.writeInbound(Unpooled.wrappedBuffer(new byte[]{wire[i]}));
                Frame value = channel.readInbound();

                if (i < wire.length - 1) {
                    assertNull(value, "frame must not be emitted before all " + wire.length + " bytes arrive");
                } else {
                    assertNotNull(value, "frame must be emitted on the final byte");
                    decoded = value;
                }
            }
            assertFrameEquals(expected, decoded);
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void retainsPartialHeaderAndPartialPayloadUntilRemainderArrives() {
        Frame first = new Frame(0x0102, 0x0304, new byte[]{9, 8, 7, 6, 5});
        Frame second = new Frame(0x0506, 0x0708, new byte[]{4, 3, 2});
        byte[] firstWire = encode(first);
        byte[] secondWire = encode(second);

        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder());
        try {
            // Four bytes: incomplete header.
            channel.writeInbound(Unpooled.wrappedBuffer(firstWire, 0, 4));
            assertNull(channel.readInbound());

            // Header complete, payload not complete.
            channel.writeInbound(Unpooled.wrappedBuffer(firstWire, 4, 7));
            assertNull(channel.readInbound());

            // Remaining payload of the first frame plus the first 3 bytes of the second header.
            byte[] chunk = concat(slice(firstWire, 11, firstWire.length), slice(secondWire, 0, 5));
            channel.writeInbound(Unpooled.wrappedBuffer(chunk));

            Frame decodedFirst = channel.readInbound();
            assertNotNull(decodedFirst);
            assertFrameEquals(first, decodedFirst);
            assertNull(channel.readInbound(), "second frame is still incomplete");

            // Finish the second frame.
            channel.writeInbound(Unpooled.wrappedBuffer(secondWire, 5, secondWire.length - 5));
            Frame decodedSecond = channel.readInbound();
            assertNotNull(decodedSecond);
            assertFrameEquals(second, decodedSecond);
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void supportsZeroLengthAndMaxUint16HeaderFields() {
        Frame zero = new Frame(0, 0xFFFF, new byte[0]);
        byte[] zeroWire = encode(zero);
        assertArrayEquals(HexFormat.of().parseHex("0000000000FFFF"), zeroWire);

        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder());
        try {
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(zeroWire)));
            assertFrameEquals(zero, channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void encodesThreeByteLengthFieldInBigEndian() {
        byte[] payload = new byte[0x010203];
        payload[0] = 0x11;
        payload[payload.length - 1] = 0x22;

        Frame frame = new Frame(0xABCD, 0x0001, payload);
        byte[] wire = encode(frame);

        assertEquals(7 + 0x010203, wire.length);
        assertEquals((byte) 0xAB, wire[0]);
        assertEquals((byte) 0xCD, wire[1]);
        assertEquals(0x01, wire[2] & 0xFF);
        assertEquals(0x02, wire[3] & 0xFF);
        assertEquals(0x03, wire[4] & 0xFF);
        assertEquals(0x00, wire[5] & 0xFF);
        assertEquals(0x01, wire[6] & 0xFF);
        assertEquals(0x11, wire[7] & 0xFF);
        assertEquals(0x22, wire[wire.length - 1] & 0xFF);

        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder());
        try {
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(wire)));
            Frame decoded = channel.readInbound();
            assertNotNull(decoded);
            assertEquals(0xABCD, decoded.messageId());
            assertEquals(0x0001, decoded.version());
            assertEquals(payload.length, decoded.payloadLength());
            assertArrayEquals(payload, decoded.payload());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void rejectsFrameWhoseDeclaredLengthExceedsConfiguredMaximum() {
        ByteBuf malicious = Unpooled.buffer()
                .writeShort(1)
                .writeMedium(9)     // payload length 9 > configured max 8
                .writeShort(0)
                .writeZero(9);
        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(8));
        try {
            assertThrows(TooLongFrameException.class, () -> channel.writeInbound(malicious));
            assertNull(channel.readInbound());
        } finally {
            // EmbeddedChannel owns the inbound buffer and releases it after the decoder failure.
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void frameIsImmutableAfterConstruction() {
        byte[] source = {1, 2, 3};
        Frame frame = new Frame(1, 2, source);
        source[0] = 99;
        assertArrayEquals(new byte[]{1, 2, 3}, frame.payload());

        byte[] exposed = frame.payload();
        exposed[0] = 88;
        assertArrayEquals(new byte[]{1, 2, 3}, frame.payload());
    }

    @Test
    void rejectsOutOfRangeHeaderValues() {
        assertThrows(IllegalArgumentException.class, () -> new Frame(-1, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(0x10000, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(0, -1, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(0, 0x10000, new byte[0]));
        assertThrows(NullPointerException.class, () -> new Frame(0, 0, null));
    }

    private static byte[] encode(Frame frame) {
        EmbeddedChannel encoderChannel = new EmbeddedChannel(new FrameEncoder());
        try {
            assertTrue(encoderChannel.writeOutbound(frame));
            ByteBuf outbound = encoderChannel.readOutbound();
            assertNotNull(outbound);
            byte[] wire = new byte[outbound.readableBytes()];
            outbound.readBytes(wire);
            outbound.release();
            assertNull(encoderChannel.readOutbound());
            return wire;
        } finally {
            encoderChannel.finishAndReleaseAll();
        }
    }

    private static void assertFrameEquals(Frame expected, Frame actual) {
        assertNotNull(actual);
        assertEquals(expected.messageId(), actual.messageId());
        assertEquals(expected.version(), actual.version());
        assertEquals(expected.payloadLength(), actual.payloadLength());
        assertArrayEquals(expected.payload(), actual.payload());
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            output.writeBytes(part);
        }
        return output.toByteArray();
    }

    private static byte[] slice(byte[] data, int from, int to) {
        byte[] result = new byte[to - from];
        System.arraycopy(data, from, result, 0, result.length);
        return result;
    }
}
