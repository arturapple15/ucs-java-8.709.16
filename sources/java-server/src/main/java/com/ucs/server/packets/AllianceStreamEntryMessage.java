package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

/** 24312 AllianceStreamEntryMessage. */
public final class AllianceStreamEntryMessage {

    public static final int ID = 24_312;

    private AllianceStreamEntryMessage() {
    }

    public static byte[] encode(Clan.ChatMessage message, long nowSeconds) {
        ByteWriter data = new ByteWriter(160);
        AllianceEncoding.writeStreamEntry(data, message, nowSeconds);
        return data.toByteArray();
    }
}
