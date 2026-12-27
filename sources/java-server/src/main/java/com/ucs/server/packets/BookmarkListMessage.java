package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

import java.util.List;

/**
 * 24341 BookmarksListMessage, sent in response to 14341 AskForBookmarkMessage: int32 count
 * followed by {@code Alliance.EncodeFullEntry()} for each bookmarked clan.
 */
public final class BookmarkListMessage {

    public static final int ID = 24341;

    private BookmarkListMessage() {
    }

    public static byte[] encode(List<Clan> clans) {
        int count = clans == null ? 0 : clans.size();
        ByteWriter data = new ByteWriter(8 + count * 128);
        data.writeInt(count);
        if (clans != null) {
            for (Clan clan : clans) {
                if (clan != null) {
                    AllianceEncoding.writeFullEntry(data, clan);
                }
            }
        }
        return data.toByteArray();
    }

    public static byte[] encodeEmpty() {
        return encode(com.ucs.server.util.Compat.listOf());
    }
}
