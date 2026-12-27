package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

/**
 * 20106 FriendListUpdateMessage (also used by the C# reference for friend request sent).
 * Body matches C# {@code Clash_Friend_Request_Sent_Message}: {@code int64 friendId, byte status}
 * where 1 = added/accepted/sent and 0 = removed/canceled.
 */
public final class FriendListUpdateMessage {

    public static final int ID = 20_106;
    public static final int STATUS_REMOVED = 0;
    public static final int STATUS_ADDED = 1;

    private FriendListUpdateMessage() {
    }

    public static byte[] encode(long friendId, int status) {
        return new ByteWriter(16)
                .writeLong(friendId)
                .writeByte(status == 0 ? 0 : 1)
                .toByteArray();
    }

    public static byte[] encodeAdded(long friendId) {
        return encode(friendId, STATUS_ADDED);
    }

    public static byte[] encodeRemoved(long friendId) {
        return encode(friendId, STATUS_REMOVED);
    }
}
