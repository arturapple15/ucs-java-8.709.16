package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

import java.util.List;

/** 24311 AllianceStreamMessage (full clan chat snapshot). */
public final class AllianceStreamMessage {

    public static final int ID = 24_311;
    public static final int MAX_ENTRIES = 150;

    private AllianceStreamMessage() {
    }

    public static byte[] encode(Clan clan, long nowSeconds) {
        List<Clan.ChatMessage> messages = clan.chatMessages();
        ByteWriter data = new ByteWriter(128 + messages.size() * 64);
        data.writeInt(0);
        int count = Math.min(MAX_ENTRIES, messages.size());
        data.writeInt(count);
        for (int i = 0; i < count; i++) {
            AllianceEncoding.writeStreamEntry(data, messages.get(i), nowSeconds);
        }
        return data.toByteArray();
    }
}
