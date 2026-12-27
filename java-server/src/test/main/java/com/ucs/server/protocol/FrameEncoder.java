package com.ucs.server.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;

/**
 * Netty outbound encoder for {@link Frame}. Always writes the full 7-byte header followed
 * by the payload; Netty guarantees that consecutive writes on one channel are not interleaved.
 */
public final class FrameEncoder extends MessageToByteEncoder<Frame> {

    @Override
    protected void encode(ChannelHandlerContext ctx, Frame frame, ByteBuf out) {
        byte[] payload = frame.payload();
        if (payload.length > Frame.MAX_PAYLOAD_LENGTH) {
            throw new IllegalArgumentException("Frame payload is too large: " + payload.length + " bytes");
        }

        out.writeShort(frame.messageId());
        out.writeMedium(payload.length);
        out.writeShort(frame.version());
        out.writeBytes(payload);
    }
}
