package com.ucs.server.packets;

import com.ucs.server.model.Clan;
import com.ucs.server.protocol.ByteWriter;

import java.util.List;

/** Shared C#-compatible clan/alliance binary field encoders. */
final class AllianceEncoding {

    private AllianceEncoding() {
    }

    static void writeFullEntry(ByteWriter data, Clan clan) {
        data.writeLong(clan.id());
        data.writeString(clan.name());
        data.writeInt(clan.badgeId());
        data.writeInt(clan.type());
        data.writeInt(clan.memberCount());
        data.writeInt(clan.totalTrophies());
        data.writeInt(clan.requiredTrophies());
        data.writeInt(clan.wonWars());
        data.writeInt(clan.lostWars());
        data.writeInt(clan.drawWars());
        data.writeInt(20_000_001);
        data.writeInt(clan.warFrequency());
        data.writeInt(clan.origin());
        data.writeInt(clan.exp());
        data.writeInt(clan.level());
        data.writeInt(0);
        data.writeInt(0);
        data.writeByte(clan.warLogPublic());
        data.writeByte(clan.friendlyWar());
    }

    static void writeHeader(ByteWriter data, Clan clan) {
        data.writeLong(clan.id());
        data.writeString(clan.name());
        data.writeInt(clan.badgeId());
        data.writeByte(0);
        data.writeInt(clan.level());
        data.writeInt(1);
        data.writeInt(-1);
    }

    static void writeStreamEntry(ByteWriter data, Clan.ChatMessage message, long nowSeconds) {
        data.writeInt(message.type());
        data.writeInt(0);
        data.writeInt(message.id());
        data.writeByte(3);
        data.writeLong(message.senderId());
        data.writeLong(message.homeId());
        data.writeString(message.senderName());
        data.writeInt(message.senderLevel());
        data.writeInt(message.senderLeagueId());
        data.writeInt(message.senderRole());
        data.writeInt(message.ageSeconds(nowSeconds));

        switch (message.type()) {
            case Clan.STREAM_TROOP_REQUEST -> {
                data.writeInt(message.id()); // request id
                data.writeInt(message.maxTroop());
                data.writeInt(message.maxSpell());
                data.writeInt(message.donatedTroop());
                data.writeInt(message.donatedSpell());
                // Donator list (bookmark slots). Our view keeps donations in unitDonations.
                data.writeInt(0);
                if (message.message() == null || message.message().isEmpty()) {
                    data.writeByte(0);
                } else {
                    data.writeByte(1);
                    data.writeString(message.message());
                }
                List<Clan.Donation> donations = message.unitDonations();
                data.writeInt(donations.size());
                for (Clan.Donation donation : donations) {
                    data.writeInt(donation.troopId());
                    data.writeInt(donation.count());
                    data.writeInt(donation.level());
                }
            }
            case Clan.STREAM_CHAT -> data.writeString(message.message());
            case Clan.STREAM_INVITE -> {
                data.writeString(message.message());
                data.writeString("");
                data.writeInt(1);
            }
            case Clan.STREAM_EVENT -> {
                data.writeInt(message.eventType());
                data.writeLong(message.avatarId());
                data.writeString(message.avatarName());
            }
            case Clan.STREAM_CHALLENGE -> {
                data.writeString(message.message());
                data.writeInt(0);
            }
            default -> data.writeString(message.message());
        }
    }
}
