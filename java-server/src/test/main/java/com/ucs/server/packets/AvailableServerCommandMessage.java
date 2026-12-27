package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

/**
 * 24111 AvailableServerCommandMessage wrapper ({@code int32 commandId + command data}).
 * Command ids and layouts follow {@code Packets/Commands/Server/*Command.cs}.
 */
public final class AvailableServerCommandMessage {

    public static final int ID = 24_111;

    public static final int CMD_JOINED_ALLIANCE = 1;
    public static final int CMD_LEFT_ALLIANCE = 2;
    public static final int CMD_DONATED_ALLIANCE_UNIT = 4;
    public static final int CMD_RECEIVED_ALLIANCE_UNIT = 5;
    public static final int CMD_ALLIANCE_SETTING_CHANGED = 6;
    public static final int CMD_ALLIANCE_ROLE_UPDATE = 8;
    public static final int CMD_WAR_PREFERENCE = 14;

    private AvailableServerCommandMessage() {
    }

    public static byte[] wrap(int commandId, byte[] commandData) {
        ByteWriter data = new ByteWriter(16 + commandData.length);
        data.writeInt(commandId);
        data.writeBytes(commandData);
        return data.toByteArray();
    }

    public static byte[] joinedAlliance(Clan clan) {
        ByteWriter command = new ByteWriter(64);
        AllianceEncoding.writeHeader(command, clan);
        return wrap(CMD_JOINED_ALLIANCE, command.toByteArray());
    }

    public static byte[] leftAlliance(long clanId, int reason) {
        return wrap(CMD_LEFT_ALLIANCE, new ByteWriter(24)
                .writeLong(clanId).writeInt(reason).writeInt(-1).toByteArray());
    }

    public static byte[] donatedAllianceUnit(int messageId, int troopId) {
        return wrap(CMD_DONATED_ALLIANCE_UNIT, new ByteWriter(32)
                .writeInt(0).writeInt(messageId).writeInt(0).writeInt(troopId)
                .writeInt(4).writeInt(0).toByteArray());
    }

    public static byte[] receivedAllianceUnit(String donatorName, int troopId, int troopLevel) {
        return wrap(CMD_RECEIVED_ALLIANCE_UNIT, new ByteWriter(64)
                .writeString(donatorName == null ? "" : donatorName)
                .writeInt(0).writeInt(troopId).writeInt(troopLevel)
                .writeInt(1).writeInt(0).toByteArray());
    }

    public static byte[] allianceSettingChanged(Clan clan) {
        return wrap(CMD_ALLIANCE_SETTING_CHANGED, new ByteWriter(32)
                .writeLong(clan.id()).writeInt(clan.badgeId()).writeInt(clan.level())
                .writeInt(0).toByteArray());
    }

    public static byte[] allianceRoleUpdate(Clan clan, int role) {
        return wrap(CMD_ALLIANCE_ROLE_UPDATE, new ByteWriter(32)
                .writeLong(clan.id()).writeInt(role).writeInt(role).writeInt(0).toByteArray());
    }

    /** PlayerWarStatusMessage (24111): command 14 + status + 0. */
    public static byte[] warPreference(int status) {
        return wrap(CMD_WAR_PREFERENCE, new ByteWriter(8)
                .writeInt(status == 0 ? 0 : 1).writeInt(0).toByteArray());
    }
}
