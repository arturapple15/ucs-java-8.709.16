package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

import java.util.List;

/** 24304 JoinableAllianceListMessage. */
public final class JoinableAllianceListMessage {

    public static final int ID = 24_304;

    private JoinableAllianceListMessage() {
    }

    public static byte[] encode(List<Clan> alliances) {
        List<Clan> list = alliances == null ? com.ucs.server.util.Compat.listOf() : alliances;
        ByteWriter data = new ByteWriter(128 + list.size() * 96);
        data.writeInt(list.size());
        for (Clan clan : list) {
            if (clan != null) {
                AllianceEncoding.writeFullEntry(data, clan);
            }
        }
        return data.toByteArray();
    }
}
