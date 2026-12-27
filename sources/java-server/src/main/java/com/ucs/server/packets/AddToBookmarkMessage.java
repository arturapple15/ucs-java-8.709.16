package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;

/** 14343 AddToBookmarkMessage (int64 clanId) and its 24343 ack (byte 1). */
public final class AddToBookmarkMessage {

    public static final int ID = 14343;
    public static final int RESPONSE_ID = 24343;

    private AddToBookmarkMessage() {
    }

    public static long decodeClanId(byte[] plaintext) {
        return new ByteReader(plaintext).readLong();
    }

    public static byte[] encodeAck() {
        return new ByteWriter(2).writeByte(1).toByteArray();
    }
}
