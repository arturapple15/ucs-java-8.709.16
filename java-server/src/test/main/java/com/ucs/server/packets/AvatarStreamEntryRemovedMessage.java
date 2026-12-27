package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

/** 24418 AvatarStreamEntryRemoved: {@code int64 entryId} of the deleted stream entry. */
public final class AvatarStreamEntryRemovedMessage {

    public static final int ID = 24_418;

    private AvatarStreamEntryRemovedMessage() {
    }

    public static byte[] encode(long entryId) {
        return new ByteWriter(8).writeLong(entryId).toByteArray();
    }
}
