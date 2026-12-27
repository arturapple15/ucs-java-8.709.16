package com.ucs.server.packets;

import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.util.List;
import java.util.Objects;

/**
 * 24411 AvatarStreamMessage, ported from
 * {@code Packets/Messages/Server/AvatarStreamMessage.cs}.
 *
 * <p>Two wire modes exist in the C# reference:</p>
 * <ul>
 *   <li>{@code update = true} (login, {@code LoginMessage.LogUser}):
 *       {@code int32 count} followed by one entry per stored stream entry. The server keeps at
 *       most the last 30 entries (battles, defenses, invites, clan mail).</li>
 *   <li>{@code update = false} (multiplayer {@code GoHomeMessage}):
 *       {@code int32 1} followed by the newest battle entry.</li>
 * </ul>
 *
 * <p>Every entry starts with the C# {@code AvatarStreamEntry} base block:
 * {@code int32 type, int64 id, byte 1, int64 senderId, string senderName, int32 senderLevel,
 * int32 senderLeagueId, int32 ageSeconds, byte isNew}. Type-specific payloads follow for
 * battle (2 defended / 7 attacked), alliance decline (3), invite (4), kick (5) and mail (6).</p>
 */
public final class AvatarStreamMessage {

    public static final int ID = 24411;
    public static final int TYPE_DEFENDED = 2;
    public static final int TYPE_ALLIANCE_DECLINE = 3;
    public static final int TYPE_ALLIANCE_INVITE = 4;
    public static final int TYPE_ALLIANCE_KICK = 5;
    public static final int TYPE_ALLIANCE_MAIL = 6;
    public static final int TYPE_ATTACKED = 7;

    private AvatarStreamMessage() {
    }

    /** Login ({@code update = true}) payload for a player without stored stream entries. */
    public static byte[] encodeEmpty() {
        return new ByteWriter(8).writeInt(0).toByteArray();
    }

    /**
     * Login ({@code update = true}) payload: count followed by every stored entry (oldest first).
     */
    public static byte[] encodeAll(List<PlayerState.StreamEntry> entries, long nowSeconds) {
        List<PlayerState.StreamEntry> list = entries == null ? com.ucs.server.util.Compat.listOf() : entries;
        int count = Math.min(list.size(), PlayerState.MAX_STREAM_ENTRIES);
        int start = list.size() - count;
        ByteWriter data = new ByteWriter(256 + count * 128);
        data.writeInt(count);
        for (int i = start; i < list.size(); i++) {
            PlayerState.StreamEntry entry = list.get(i);
            if (entry != null) {
                writeEntry(data, entry, nowSeconds);
            }
        }
        return data.toByteArray();
    }

    /** Single newest entry with leading count 1 (GoHome / live push layout). */
    public static byte[] encodeNewest(PlayerState.StreamEntry entry, long nowSeconds) {
        Objects.requireNonNull(entry, "entry");
        ByteWriter data = new ByteWriter(512);
        data.writeInt(1);
        writeEntry(data, entry, nowSeconds);
        return data.toByteArray();
    }

    /** 24412 AvatarStreamEntryMessage body: a single entry without leading count. */
    public static byte[] encodeEntry(PlayerState.StreamEntry entry, long nowSeconds) {
        Objects.requireNonNull(entry, "entry");
        ByteWriter data = new ByteWriter(512);
        writeEntry(data, entry, nowSeconds);
        return data.toByteArray();
    }

