package com.ucs.server.packets;

import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.util.Objects;

/**
 * 24334 AvatarProfileMessage, ported from
 * {@code Packets/Messages/Server/AvatarProfileMessage.cs}.
 *
 * <pre>
 *   ClientAvatar.Encode()                      // same avatar block as OwnHomeData
 *   AddCompressed(village JSON, addbool=false) // no leading boolean flag
 *   int32 donated (0)
 *   int32 received (0)
 *   int32 warCooldown (0)
 *   int32 unknown (0)
 *   byte  0
 * </pre>
 */
public final class AvatarProfileMessage {

    public static final int ID = 24334;

    private AvatarProfileMessage() {
    }

    public static byte[] encode(PlayerState target) {
        Objects.requireNonNull(target, "target");
        String villageJson = target.village().toJson();
        byte[] avatar = ClientAvatarEncoder.encode(target);
        boolean inClan = target.account().clanId() > 0;
        return new ByteWriter(avatar.length + villageJson.length() / 2 + 64)
                .writeBytes(avatar)
                .writeCompressed(villageJson, false)
                .writeInt(inClan ? target.account().clanDonated() : 0)
                .writeInt(inClan ? target.account().clanReceived() : 0)
                .writeInt(0) // war cooldown
                .writeInt(0) // unknown
                .writeByte(0) // unknown
                .toByteArray();
    }
}
