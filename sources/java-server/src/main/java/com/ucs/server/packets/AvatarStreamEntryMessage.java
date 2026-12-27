package com.ucs.server.packets;

import com.ucs.server.model.PlayerState;

/** 24412 AvatarStreamEntryMessage: a single avatar stream entry without leading count. */
public final class AvatarStreamEntryMessage {

    public static final int ID = 24_412;

    private AvatarStreamEntryMessage() {
    }

    public static byte[] encode(PlayerState.StreamEntry entry, long nowSeconds) {
        return AvatarStreamMessage.encodeEntry(entry, nowSeconds);
    }
}
