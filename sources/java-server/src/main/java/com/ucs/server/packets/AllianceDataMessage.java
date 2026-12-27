package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

import java.util.List;

/** 24301 AllianceDataMessage (full clan data + member list). */
public final class AllianceDataMessage {

    public static final int ID = 24_301;

    private AllianceDataMessage() {
    }

    public static byte[] encode(Clan clan, long nowSeconds) {
        List<Clan.Member> members = clan.members();
        ByteWriter data = new ByteWriter(512 + members.size() * 64);
        AllianceEncoding.writeFullEntry(data, clan);
        data.writeString(clan.description());
        data.writeInt(0);
        data.writeByte(0);
        data.writeInt(0);
        data.writeByte(0);
        data.writeInt(members.size());
        for (Clan.Member member : members) {
            data.writeLong(member.userId());
            data.writeString(member.name());
            data.writeInt(member.role());
            data.writeInt(member.avatarLevel());
            data.writeInt(member.leagueId());
            data.writeInt(member.trophies());
            data.writeInt(member.donated());
            data.writeInt(member.received());
            data.writeInt(member.order());
            data.writeInt(member.previousOrder());
            data.writeInt((int) Math.max(0L, nowSeconds - member.createdTime()));
            data.writeInt(member.warCooldown());
            data.writeInt(member.warOptIn());
            data.writeByte(1);
            data.writeLong(member.userId());
        }
        data.writeInt(0);
        data.writeInt(32);
        return data.toByteArray();
    }
}
