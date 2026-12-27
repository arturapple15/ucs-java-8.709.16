package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

/**
 * 24111 AvatarNameChangeOkMessage, ported from {@code Server/AvatarNameChangeOkMessage.cs}:
 * {@code int32 3, string AvatarName, int32 1, int32 -1}.
 */
public final class AvatarNameChangeOkMessage {

    public static final int ID = 24111;

    private AvatarNameChangeOkMessage() {
    }

    public static byte[] encode(String avatarName) {
        return new ByteWriter(64)
                .writeInt(3)
                .writeString(avatarName)
                .writeInt(1)
                .writeInt(-1)
                .toByteArray();
    }
}
