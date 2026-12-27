package com.ucs.server.packets;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.NpcData;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.util.Objects;

/**
 * 24133 NpcDataMessage for goblin campaign battles, matching UCS
 * {@code Packets/Messages/Server/NpcDataMessage.cs} byte for byte.
 *
 * <pre>
 *   int32 0
 *   int32 LastTickSaved (unix seconds)
 *   ClientHome { Id = player.UserId, ShieldTime = player shield,
 *                ProtectionTime = player protection, TimeOut = 0,
 *                Village = raw NPC map JSON (assets/level/npc*.json with building ids) }
 *   ClientAvatar.Encode()  // attacking player's avatar (army, tutorial steps, NPC stars)
 *   int32 LevelId
 * </pre>
 */
public final class NpcDataMessage {

    public static final int ID = 24_133;
    public static final int NPC_LEVEL_ID_BASE = 17_000_000;

    private NpcDataMessage() {
    }

    public static byte[] encode(PlayerState player, int levelId, String npcVillageJson,
                                long lastTickSavedSeconds) {
        return encode(player, levelId, npcVillageJson, lastTickSavedSeconds, true);
    }

    /**
     * @param npcAvatarOverride when true (default) ClientHome.Id and the attacker ClientAvatar use
     *        the NPC level id/name; when false use the C# reference layout (attacker user id and
     *        attacker avatar as-is), controlled by {@code DisableNpcAvatarOverride}.
     */
    public static byte[] encode(PlayerState player, int levelId, String npcVillageJson,
                                long lastTickSavedSeconds, boolean npcAvatarOverride) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(npcVillageJson, "npcVillageJson");

        ByteWriter data = new ByteWriter(1024 + npcVillageJson.length() / 2);
        data.writeInt(0);
        data.writeInt(Math.toIntExact(lastTickSavedSeconds));
        NpcData npc = GameData.getDefault().npc(levelId - NPC_LEVEL_ID_BASE);
        String npcName = npc != null ? npc.name() : "Goblin";
        long homeId = npcAvatarOverride ? levelId : player.account().userId();
        data.writeBytes(ClientHome.encode(
                homeId,
                player.shieldTime(),
                player.protectionTime(),
                0,
                npcVillageJson));
        data.writeBytes(npcAvatarOverride
                ? ClientAvatarEncoder.encodeNpc(player, levelId, npcName)
                : ClientAvatarEncoder.encode(player));
        data.writeInt(levelId);
        return data.toByteArray();
    }
}
