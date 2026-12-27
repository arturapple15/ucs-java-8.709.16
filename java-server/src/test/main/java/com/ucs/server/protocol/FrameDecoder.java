package com.ucs.server.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.TooLongFrameException;

import java.util.List;

/**
 * Netty inbound decoder for the 7-byte frame header:
 * {@code [messageId:u16][length:u24][version:u16][payload:length bytes]}.
 *
 * <p>{@link ByteToMessageDecoder} handles arbitrary TCP fragmentation and coalescing:
 * incomplete frames stay in the cumulation buffer, while every complete frame is emitted
 * as a {@link Frame} in stream order.</p>
 */
public final class FrameDecoder extends ByteToMessageDecoder {

    private final int maxPayloadLength;

    public FrameDecoder() {
        this(Frame.MAX_PAYLOAD_LENGTH);
    }

    public FrameDecoder(int maxPayloadLength) {
        if (maxPayloadLength < 0 || maxPayloadLength > Frame.MAX_PAYLOAD_LENGTH) {
            throw new IllegalArgumentException(
                    "maxPayloadLength must be in range 0.." + Frame.MAX_PAYLOAD_LENGTH + ", got " + maxPayloadLength);
        }
        this.maxPayloadLength = maxPayloadLength;
    }

    public int maxPayloadLength() {
        return maxPayloadLength;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (in.readableBytes() < Frame.HEADER_SIZE) {
            return;
        }

        int headerIndex = in.readerIndex();
        int messageId = in.getUnsignedShort(headerIndex);
        int payloadLength = in.getUnsignedMedium(headerIndex + 2);
        int version = in.getUnsignedShort(headerIndex + 5);

        if (payloadLength > maxPayloadLength) {
            // Discard the unread bytes so a subsequent decode call cannot spin on the same header.
            in.skipBytes(in.readableBytes());
            throw new TooLongFrameException(
                    "Frame payload length " + payloadLength + " exceeds maximum " + maxPayloadLength);
        }

        int frameLength = Frame.HEADER_SIZE + payloadLength;
        if (in.readableBytes() < frameLength) {
            return;
        }

        in.skipBytes(Frame.HEADER_SIZE);
        byte[] payload = new byte[payloadLength];
        in.readBytes(payload);
        out.add(new Frame(messageId, version, payload));
    }
}
