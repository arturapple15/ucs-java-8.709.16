package com.ucs.server.packets;

import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.util.Objects;

/**
 * 24113 VisitedHomeDataMessage (visiting a clan member's village / friendly challenge visit).
 *
 * <pre>
 *   int32 -1
 *   int32 100
 *   ClientHome { Id = owner.UserId, Shield, Protection, TimeOut = 0, Village }
 *   ClientAvatar(owner)
 *   int32 0
 *   byte  1
 *   ClientAvatar(visitor)
 * </pre>
 */
public final class VisitedHomeDataMessage {

    public static final int ID = 24_113;

    private VisitedHomeDataMessage() {
    }

    public static byte[] encode(PlayerState owner, PlayerState visitor, String villageJson) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(visitor, "visitor");
        Objects.requireNonNull(villageJson, "villageJson");

        ByteWriter data = new ByteWriter(1024 + villageJson.length() / 2);
        data.writeInt(-1);
        data.writeInt(100);
        data.writeBytes(ClientHome.encode(
                owner.account().userId(),
                owner.shieldTime(),
                owner.protectionTime(),
                0,
                villageJson));
        data.writeBytes(ClientAvatarEncoder.encode(owner));
        data.writeInt(0);
        data.writeByte(1);
        data.writeBytes(ClientAvatarEncoder.encode(visitor));
        return data.toByteArray();
    }
}
