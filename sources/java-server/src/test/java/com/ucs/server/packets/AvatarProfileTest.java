package com.ucs.server.packets;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.AvatarInfo;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.Slot;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarProfileTest {

    private static final long START = 1_800_000_000L;

    @Test
    void decodesAskForAvatarProfile14325WithAndWithoutHomeId() {
        byte[] withoutHome = new ByteWriter().writeLong(424242L).writeBoolean(false).toByteArray();
        AskForAvatarProfileMessage.Decoded decoded = AskForAvatarProfileMessage.decode(withoutHome);
        assertEquals(424242L, decoded.avatarId());
        assertFalse(decoded.hasCurrentHomeId());
        assertEquals(0, decoded.currentHomeId());

        byte[] withHome = new ByteWriter().writeLong(424242L).writeBoolean(true).writeLong(999L).toByteArray();
        AskForAvatarProfileMessage.Decoded withHomeDecoded = AskForAvatarProfileMessage.decode(withHome);
        assertEquals(424242L, withHomeDecoded.avatarId());
        assertTrue(withHomeDecoded.hasCurrentHomeId());
        assertEquals(999L, withHomeDecoded.currentHomeId());
    }

    @Test
    void encodesAvatarProfile24334WithAvatarVillageAndStats() throws IOException {
        Account account = Account.starter(424_242L, "token", "EN")
                .withResources(1234, 4321, 99);
        List<Slot> units = List.of(new Slot(4_000_000, 3), new Slot(4_000_001, 2));
        List<Slot> spells = List.of(new Slot(26_000_000, 1));
        PlayerState player = loadedPlayer(account, units, spells);

        byte[] body = AvatarProfileMessage.encode(player);
        ByteReader reader = new ByteReader(body);

        AvatarInfo avatar = PacketTestSupport.parseAvatar(reader, account, units, spells);
        assertEquals("NoNameYet", avatar.name());
        assertEquals(0, avatar.townHallLevel());
        assertEquals(1234, avatar.gold());
        assertEquals(4321, avatar.elixir());
        assertEquals(99, avatar.darkElixir());
        assertEquals(units, avatar.units());
        assertEquals(spells, avatar.spells());

        // AvatarProfileMessage uses AddCompressed(..., false): no leading boolean byte.
        String villageJson = PacketTestSupport.readCompressedString(reader, false);
        assertTrue(villageJson.contains("\"active_layout\":0"));
        assertTrue(villageJson.contains("\"data\":1000001"));

        assertEquals(0, reader.readInt(), "donated");
        assertEquals(0, reader.readInt(), "received");
        assertEquals(0, reader.readInt(), "war cooldown");
        assertEquals(0, reader.readInt(), "unknown int");
        assertEquals(0, reader.readByte(), "unknown byte");
        assertTrue(reader.endOfStream());
    }

    @Test
    void ownHomeData24101SerializesTrainedUnitsAndSpells() throws IOException {
        Account account = Account.starter(424_242L, "token", "EN");
        List<Slot> units = List.of(new Slot(4_000_000, 5));
        List<Slot> spells = List.of(new Slot(26_000_000, 2));
        PlayerState player = loadedPlayer(account, units, spells);

        byte[] body = OwnHomeDataMessage.encode(player, START);

        OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(body, account, units, spells);
        assertEquals(units, home.avatar().units());
        assertEquals(spells, home.avatar().spells());
        assertTrue(home.villageJson().contains("\"data\":1000004"), "Gold Mine from starter village");
    }

    private static PlayerState loadedPlayer(Account account, List<Slot> units, List<Slot> spells)
            throws IOException {
        String template;
        try (InputStream in = AvatarProfileTest.class.getResourceAsStream("/offlinedata/starting_home_with_obstacles.json")) {
            assertNotNull(in);
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Map<Integer, Integer> unitMap = new java.util.LinkedHashMap<>();
        for (Slot slot : units) {
            unitMap.put(slot.id(), slot.value());
        }
        Map<Integer, Integer> spellMap = new java.util.LinkedHashMap<>();
        for (Slot slot : spells) {
            spellMap.put(slot.id(), slot.value());
        }
        return PlayerState.load(account, Json.parseObject(template), GameData.getDefault(),
                new MutableClock(START), 2, unitMap, spellMap);
    }
}
