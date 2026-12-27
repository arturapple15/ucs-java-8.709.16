package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;

/** 14344 RemoveFromBookmarkMessage (int64 clanId) and its 24344 ack (byte 1). */
public final class RemoveFromBookmarkMessage {

    public static final int ID = 14344;
    public static final int RESPONSE_ID = 24344;

    private RemoveFromBookmarkMessage() {
    }

    public static long decodeClanId(byte[] plaintext) {
        return new ByteReader(plaintext).readLong();
    }

    public static byte[] encodeAck() {
        return new ByteWriter(2).writeByte(1).toByteArray();
    }
}
