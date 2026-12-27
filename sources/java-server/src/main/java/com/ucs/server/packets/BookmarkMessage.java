package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

import java.util.Collection;

/**
 * 24340 BookmarkMessage. C# sends it right after OwnHomeData on login: count followed by one
 * int64 clan id per existing bookmarked clan. An empty list is {@code int32 0}.
 */
public final class BookmarkMessage {

    public static final int ID = 24340;

    private BookmarkMessage() {
    }

    public static byte[] encode(Collection<Long> clanIds) {
        int count = clanIds == null ? 0 : clanIds.size();
        ByteWriter data = new ByteWriter(4 + count * 8);
        data.writeInt(count);
        if (clanIds != null) {
            for (Long clanId : clanIds) {
                data.writeLong(clanId == null ? 0L : clanId);
            }
        }
        return data.toByteArray();
    }

    public static byte[] encodeEmpty() {
        return encode(com.ucs.server.util.Compat.listOf());
    }
}
