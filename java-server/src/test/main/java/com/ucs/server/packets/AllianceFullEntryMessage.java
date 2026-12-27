package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

/**
 * 24324 AllianceFullEntryMessage, sent on login for a clan member before AvatarStream /
 * OwnHomeData (C# {@code LoginMessage.LogUser} push order).
 */
public final class AllianceFullEntryMessage {

    public static final int ID = 24_324;

    private AllianceFullEntryMessage() {
    }

    public static byte[] encode(Clan clan) {
        ByteWriter data = new ByteWriter(256);
        data.writeString(clan.description());
        data.writeInt(0); // war state: 0 = not started
        data.writeInt(0); // unknown
        data.writeByte(0); // no war
        data.writeByte(0);
        data.writeInt(0);
        AllianceEncoding.writeFullEntry(data, clan);
        return data.toByteArray();
    }
}
