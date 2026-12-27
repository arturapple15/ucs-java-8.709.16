package com.ucs.server.packets;

import com.ucs.server.game.BattleSession.BattleTarget;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.util.Objects;

/**
 * 24107 EnemyHomeDataMessage, ported from
 * {@code Packets/Messages/Server/EnemyHomeDataMessage.cs}.
 *
 * <pre>
 *   int32 100          // search delay seconds
 *   int32 -1
 *   int32 owner LastTickSaved (unix seconds)
 *   ClientHome { Id = owner.UserId, Village = owner village, TimeOut = 0 }
 *   ClientAvatar.Encode()  // owner
 *   ClientAvatar.Encode()  // visitor (attacker)
 *   int32 3            // 3 = PvP
 *   int32 0
 *   byte  0
 * </pre>
 */
public final class EnemyHomeDataMessage {

    public static final int ID = 24_107;
    public static final int SEARCH_DELAY_SECONDS = 100;
    public static final int MODE_PVP = 3;

    private EnemyHomeDataMessage() {
    }

    public static byte[] encode(BattleTarget target, PlayerState visitor) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(visitor, "visitor");

        String villageJson = target.villageJson();
        ByteWriter data = new ByteWriter(1024 + villageJson.length() / 2);
        data.writeInt(SEARCH_DELAY_SECONDS);
        data.writeInt(-1);
        data.writeInt((int) target.lastTickSaved());
        data.writeBytes(ClientHome.encode(
                target.account().userId(),
                target.shieldTime(),
                target.protectionTime(),
                0,
                villageJson));
        data.writeBytes(ClientAvatarEncoder.encode(
                target.account(), target.units(), target.spells(),
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                target.heroUpgrades(), target.heroStates(), target.heroHealth()));
        data.writeBytes(ClientAvatarEncoder.encode(visitor));
        data.writeInt(MODE_PVP);
        data.writeInt(0);
        data.writeByte(0);
        return data.toByteArray();
    }
}
