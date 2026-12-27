package com.ucs.server.model;

import com.ucs.server.json.Json;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.protocol.ByteReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarStreamPersistenceTest {

    @TempDir
    Path tempDir;

    @Test
    void keepsLastThirtyEntriesAndPersistsThem() throws Exception {
        AccountStore store = AccountStore.open(tempDir);
        PlayerState player = store.loginPlayer(880_001L, 0L, "tok", "EN");
        for (int i = 1; i <= 35; i++) {
            player.addStreamEntry(PlayerState.StreamEntry.allianceMail(
                    42L, "Chief", 3, 1, 99L, "Clan", 123, "mail-" + i, 1_700_000_000L + i));
        }
        assertEquals(30, player.streamEntries().size());
        assertEquals("mail-6", player.streamEntries().get(0).message());
        assertEquals("mail-35", player.streamEntries().get(29).message());
        assertEquals(6L, player.streamEntries().get(0).id());
        store.savePlayerNow(player);

        Map<String, Object> saved = Json.parseObject(
                Files.readString(tempDir.resolve("880001.json"), StandardCharsets.UTF_8));
        Map<String, Object> streamSection = Json.getObject(saved, "stream");
        assertNotNull(streamSection);
        assertEquals(30, Json.getArray(streamSection, "entries").size());
        assertEquals(30, Json.getArray(saved, "messages").size());

        AccountStore reopened = AccountStore.open(tempDir);
        PlayerState loaded = reopened.loginPlayer(880_001L, 0L, null, "EN");
        assertEquals(30, loaded.streamEntries().size());
        assertEquals("mail-6", loaded.streamEntries().get(0).message());
        assertEquals("mail-35", loaded.streamEntries().get(29).message());

        // Login-mode 24411 payload: count followed by every entry (oldest first).
        byte[] payload = AvatarStreamMessage.encodeAll(loaded.streamEntries(), 1_700_000_100L);
        ByteReader reader = new ByteReader(payload);
        assertEquals(30, reader.readInt());
        assertEquals(PlayerState.STREAM_TYPE_ALLIANCE_MAIL, reader.readInt());
        assertEquals(6L, reader.readLong());
        assertEquals(1, reader.readByte());
        assertEquals(42L, reader.readLong());
        assertEquals("Chief", reader.readString());
        assertEquals(3, reader.readInt());
        assertEquals(1, reader.readInt());
        assertEquals(94, reader.readInt(), "age seconds");
        assertEquals(2, reader.readByte());
        assertEquals("mail-6", reader.readString());
        assertEquals(1, reader.readByte());
        assertEquals(42L, reader.readLong());
        assertEquals(99L, reader.readLong());
        assertEquals("Clan", reader.readString());
        assertEquals(123, reader.readInt());

        long firstId = loaded.streamEntries().get(0).id();
        assertTrue(loaded.removeStreamEntry(firstId));
        reopened.savePlayerNow(loaded);

        AccountStore reopenedAgain = AccountStore.open(tempDir);
        PlayerState afterDelete = reopenedAgain.loginPlayer(880_001L, 0L, null, "EN");
        assertEquals(29, afterDelete.streamEntries().size());
        assertEquals(7L, afterDelete.streamEntries().get(0).id());
    }

    @Test
    void invitesAndDefensesEncodeWithTypeSpecificFields() {
        long now = 1_700_000_000L;
        PlayerState.StreamEntry invite = PlayerState.StreamEntry.allianceInvite(
                77L, "Leader", 5, 2, 555L, "MyClan", 987, 3, now - 10);
        PlayerState.StreamEntry defense = PlayerState.StreamEntry.battle(
                PlayerState.STREAM_TYPE_DEFENDED, 88L, "Raider", 4,
                "{\"stats\":{\"townhallDestroyed\":false}}", now - 20);

        byte[] payload = AvatarStreamMessage.encodeAll(java.util.List.of(invite, defense), now);
        ByteReader reader = new ByteReader(payload);
        assertEquals(2, reader.readInt());

        assertEquals(PlayerState.STREAM_TYPE_ALLIANCE_INVITE, reader.readInt());
        reader.readLong(); // id
        assertEquals(1, reader.readByte());
        assertEquals(77L, reader.readLong());
        assertEquals("Leader", reader.readString());
        assertEquals(5, reader.readInt());
        assertEquals(2, reader.readInt());
        assertEquals(10, reader.readInt());
        assertEquals(2, reader.readByte());
        assertEquals(555L, reader.readLong());
        assertEquals("MyClan", reader.readString());
        assertEquals(987, reader.readInt());
        assertEquals(1, reader.readByte());
        assertEquals(77L, reader.readLong());
        assertEquals(3, reader.readInt());

        assertEquals(PlayerState.STREAM_TYPE_DEFENDED, reader.readInt());
        reader.readLong();
        assertEquals(1, reader.readByte());
        assertEquals(88L, reader.readLong());
        assertEquals("Raider", reader.readString());
        assertEquals(4, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(20, reader.readInt());
        assertEquals(2, reader.readByte());
        assertTrue(reader.readString().contains("townhallDestroyed"));
    }
}
