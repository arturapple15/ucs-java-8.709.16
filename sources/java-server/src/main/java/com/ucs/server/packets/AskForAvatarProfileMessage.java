package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;

/**
 * 14325 AskForAvatarProfileMessage, ported from
 * {@code Packets/Messages/Client/AskForAvatarProfileMessage.cs}:
 * {@code int64 AvatarId, bool HasCurrentHomeId, [int64 CurrentHomeId]}.
 */
public final class AskForAvatarProfileMessage {

    public static final int ID = 14325;

    private AskForAvatarProfileMessage() {
    }

    public record Decoded(long avatarId, boolean hasCurrentHomeId, long currentHomeId) {
    }

    public static Decoded decode(byte[] payload) {
        ByteReader reader = new ByteReader(payload);
        long avatarId = reader.readLong();
        boolean hasCurrentHomeId = false;
        long currentHomeId = 0;
        if (reader.remaining() > 0) {
            hasCurrentHomeId = reader.readByte() != 0;
            if (hasCurrentHomeId && reader.remaining() >= Long.BYTES) {
                currentHomeId = reader.readLong();
            }
        }
        return new Decoded(avatarId, hasCurrentHomeId, currentHomeId);
    }
}
