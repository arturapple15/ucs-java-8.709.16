package com.ucs.server.protocol;

import java.util.Objects;

/**
 * A complete protocol frame with the 7-byte header already parsed.
 *
 * <pre>
 *   bytes 0..1  messageId (uint16 BE)
 *   bytes 2..4  payload length (uint24 BE)
 *   bytes 5..6  version (uint16 BE)
 *   bytes 7..   payload
 * </pre>
 */
public record Frame(int messageId, int version, byte[] payload) {

    public static final int HEADER_SIZE = 7;
    public static final int MAX_MESSAGE_ID = 0xFFFF;
    public static final int MAX_PAYLOAD_LENGTH = 0xFF_FFFF;
    public static final int MAX_VERSION = 0xFFFF;

    public Frame {
        if (messageId < 0 || messageId > MAX_MESSAGE_ID) {
            throw new IllegalArgumentException("messageId must be in range 0..65535, got " + messageId);
        }
        if (version < 0 || version > MAX_VERSION) {
            throw new IllegalArgumentException("version must be in range 0..65535, got " + version);
        }
        Objects.requireNonNull(payload, "payload");
        if (payload.length > MAX_PAYLOAD_LENGTH) {
            throw new IllegalArgumentException("payload is too large: " + payload.length + " bytes");
        }
        // Defensive copy: Frames are immutable values passed between Netty handlers and tests.
        payload = payload.clone();
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    public int payloadLength() {
        return payload.length;
    }
}