    /** Writes one stored stream entry in the C# AvatarStreamEntry hierarchy layout. */
    public static void writeEntry(ByteWriter data, PlayerState.StreamEntry entry, long nowSeconds) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(entry, "entry");
        data.writeInt(entry.type());
        data.writeLong(entry.id());
        data.writeByte(1);
        data.writeLong(entry.senderId());
        data.writeString(entry.senderName());
        data.writeInt(entry.senderLevel());
        data.writeInt(entry.senderLeagueId());
        long age = Math.max(0L, nowSeconds - entry.timestampSeconds());
        data.writeInt((int) Math.min(Integer.MAX_VALUE, age));
        data.writeByte(entry.isNew());
        switch (entry.type()) {
            case TYPE_DEFENDED, TYPE_ATTACKED -> {
                data.writeString(entry.resultJson());
                data.writeInt(0);
                data.writeByte(1);
                data.writeInt(8);
                data.writeInt(709);
                data.writeInt(0);
                data.writeByte(1);
                data.writeLong(1L);
                data.writeInt(Integer.MAX_VALUE);
            }
            case TYPE_ALLIANCE_DECLINE -> {
                data.writeLong(entry.allianceId());
                data.writeString(entry.allianceName());
                data.writeInt(entry.allianceBadgeId());
                data.writeInt(1);
                data.writeLong(entry.senderUserId());
                data.writeInt(entry.allianceLevel());
                data.writeInt(1);
            }
            case TYPE_ALLIANCE_INVITE -> {
                data.writeLong(entry.allianceId());
                data.writeString(entry.allianceName());
                data.writeInt(entry.allianceBadgeId());
                data.writeByte(1);
                data.writeLong(entry.senderUserId());
                data.writeInt(entry.allianceLevel());
            }
            case TYPE_ALLIANCE_KICK -> {
                data.writeString(entry.message());
                data.writeLong(entry.allianceId());
                data.writeString(entry.allianceName());
                data.writeInt(entry.allianceBadgeId());
                data.writeByte(1);
                data.writeInt(0x29);
                data.writeInt(0x0084E879);
            }
            case TYPE_ALLIANCE_MAIL -> {
                data.writeString(entry.message());
                data.writeByte(1);
                data.writeLong(entry.senderUserId());
                data.writeLong(entry.allianceId());
                data.writeString(entry.allianceName());
                data.writeInt(entry.allianceBadgeId());
            }
            default -> data.writeString(entry.message());
        }
    }

    /**
     * One battle stream entry. Only the fields used by the C# encoder are kept here; the caller
     * builds the compact {@code result} JSON (loot, units, spells, levels, stats).
     */
    public record BattleEntry(
            int type,
            long id,
            int opponentHighId,
            int opponentLowId,
            String opponentName,
            int opponentAvatarLevel,
            int ageSeconds,
            int newFlag,
            String resultJson) {

        public BattleEntry {
            Objects.requireNonNull(opponentName, "opponentName");
            Objects.requireNonNull(resultJson, "resultJson");
        }

        public static BattleEntry attacked(long id, long opponentId, String opponentName,
                                           int opponentLevel, String resultJson) {
            int high = (int) (opponentId >> 32);
            int low = (int) opponentId;
            return new BattleEntry(TYPE_ATTACKED, id, high, low, opponentName, opponentLevel,
                    0, 2, resultJson);
        }

        public static BattleEntry defended(long id, long opponentId, String opponentName,
                                           int opponentLevel, String resultJson) {
            int high = (int) (opponentId >> 32);
            int low = (int) opponentId;
            return new BattleEntry(TYPE_DEFENDED, id, high, low, opponentName, opponentLevel,
                    0, 2, resultJson);
        }
    }

    /**
     * Multiplayer {@code GoHomeMessage} payload: {@code update = false} in C#, i.e. the literal
     * count {@code 1} followed by the single newest battle entry.
     */
    public static byte[] encodeBattle(BattleEntry entry) {
        Objects.requireNonNull(entry, "entry");
        ByteWriter data = new ByteWriter(512);
        data.writeInt(1);
        writeEntry(data, entry);
        return data.toByteArray();
    }

    private static void writeEntry(ByteWriter data, BattleEntry entry) {
        data.writeInt(entry.type());
        data.writeLong(entry.id());
        data.writeByte(1);
        data.writeInt(entry.opponentHighId());
        data.writeInt(entry.opponentLowId());
        data.writeString(entry.opponentName());
        data.writeInt(entry.opponentAvatarLevel());
        data.writeInt(0);
        data.writeInt(entry.ageSeconds());
        data.writeByte(entry.newFlag());
        data.writeString(entry.resultJson());
        data.writeInt(0);
        data.writeByte(1);
        data.writeInt(8);
        data.writeInt(709);
        data.writeInt(0);
        data.writeByte(1);
        data.writeLong(1L);
        data.writeInt(Integer.MAX_VALUE);
    }
}
