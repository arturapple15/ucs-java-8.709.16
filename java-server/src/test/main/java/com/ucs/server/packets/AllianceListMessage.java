package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

import java.util.List;

/** 24310 AllianceListMessage (alliance search results). */
public final class AllianceListMessage {

    public static final int ID = 24_310;

    private AllianceListMessage() {
    }

    public static byte[] encode(String searchString, List<Clan> alliances) {
        List<Clan> list = alliances == null ? com.ucs.server.util.Compat.listOf() : alliances;
        ByteWriter data = new ByteWriter(128 + list.size() * 96);
        data.writeString(searchString == null ? "" : searchString);
        data.writeInt(list.size());
        for (Clan clan : list) {
            if (clan != null) {
                AllianceEncoding.writeFullEntry(data, clan);
            }
        }
        return data.toByteArray();
    }
}
