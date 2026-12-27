package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

/**
 * 24715 GlobalChatLineMessage, ported from
 * {@code Packets/Messages/Server/GlobalChatLineMessage.cs}.
 *
 * <pre>
 *   string Message
 *   string PlayerName
 *   int32  PlayerLevel
 *   int32  LeagueId
 *   int64  HomeId
 *   int64  CurrentHomeId
 *   byte   1 + int64 AllianceId + string AllianceName + int32 AllianceIcon  // if HasAlliance
 *   byte   0                                                               // otherwise
 * </pre>
 */
public final class GlobalChatLineMessage {

    public static final int ID = 24_715;
    public static final int SERVER_LEAGUE_ID = 22;

    private GlobalChatLineMessage() {
    }

    public static byte[] encode(String message, String playerName, int playerLevel, int leagueId,
                                long homeId, long currentHomeId,
                                boolean hasAlliance, long allianceId, String allianceName,
                                int allianceIcon) {
        ByteWriter data = new ByteWriter(128);
        data.writeString(message);
        data.writeString(playerName);
        data.writeInt(playerLevel);
        data.writeInt(leagueId);
        data.writeLong(homeId);
        data.writeLong(currentHomeId);
        if (hasAlliance) {
            data.writeByte(1);
            data.writeLong(allianceId);
            data.writeString(allianceName);
            data.writeInt(allianceIcon);
        } else {
            data.writeByte(0);
        }
        return data.toByteArray();
    }

    /** Server/system reply line matching the C# GameOp default fields. */
    public static byte[] encodeServer(String message) {
        return encode(message, "Server", 1, SERVER_LEAGUE_ID, 1L, 1L, false, 0L, null, 0);
    }
}
