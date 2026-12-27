package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

/** 24318 AllianceStreamEntryRemovedMessage. */
public final class AllianceStreamEntryRemovedMessage {

    public static final int ID = 24_318;

    private AllianceStreamEntryRemovedMessage() {
    }

    public static byte[] encode(int messageId) {
        return new ByteWriter(12).writeInt(0).writeInt(messageId).toByteArray();
    }
}
