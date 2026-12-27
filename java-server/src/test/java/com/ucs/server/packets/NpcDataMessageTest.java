package com.ucs.server.packets;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.AvatarInfo;
import com.ucs.server.testsupport.PacketTestSupport.ClientHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.Slot;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpcDataMessageTest {

    private static final long START = 1_800_000_000L;
    private static final String VILLAGE = """
            {"exp_ver":1,"buildings":[],"obstacles":[],"traps":[],"decos":[]}
            """;

    @Test
    void npcData24133MatchesReferenceLayoutForPlayerAvatarAndRawNpcMap() throws IOException {
        Account account = Account.starter(851_401_618L, "token", "RU")
                .withResources(1_234_567, 2_345_678, 123_456)
                .withGems(7_777);
        PlayerState player = PlayerState.load(
                account, Json.parseObject(VILLAGE), GameData.getDefault(), () -> START, 2,
                Map.of(4_000_008, 5), Map.of(26_000_000, 1),
                Map.of(0, new PlayerState.NpcProgress(3, 500, 500)),
                Set.of(23_000_000),
                new PlayerState.ShieldState(123, 999, 1L, 45, 888, 1L));

        long lastTick = START + 4_321;
        String npcMap = readResource("/gamefiles/level/NPC/tutorial_npc.json");
        byte[] payload = NpcDataMessage.encode(player, 17_000_000, npcMap, lastTick);

        ByteReader reader = new ByteReader(payload);
        assertEquals(0, reader.readInt(), "leading int32 0");
        assertEquals((int) lastTick, reader.readInt(), "LastTickSaved seconds");
        int levelId = 17_000_000;
        String npcName = GameData.getDefault().npc(0).name();
        ClientHomeInfo home = PacketTestSupport.readClientHome(reader);
        assertEquals(levelId, home.homeId(), "ClientHome.Id is the NPC level id");
        assertTrue(home.homeId() != account.userId(),
                "NPC home id must not collide with the attacking player id");
        assertEquals(player.shieldTime(), home.shieldTime(), "ClientHome ShieldTime");
        assertEquals(player.protectionTime(), home.protectionTime(), "ClientHome ProtectionTime");
        assertEquals(0, home.timeout(), "ClientHome TimeOut defaults to 0");
        assertEquals(npcMap, home.villageJson(), "ClientHome village is the raw NPC map JSON");
        assertTrue(home.villageJson().contains("\"id\":500000000"),
                "NPC map JSON carries building ids required by libg.so");
        assertEquals("{\"event\":[]}", home.eventsJson(), "ClientHome carries empty events JSON");

        Account npcAccount = new Account(levelId, account.userToken(), npcName, account.region(),
                account.townHallLevel(), account.avatarLevel(), account.experience(), account.gems(),
                account.gold(), account.elixir(), account.darkElixir(), account.trophies(),
                account.tutorialSteps(), account.nameChosen(), account.banned(), account.leagueId(),
                account.attacksWon(), account.defensesWon(), account.attacksLost(), account.clanId(),
                account.clanRole(), account.clanName(), account.clanBadgeId(), account.clanLevel(),
                account.clanDonated(), account.clanReceived(), account.warPreference());
        AvatarInfo avatar = PacketTestSupport.parseAvatar(
                reader, npcAccount,
                List.of(new Slot(4_000_008, 5)),
                List.of(new Slot(26_000_000, 1)),
                Map.of(0, 3),
                List.of(23_000_000),
                Map.of(0, 500),
                Map.of(0, 500));
        assertEquals(levelId, avatar.userId(), "NPC ClientAvatar.UserId is the level id");
        assertEquals(levelId, avatar.currentHomeId(), "NPC ClientAvatar.CurrentHomeId is the level id");
        assertTrue(avatar.userId() != account.userId(),
                "NPC avatar id must not collide with the attacking player id");
        assertEquals(npcName, avatar.name(), "NPC avatar name comes from npcs.csv");
        assertEquals(List.of(new Slot(17_000_000, 500)), avatar.npcLootedGold());
        assertEquals(List.of(new Slot(17_000_000, 500)), avatar.npcLootedElixir());
        assertEquals(levelId, reader.readInt(), "trailing LevelId is the mission id");
        assertTrue(reader.endOfStream(), "NpcData payload has unconsumed bytes");
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = NpcDataMessageTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
