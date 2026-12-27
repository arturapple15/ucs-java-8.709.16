package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

/**
 * 24338 AllianceWarHistoryMessage, sent on login for a clan member before AvatarStream /
 * OwnHomeData and as the reply to 14336 AskForAllianceWarHistoryMessage.
 * Layout matches the C# 8.709.16 reference (one completed war entry).
 */
public final class AllianceWarHistoryMessage {

    public static final int ID = 24_338;
    private static final long SAMPLE_OPPONENT_ID = 9_999L;
    private static final long SAMPLE_WAR_ID = 515_631_654L;
    private static final int DAY_SECONDS = 86_400;
    private static final long HALF_DAY_SECONDS = 43_200L;

    private AllianceWarHistoryMessage() {
    }

    public static byte[] encode(Clan clan) {
        ByteWriter data = new ByteWriter(256);
        data.writeInt(1); // entries count
        data.writeLong(clan.id());
        data.writeString(clan.name());
        data.writeInt(clan.badgeId());
        data.writeInt(clan.level());

        data.writeLong(SAMPLE_OPPONENT_ID);
        data.writeString("Bug Stars");
        data.writeInt(0);
        data.writeInt(1);

        data.writeInt(9999); // home stars
        data.writeInt(0); // opponent stars
        data.writeInt(0); // home villages destroyed
        data.writeInt(100); // opponent villages destroyed
        data.writeInt(50);
        data.writeInt(50);
        data.writeInt(100); // attacks used
        data.writeInt(4000); // xp earned
        data.writeLong(SAMPLE_WAR_ID);
        data.writeLong(40L); // members count
        data.writeInt(1); // wars won count
        data.writeByte(99);
        data.writeInt(DAY_SECONDS);
        data.writeLong(HALF_DAY_SECONDS);
        return data.toByteArray();
    }
}
