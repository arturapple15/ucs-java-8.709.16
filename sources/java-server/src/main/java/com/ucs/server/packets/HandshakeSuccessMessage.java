package com.ucs.server.packets;

import com.ucs.server.crypto.ServerKeys;
import com.ucs.server.protocol.ByteWriter;

/**
 * 20100 HandshakeSuccess, ported from {@code Server/HandshakeSuccess.cs}.
 * Payload: {@code int32(24)} followed by the 24-byte zero {@code NonceKey}.
 */
public final class HandshakeSuccessMessage {

    public static final int ID = 20100;

    private HandshakeSuccessMessage() {
    }

    public static byte[] encode() {
        return new ByteWriter(32)
                .writeInt(ServerKeys.NONCE_KEY_BYTES)
                .writeBytes(ServerKeys.nonceKey())
                .toByteArray();
    }
}
