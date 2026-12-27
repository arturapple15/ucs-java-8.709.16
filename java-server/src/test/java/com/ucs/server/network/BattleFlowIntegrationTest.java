package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.game.Building;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import com.ucs.server.packets.AttackNpcMessage;
import com.ucs.server.packets.AvatarNameChangeOkMessage;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.packets.ChangeAvatarNameMessage;
import com.ucs.server.packets.EnemyHomeDataMessage;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.packets.GoHomeMessage;
import com.ucs.server.packets.NpcDataMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.ClientHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.EnemyHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.NpcDataInfo;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.ParsedAvatar;
import com.ucs.server.testsupport.PacketTestSupport.Slot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end battle tests: goblin campaign (14134 -> 24133, 14101 -> 24101), offline
 * matchmaking (14102 command 700 -> 24107) and stored-player matchmaking.
 */
class BattleFlowIntegrationTest {

    private static final int BARBARIAN = 4_000_000;
    private static final int GIANT = 4_000_003;
    private static final int DRAGON = 4_000_008;
    private static final int LIGHTNING = 26_000_000;
    private static final int NPC_LEVEL_NPC1 = 17_000_002; // index 2 -> npc1.json, 1000 gold / 1500 elixir

    @TempDir
    Path playersDir;

    @Test
    void goblinMission14134ReturnsNpcData24133AndGoHomeRewardsPersistsStarsAndConsumesArmy() throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 616_161L;
        String token = "token-goblin";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 41));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            PlayerState state = store.findPlayer(userId);
            assertNotNull(state);
            state.addTroop(BARBARIAN, 2);
            state.addSpell(LIGHTNING, 1);

            client.sendEncryptedFrame(AttackNpcMessage.ID,
                    new ByteWriter().writeInt(NPC_LEVEL_NPC1).toByteArray());

            byte[] npcPayload = client.decryptNextServerFrame(NpcDataMessage.ID);
            NpcDataInfo npc = PacketTestSupport.parseNpcData(npcPayload, state.account(),
                    List.of(new Slot(BARBARIAN, 2)), List.of(new Slot(LIGHTNING, 1)),
                    Map.of(), NPC_LEVEL_NPC1);
            assertEquals(NPC_LEVEL_NPC1, npc.levelId());
            assertTrue(npc.home().villageJson().startsWith("{\"buildings\":"),
                    "goblin map JSON must be the raw npc1.json template");
            assertTrue(npc.home().villageJson().contains("\"data\":1000001"));
            assertEquals(readResource("/gamefiles/level/NPC/npc1.json"), npc.home().villageJson());

            // One Barbarian (command 600) and one Lightning spell (command 604) are deployed.
            byte[] commands = new ByteWriter()
                    .writeInt(600).writeInt(10).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                    .writeInt(604).writeInt(12).writeInt(12).writeInt(LIGHTNING).writeByte(0)
                    .writeInt(0).writeInt(0)
                    .toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(2, commands));
            // 14102 has no direct reply; a keepalive round-trip orders the server-side processing.
            client.sendKeepAliveAndExpectOk();

            assertEquals(1, state.unitCount(BARBARIAN), "deployed unit is consumed");
            assertEquals(0, state.spellCount(LIGHTNING), "cast spell is consumed");

            client.sendEncryptedFrame(GoHomeMessage.ID, new ByteWriter().writeInt(0).toByteArray());

            byte[] homePayload = client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(homePayload, state.account(),
                    List.of(new Slot(BARBARIAN, 1)), List.of(), Map.of(2, 3));
            assertEquals(11000, home.avatar().gold(), "starter 10000 + NPC1 reward 1000");
            assertEquals(11500, home.avatar().elixir(), "starter 10000 + NPC1 reward 1500");
            assertEquals(11000, state.account().gold());
            assertEquals(11500, state.account().elixir());
            assertEquals(3, state.npcProgress(2).stars());
            // Reference NpcLevel stores LootedGold/LootedElixir in its own save format, but
            // GoHomeMessage.ResourcesNpc only sets Stars; ClientAvatar's NpcLooted lists stay empty.
            assertEquals(1000, state.npcProgress(2).lootedGold());
            assertEquals(1500, state.npcProgress(2).lootedElixir());
            assertEquals(0, state.account().experience(),
                    "C# GoHomeMessage.ResourcesNpc does not modify experience");
            assertTrue(home.avatar().npcLootedGold().isEmpty(),
                    "C# NpcLootedGold stays empty after NPC GoHome");
            assertTrue(home.avatar().npcLootedElixir().isEmpty(),
                    "C# NpcLootedElixir stays empty after NPC GoHome");

            // The connection must remain usable after 24101 (KeepAlive + idle 14102 tick).
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(0, new byte[0]));
            client.sendKeepAliveAndExpectOk();

            Path file = playersDir.resolve(userId + ".json");
            assertTrue(Files.isRegularFile(file), "GoHome must save the player file");
            Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            Map<String, Object> npcSection = Json.getObject(root, "npc");
            assertNotNull(npcSection, "npc mission progress section");
            List<Object> levels = Json.getArray(npcSection, "levels");
            assertEquals(1, levels.size());
            Map<String, Object> saved = Json.asObject(levels.get(0));
            assertEquals(2, Json.getInt(saved, "index", -1));
            assertEquals(3, Json.getInt(saved, "stars", -1));
            assertEquals(1000, Json.getInt(saved, "gold", -1));
            assertEquals(1500, Json.getInt(saved, "elixir", -1));
        } finally {
            server.close();
        }
    }

    @Test
    void goblinMissionAtGoldCapDeploysDragonsSpellAndClampsGoHomeRewardToResourceMax() throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 851_401_618L;
        String token = "token-dragon-cap";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 51));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            PlayerState state = store.findPlayer(userId);
            assertNotNull(state);
            state.replaceAccount(state.account()
                    .withResources(10_000_000, 9_709_650, 200_000));
            state.addTroop(DRAGON, 12);
            state.addSpell(LIGHTNING, 1);

            client.sendEncryptedFrame(AttackNpcMessage.ID,
                    new ByteWriter().writeInt(NPC_LEVEL_NPC1).toByteArray());
            client.decryptNextServerFrame(NpcDataMessage.ID);

            // Seven exact real-log PlaceAttacker commands for Dragon 4000008 plus one CastSpell.
            byte[] commands = new ByteWriter()
                    .writeInt(600).writeInt(0x2ebb).writeInt(0x2d3f).writeInt(DRAGON).writeUInt(0x90)
                    .writeInt(600).writeInt(0x2ebb).writeInt(0x2d3f).writeInt(DRAGON).writeUInt(0x90)
                    .writeInt(600).writeInt(0x2ebb).writeInt(0x2d3f).writeInt(DRAGON).writeUInt(0x90)
                    .writeInt(600).writeInt(0x2ebb).writeInt(0x2d3f).writeInt(DRAGON).writeUInt(0x90)
                    .writeInt(600).writeInt(0x2ebb).writeInt(0x2d3f).writeInt(DRAGON).writeUInt(0x90)
                    .writeInt(600).writeInt(0x2ebb).writeInt(0x2d3f).writeInt(DRAGON).writeUInt(0x90)
                    .writeInt(600).writeInt(0x2ebb).writeInt(0x2d3f).writeInt(DRAGON).writeUInt(0x90)
                    .writeInt(604).writeInt(12).writeInt(12).writeInt(LIGHTNING).writeByte(0)
                    .writeInt(0).writeInt(0)
                    .toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(8, commands));
            client.sendKeepAliveAndExpectOk();

            assertEquals(5, state.unitCount(DRAGON), "all 7 deployed dragons are removed from army");
            assertEquals(0, state.spellCount(LIGHTNING), "cast spell is removed from spells");

            client.sendEncryptedFrame(GoHomeMessage.ID, new ByteWriter().writeInt(0).toByteArray());

            byte[] homePayload = client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(homePayload, state.account(),
                    List.of(new Slot(DRAGON, 5)), List.of(), Map.of(2, 3));
            assertEquals(10_000_000, home.avatar().gold(),
                    "NPC1 reward +1000 gold is clipped at ResourceMax 10,000,000");
            assertEquals(9_711_150, home.avatar().elixir(), "9709650 + NPC1 reward 1500");
            assertEquals(200_000, home.avatar().darkElixir());
            assertEquals(10_000_000, state.account().gold());
            assertEquals(9_711_150, state.account().elixir());
            assertEquals(3, state.npcProgress(2).stars());

            Path file = playersDir.resolve(userId + ".json");
            assertTrue(Files.isRegularFile(file));
            Map<String, Object> persisted = readJson(file);
            Map<String, Object> account = Json.getObject(persisted, "account");
            assertEquals(10_000_000, Json.getInt(account, "gold", -1));
            assertEquals(9_711_150, Json.getInt(account, "elixir", -1));
            List<Object> units = Json.getArray(Json.getObject(persisted, "army"), "units");
            assertEquals(1, units.size());
            Map<String, Object> dragon = Json.asObject(units.get(0));
            assertEquals(DRAGON, Json.getInt(dragon, "id", -1));
            assertEquals(5, Json.getInt(dragon, "cnt", -1));
        } finally {
            server.close();
        }
    }

    @Test
    void tutorialBattle17000000GoHome24101AndReal539NewsBatchStayInSync() throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 626_262L;
        String token = "token-tutorial-battle";
        int wizardId = 4_000_006;
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 71));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            PlayerState state = store.findPlayer(userId);
            assertNotNull(state);
            assertEquals(0, state.account().townHallLevel(), "clean starter is TH1 (lvl=0)");

            // 519 MissionProgressCommand 21000001 grants 5 Wizards and sets TutorialStepsCount=3.
            byte[] mission = new ByteWriter().writeInt(519).writeUInt(21_000_001L).writeUInt(0)
                    .toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1, mission));
            client.sendKeepAliveAndExpectOk();
            assertEquals(3, state.account().tutorialSteps());
            assertEquals(5, state.unitCount(wizardId));

            // 14134 AttackNpc 17000000 (TutorialNPC) -> 24133 NpcData.
            client.sendEncryptedFrame(AttackNpcMessage.ID,
                    new ByteWriter().writeInt(17_000_000).toByteArray());
            byte[] npcPayload = client.decryptNextServerFrame(NpcDataMessage.ID);
            NpcDataInfo npc = PacketTestSupport.parseNpcData(npcPayload, state.account(),
                    List.of(new Slot(wizardId, 5)), List.of(), Map.of(), 17_000_000);
            assertEquals(17_000_000, npc.levelId());

            // Deploy one Wizard (600) and return home (14101 GoHomeMessage state=0).
            byte[] deploy = new ByteWriter()
                    .writeInt(600).writeInt(20).writeInt(20).writeInt(wizardId).writeUInt(0)
                    .toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1, deploy));
            client.sendKeepAliveAndExpectOk();
            assertEquals(4, state.unitCount(wizardId));
            client.sendEncryptedFrame(GoHomeMessage.ID, new ByteWriter().writeInt(0).toByteArray());

            // 24101 OwnHomeData must carry the C# SaveToJSONforPlayer fields and step count 3.
            byte[] homePayload = client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(homePayload, state.account(),
                    List.of(new Slot(wizardId, 4)), List.of(), Map.of(0, 3));
            assertEquals(3, home.avatar().tutorialSteps(),
                    "C# keeps TutorialStepsCount=3 after 17000000 (step 10 is set for 17000001)");
            assertEquals(0, home.avatar().townHallLevel());
            assertEquals("NoNameYet", home.avatar().name());
            assertTrue(home.villageJson().contains("\"newShopBuildings\":[1,0,1,1,1,1,1,0,2,0,0,0,0,0,1,5,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]"),
                    "TH1 newShopBuildings matches the client's townhall1 shop limits");
            assertTrue(home.villageJson().contains("\"newShopTraps\":[0,0,0,0,0,0,0,0,0,0]"));
            assertTrue(home.villageJson().contains("\"newShopDecos\":[1,4,0,0,1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]"),
                    "TH1 level-1 newShopDecos matches the client's townhall1 decoration counts");
            assertTrue(home.villageJson().contains("\"cooldowns\":[]"));
            assertTrue(home.villageJson().contains("\"last_news_seen\":999"));
            assertTrue(home.villageJson().contains("\"edit_mode_shown\":true"));
            assertTrue(home.villageJson().contains("\"war_tutorials_seen\":1"));
            assertTrue(home.villageJson().contains("\"war_base\":true"));
            assertTrue(home.villageJson().contains("\"help_opened\":true"));
            assertTrue(home.villageJson().contains("\"bool_layout_edit_shown_erase\":false"));
            assertTrue(home.villageJson().contains("\"troop_req_msg\":null"));
            assertFalse(home.villageJson().contains("\"tutorials\""));

            // Real log packet 14102: 18 x NewsSeenCommand 539 (00 00 02 1b | 00000014 | 0..17).
            ByteWriter batch = new ByteWriter();
            for (int i = 0; i < 18; i++) {
                batch.writeInt(539).writeInt(0x14).writeInt(i);
            }
            byte[] newsDump = batch.toByteArray();
            assertEquals(216, newsDump.length);
            assertArrayEquals(HexFormat.of().parseHex("0000021b0000001400000000"),
                    java.util.Arrays.copyOf(newsDump, 12));
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(18, newsDump));
            client.sendKeepAliveAndExpectOk();
            assertEquals(3, state.account().tutorialSteps(),
                    "539 NewsSeen must not change TutorialStepsCount");
            assertEquals(4, state.unitCount(wizardId));
            assertEquals(3, state.npcProgress(0).stars());

            // Continuing the tutorial: name change sets step 13 and saves immediately.
            client.sendEncryptedFrame(ChangeAvatarNameMessage.ID,
                    new ByteWriter().writeString("TutorialDone").toByteArray());
            assertEquals("TutorialDone", client.readAvatarNameChangeOk());
            assertEquals(13, state.account().tutorialSteps());
            assertTrue(state.account().nameChosen());
            client.sendKeepAliveAndExpectOk();
        } finally {
            server.close();
        }

        Map<String, Object> saved = readJson(playersDir.resolve(userId + ".json"));
        assertEquals("TutorialDone", Json.getObject(saved, "account").get("name"));
        assertEquals(13, Json.getInt(Json.getObject(saved, "account"), "tutorialSteps", -1));
        assertNotNull(Json.getObject(saved, "npc"));
        assertTrue(npcJsonHas(saved, 0, 3, 500, 500));
    }
    @Test
    void offlineSearchOpponent700ReturnsEnemyHomeData24107AndGoHomeAppliesLootTrophiesAndArmy() throws Exception {
        AccountStore store = new AccountStore(); // no other players -> offline template
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 717_171L;
        String token = "token-offline";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 42));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            PlayerState state = store.findPlayer(userId);
            assertNotNull(state);
            state.addTroop(BARBARIAN, 2);
            state.addTroop(GIANT, 1);

            byte[] search = new ByteWriter()
                    .writeInt(700).writeUInt(0).writeInt(0).writeInt(0)
                    .toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1, search));

            byte[] enemyPayload = client.decryptNextServerFrame(EnemyHomeDataMessage.ID);
            ByteReader probe = new ByteReader(enemyPayload);
            assertEquals(100, probe.readInt());
            assertEquals(-1, probe.readInt());
            probe.readInt(); // owner LastTickSaved
            ClientHomeInfo probeHome = PacketTestSupport.readClientHome(probe);
            ParsedAvatar probeOwner = PacketTestSupport.parseAvatarDynamic(probe, List.of(), List.of(), Map.of());
            EnemyHomeInfo enemy = PacketTestSupport.parseEnemyHomeData(enemyPayload,
                    probeOwner.account(), state.account(),
                    List.of(), List.of(),
                    List.of(new Slot(BARBARIAN, 2), new Slot(GIANT, 1)), List.of(), Map.of());

            assertEquals(3, enemy.mode());
            assertTrue(enemy.home().villageJson().contains("1000001"),
                    "procedural base is a valid village without other stored players");
            assertTrue(Math.abs(enemy.owner().townHallLevel() - state.account().townHallLevel()) <= 1,
                    "procedural base Town Hall is within attackerTH +- 1");
            assertEquals(9_990, state.account().gold(), "SearchOpponent pays the TH1 attack cost (10 gold)");
            assertTrue(probeOwner.account().userId() >= 800_000_000L, "offline bot has synthetic user id");
            assertTrue(probeOwner.account().userId() != userId, "enemy home id differs from attacker id");
            assertTrue(probeOwner.account().gold() > 0 && probeOwner.account().elixir() > 0);
            String enemyName = probeOwner.account().name();
            assertFalse(enemyName == null || enemyName.isBlank());

            byte[] deploy = new ByteWriter()
                    .writeInt(600).writeInt(10).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                    .writeInt(600).writeInt(12).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                    .writeInt(600).writeInt(14).writeInt(10).writeInt(GIANT).writeUInt(0)
                    .toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(3, deploy));
            client.sendKeepAliveAndExpectOk();
            assertEquals(0, state.unitCount(BARBARIAN));
            assertEquals(0, state.unitCount(GIANT));

            int goldBefore = state.account().gold();
            int elixirBefore = state.account().elixir();
            int trophiesBefore = state.account().trophies();

            client.sendEncryptedFrame(GoHomeMessage.ID, new ByteWriter().writeInt(0).toByteArray());

            // Multiplayer GoHome must go straight to OwnHomeData (no 24411 AvatarStream).
            byte[] homePayload = client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(homePayload, state.account(),
                    List.of(), List.of(), Map.of());

            assertTrue(home.avatar().gold() > goldBefore, "winning attack adds looted gold");
            assertTrue(home.avatar().elixir() > elixirBefore, "winning attack adds looted elixir");
            assertTrue(state.account().trophies() > trophiesBefore, "winning attack adds trophies");
            assertEquals(0, state.unitCount(BARBARIAN), "deployed army stays consumed after returning home");
            assertEquals(0, state.unitCount(GIANT), "deployed army stays consumed after returning home");
        } finally {
            server.close();
        }
    }

    @Test
    void searchMatchesAnotherStoredPlayerWithinTownHallRangeAndGoHomeRewardsBothSides() throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        long victimId = 222_222L;
        var victimInitial = store.login(victimId, 0L, "token-victim", "ru-RU")
                .withName("Victim")
                .withResources(500_000, 400_000, 5_000)
                .withTrophies(100);
        PlayerState victim = store.findPlayer(victimId);
        victim.replaceAccount(victimInitial);
        store.savePlayerNow(victim);

        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long attackerId = 111_111L;
        String attackerToken = "token-attacker";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(attackerId, attackerToken, "ru-RU", sequence(24, 43));
            client.readLoginOk(attackerId, attackerToken, "RU", 8, 709, 16);
            client.readOwnHomeData(attackerId);

            PlayerState attacker = store.findPlayer(attackerId);
            assertNotNull(attacker);
            attacker.addTroop(BARBARIAN, 2);
            attacker.addTroop(GIANT, 1);
            attacker.replaceAccount(attacker.account().withResources(200_000, 200_000, 0));

            // A matching stored player is chosen with ~30% probability; procedural bases are
            // generated for the other searches. Search until the stored victim is picked.
            EnemyHomeInfo enemy = null;
            for (int attempt = 0; attempt < 80 && enemy == null; attempt++) {
                byte[] search = new ByteWriter()
                        .writeInt(700).writeUInt(0).writeInt(0).writeInt(0)
                        .toByteArray();
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1, search));

                byte[] enemyPayload = client.decryptNextServerFrame(EnemyHomeDataMessage.ID);
                ByteReader probe = new ByteReader(enemyPayload);
                assertEquals(100, probe.readInt());
                assertEquals(-1, probe.readInt());
                probe.readInt();
                ClientHomeInfo probeHome = PacketTestSupport.readClientHome(probe);
                if (probeHome.homeId() != victimId) {
                    continue;
                }
                enemy = PacketTestSupport.parseEnemyHomeData(enemyPayload,
                        victim.account(), attacker.account(),
                        List.of(), List.of(),
                        List.of(new Slot(BARBARIAN, 2), new Slot(GIANT, 1)), List.of(), Map.of());
            }
            assertNotNull(enemy, "stored player within TH+-1 is eventually picked (30% chance per search)");
            assertEquals("Victim", enemy.owner().name());
            assertEquals(500_000, enemy.owner().gold());
            assertTrue(enemy.home().villageJson().contains("\"data\":1000001"));

            byte[] deploy = new ByteWriter()
                    .writeInt(600).writeInt(10).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                    .writeInt(600).writeInt(12).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                    .writeInt(600).writeInt(14).writeInt(10).writeInt(GIANT).writeUInt(0)
                    .toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(3, deploy));

            int goldBeforeBattle = attacker.account().gold();
            int elixirBeforeBattle = attacker.account().elixir();
            client.sendEncryptedFrame(GoHomeMessage.ID, new ByteWriter().writeInt(0).toByteArray());
            byte[] homePayload = client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(homePayload, attacker.account(),
                    List.of(), List.of(), Map.of());

            // TH1 loot row from townhall_levels.csv: 20% resources (cap 200000); dark loot starts at TH6.
            assertEquals(goldBeforeBattle + 100_000, home.avatar().gold(),
                    "100000 looted (20% of 500000) added to the post-search balance");
            assertEquals(elixirBeforeBattle + 80_000, home.avatar().elixir(),
                    "80000 looted (20% of 400000) added to the post-search balance");
            assertEquals(0, home.avatar().darkElixir(), "no dark elixir looted below TH6");
            assertTrue(attacker.account().trophies() > 0, "winner gains trophies");
            assertEquals(100, attacker.account().trophies() + victim.account().trophies(),
                    "trophies are transferred between attacker and defender");
            assertFalse(victim.account().trophies() >= 100, "defender loses trophies on defence loss");
        } finally {
            server.close();
        }
    }

    @Test
    void buyResources518RealLogDumpWithMove501AppliesPurchaseAndMovesBuilding() throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        long userId = 333_333L;
        String token = "token-518";
        store.login(userId, 0L, token, "ru-RU");

        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 45));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            PlayerState state = store.findPlayer(userId);
            assertNotNull(state);
            state.replaceAccount(state.account()
                    .withResources(198_357, 2_953, 3_582)
                    .withGems(15_107));

            // Verbatim real log batch CTick=1230: 17-byte 518 (gold fill) + 501 MoveBuilding 500000000
            // (Town Hall from starting_home.json; the original log moved 500000172).
            byte[] commands = HexFormat.of().parseHex(
                    "00000206" + "00958fb5" + "002dc6c1" + "00" + "0000046a"
                            + "000001f5" + "00000024" + "0000000c" + "1dcd6500" + "0000048e");
            byte[] payload = new ByteWriter()
                    .writeInt(1230).writeInt(0).writeInt(2).writeBytes(commands).toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, payload);

            // No 24101 for tick=1130; the next frame must be KeepAliveOk.
            client.sendKeepAliveAndExpectOk();

            assertEquals(10_000_000, state.account().gold(), "gold purchase fills storage (clamped by 10)");
            assertEquals(15_107 - 2_947, state.account().gems());
            Building moved = state.village().buildings().stream()
                    .filter(building -> building.id() == 500000000).findFirst().orElseThrow();
            assertEquals(36, moved.x(), "501 must stay aligned after the real 17-byte 518");
            assertEquals(12, moved.y());
        } finally {
            server.close();
        }
    }

    @Test
    void fullPhase1To4ProgressSurvivesImmediateSavesDisconnectAndFreshAccountStore() throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 939_393L;
        String token = "token-full-flow";
        Path file = playersDir.resolve(userId + ".json");
        int ammoBuildingId = -1;
        int queuedBarrackId = -1;
        try {
            try (TestClient client = new TestClient(port)) {
                client.handshake();
                client.sendLogin(userId, token, "ru-RU", sequence(24, 44));
                client.readLoginOk(userId, token, "RU", 8, 709, 16);
                client.readOwnHomeData(userId);

                PlayerState state = store.findPlayer(userId);
                assertNotNull(state);

                // Clean TH1 starter (C# starting_home_with_obstacles.json) has no Cannon or
                // Barracks yet: the tutorial builds them (500 + speed-up so the worker is free).
                assertTrue(state.village().buyBuilding(10, 10, 1_000_006));
                int firstBarrackId = state.village().buildings().stream()
                        .filter(building -> building.data().globalId() == 1_000_006)
                        .mapToInt(Building::id).max().orElseThrow();
                assertTrue(state.village().speedUpConstruction(firstBarrackId));
                assertTrue(state.village().buyBuilding(12, 12, 1_000_008));
                int firstCannonId = state.village().buildings().stream()
                        .filter(building -> building.data().globalId() == 1_000_008)
                        .mapToInt(Building::id).max().orElseThrow();
                assertTrue(state.village().speedUpConstruction(firstCannonId));
                state.replaceAccount(state.account().withResources(2_000, 2_000, 2_000));
                state.markDirty();

                List<Integer> barracks = new ArrayList<>();
                for (Building building : state.village().buildings()) {
                    if (building.data().globalId() == 1_000_006 && building.level() >= 0
                            && building.productionQueue() != null
                            && !building.productionQueue().isSpellForge()) {
                        barracks.add(building.id());
                    }
                    if (ammoBuildingId < 0 && building.data().globalId() == 1_000_008) {
                        ammoBuildingId = building.id();
                    }
                }
                assertTrue(barracks.size() >= 1, "tutorial Barracks is ready");
                assertTrue(ammoBuildingId >= 0, "tutorial Cannon is ready");
                queuedBarrackId = barracks.get(0);

                // 508: the starter barracks queues three Barbarians; immediate save must contain the queue.
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID,
                        executePayload(1, trainCommand(queuedBarrackId, BARBARIAN, 3, 0)));
                client.sendKeepAliveAndExpectOk();
                assertEquals(2000 - 3 * 25, state.account().elixir());
                Map<String, Object> afterTrain = readJson(file);
                assertEquals(state.account().elixir(),
                        Json.getInt(Json.getObject(afterTrain, "account"), "elixir", -1));
                assertTrue(hasQueuedUnit(Json.getObject(afterTrain, "village"), BARBARIAN, 3),
                        "508 must save unit_prod queue immediately");

                // 513: finish the queued Barbarians instantly so the test needs no real-time wait.
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID,
                        executePayload(1, new ByteWriter()
                                .writeInt(513).writeInt(queuedBarrackId).writeByte(0).writeInt(0)
                                .toByteArray()));
                client.sendKeepAliveAndExpectOk();
                assertEquals(3, state.unitCount(BARBARIAN), "513 completes all three Barbarians");

                // 10212: immediate save of the new name.
                client.sendEncryptedFrame(ChangeAvatarNameMessage.ID,
                        new ByteWriter().writeString("FullFlow").toByteArray());
                assertEquals("FullFlow", client.readAvatarNameChangeOk());
                assertEquals("FullFlow", Json.getObject(readJson(file), "account").get("name"),
                        "10212 must save the new name immediately");
                assertEquals("FullFlow", state.account().name());

                // Goblin mission: deploy one Barbarian, return home and receive reward + 3 stars.
                client.sendEncryptedFrame(AttackNpcMessage.ID,
                        new ByteWriter().writeInt(NPC_LEVEL_NPC1).toByteArray());
                client.decryptNextServerFrame(NpcDataMessage.ID);
                byte[] deployNpc = new ByteWriter()
                        .writeInt(600).writeInt(10).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                        .toByteArray();
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1, deployNpc));
                client.sendKeepAliveAndExpectOk();
                assertEquals(2, state.unitCount(BARBARIAN));
                client.sendEncryptedFrame(GoHomeMessage.ID, new ByteWriter().writeInt(0).toByteArray());
                client.decryptNextServerFrame(OwnHomeDataMessage.ID);
                assertEquals(3000, state.account().gold());
                assertEquals(3425, state.account().elixir());
                assertEquals(2, state.unitCount(BARBARIAN));
                assertEquals(3, state.npcProgress(2).stars());
                assertTrue(npcJsonHas(readJson(file), 2, 3, 1000, 1500),
                        "GoHome must save goblin mission stars and loot immediately");

                // Multiplayer search -> win -> GoHome applies loot/trophies and saves.
                byte[] search = new ByteWriter()
                        .writeInt(700).writeUInt(0).writeInt(0).writeInt(0)
                        .toByteArray();
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1, search));
                client.decryptNextServerFrame(EnemyHomeDataMessage.ID);
                int goldBeforeBattle = state.account().gold();
                int elixirBeforeBattle = state.account().elixir();
                int trophiesBefore = state.account().trophies();
                byte[] deployMp = new ByteWriter()
                        .writeInt(600).writeInt(10).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                        .writeInt(605).writeInt(12).writeInt(10).writeInt(28_000_000).writeInt(0)
                        .toByteArray();
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(2, deployMp));
                client.sendKeepAliveAndExpectOk();
                assertEquals(1, state.unitCount(BARBARIAN));
                client.sendEncryptedFrame(GoHomeMessage.ID, new ByteWriter().writeInt(0).toByteArray());
                client.decryptNextServerFrame(OwnHomeDataMessage.ID);
                assertTrue(state.account().gold() > goldBeforeBattle);
                assertTrue(state.account().elixir() > elixirBeforeBattle);
                assertTrue(state.account().trophies() > trophiesBefore);
                assertEquals(1, state.unitCount(BARBARIAN));
                assertEquals(1, state.account().attacksWon());
                assertEquals(0, state.account().attacksLost());

                // 508/509 immediate saves: queue Giant, cancel it, queue it again for reload.
                int elixirBeforeGiant = state.account().elixir();
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID,
                        executePayload(1, trainCommand(queuedBarrackId, GIANT, 1, 0)));
                client.sendKeepAliveAndExpectOk();
                assertEquals(elixirBeforeGiant - 250, state.account().elixir());
                assertTrue(hasQueuedUnit(Json.getObject(readJson(file), "village"), GIANT, 1),
                        "508 must save the new Giant queue immediately");
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID,
                        executePayload(1, cancelCommand(queuedBarrackId, GIANT, 1, 0)));
                client.sendKeepAliveAndExpectOk();
                assertEquals(elixirBeforeGiant, state.account().elixir());
                assertFalse(hasQueuedUnit(Json.getObject(readJson(file), "village"), GIANT, 1),
                        "509 must save the cancelled queue immediately");
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID,
                        executePayload(1, trainCommand(queuedBarrackId, GIANT, 1, 0)));
                client.sendKeepAliveAndExpectOk();
                assertTrue(hasQueuedUnit(Json.getObject(readJson(file), "village"), GIANT, 1));

                // Fields changed after the last immediate save are persisted on disconnect.
                state.setLeagueId(15);
                state.setClan(990_001L, 2);
                Building ammoBuilding = buildingById(state, ammoBuildingId);
                ammoBuilding.setAmmo(432);
                state.markDirty();
            }
            // Client disconnected: channelInactive must save the latest profile changes.
            waitForJson(file, root -> {
                Map<String, Object> account = Json.getObject(root, "account");
                return Json.getInt(account, "leagueId", -1) == 15
                        && Json.getLong(account, "clanId", -1) == 990_001L;
            });
        } finally {
            server.close();
        }

        PlayerState original = store.findPlayer(userId);
        assertNotNull(original);
        Account expectedAccount = original.account();
        Map<Integer, Integer> expectedUnits = original.units();
        Map<Integer, Integer> expectedSpells = original.spells();
        Map<Integer, Integer> expectedStars = original.npcStars();
        Map<Integer, PlayerState.NpcProgress> expectedNpc = original.npcProgressMap();
        assertEquals(1, expectedUnits.getOrDefault(BARBARIAN, 0));
        assertEquals(3, original.npcProgress(2).stars());
        assertEquals(15, expectedAccount.leagueId());
        assertEquals(990_001L, expectedAccount.clanId());
        assertEquals(2, expectedAccount.clanRole());

        Map<String, Object> persisted = readJson(file);
        Map<String, Object> accountMap = Json.getObject(persisted, "account");
        assertEquals("FullFlow", accountMap.get("name"));
        assertEquals(15, Json.getInt(accountMap, "leagueId", -1));
        assertEquals(1, Json.getInt(accountMap, "attacksWon", -1));
        assertEquals(0, Json.getInt(accountMap, "attacksLost", -1));
        assertEquals(990_001L, Json.getLong(accountMap, "clanId", -1));
        assertEquals(2, Json.getInt(accountMap, "clanRole", -1));
        assertEquals(432, Json.getInt(
                findBuildingJson(Json.getObject(persisted, "village"), ammoBuildingId), "ammo", -1));
        assertTrue(hasQueuedUnit(Json.getObject(persisted, "village"), GIANT, 1));
        assertTrue(npcJsonHas(persisted, 2, 3, 1000, 1500));
        Map<String, Object> armyMap = Json.getObject(persisted, "army");
        assertNotNull(armyMap);
        assertTrue(Json.getArray(armyMap, "units").size() >= 1);

        // Fresh AccountStore from scratch: every Phase 1-4 field is restored.
        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState loaded = reopened.loginPlayer(userId, 0L, null, "ru-RU");
        assertEquals(expectedAccount, loaded.account(), "full account profile must round-trip");
        assertEquals(expectedUnits, loaded.units());
        assertEquals(expectedSpells, loaded.spells());
        assertEquals(expectedStars, loaded.npcStars());
        assertEquals(expectedNpc, loaded.npcProgressMap());
        assertEquals(1, loaded.unitCount(BARBARIAN));
        assertEquals(3, loaded.npcProgress(2).stars());
        assertEquals(1000, loaded.npcProgress(2).lootedGold());
        assertEquals(1500, loaded.npcProgress(2).lootedElixir());
        assertEquals(expectedAccount.gold(), loaded.account().gold());
        assertEquals(expectedAccount.elixir(), loaded.account().elixir());
        assertEquals(expectedAccount.darkElixir(), loaded.account().darkElixir());
        assertEquals(expectedAccount.trophies(), loaded.account().trophies());
        assertEquals(15, loaded.account().leagueId());
        assertEquals(1, loaded.account().attacksWon());
        assertEquals(990_001L, loaded.account().clanId());
        assertEquals(2, loaded.account().clanRole());
        assertEquals("FullFlow", loaded.account().name());

        Building loadedAmmo = buildingById(loaded, ammoBuildingId);
        assertEquals(432, loadedAmmo.ammo());
        Building loadedBarrack = buildingById(loaded, queuedBarrackId);
        assertEquals(1, loadedBarrack.productionQueue().slots().size());
        assertEquals(GIANT, loadedBarrack.productionQueue().slots().get(0).unitId());
        assertEquals(1, loadedBarrack.productionQueue().slots().get(0).count());
        assertTrue(loadedBarrack.productionQueue().hasTimer(), "training timer survives reload");
        assertEquals(original.village().buildings().size(), loaded.village().buildings().size());
        assertEquals(original.village().obstacles().size(), loaded.village().obstacles().size());
        assertEquals(original.village().traps().size(), loaded.village().traps().size());
        assertEquals(original.village().decos().size(), loaded.village().decos().size());
    }

    private static Building buildingById(PlayerState player, int buildingId) {
        for (Building building : player.village().buildings()) {
            if (building.id() == buildingId) {
                return building;
            }
        }
        throw new AssertionError("Building not found: " + buildingId);
    }

    private static byte[] trainCommand(int buildingId, int unitType, int count, int slotId) {
        return new ByteWriter()
                .writeInt(508)
                .writeInt(buildingId)
                .writeUInt(0) // slotId2
                .writeInt(unitType)
                .writeInt(count)
                .writeUInt(slotId)
                .writeInt(600) // Tick
                .toByteArray();
    }

    private static byte[] cancelCommand(int buildingId, int unitType, int count, int slotId) {
        return new ByteWriter()
                .writeInt(509)
                .writeInt(buildingId)
                .writeInt(0)
                .writeInt(unitType)
                .writeInt(count)
                .writeInt(slotId)
                .writeInt(0)
                .toByteArray();
    }

    private static Map<String, Object> readJson(Path file) {
        try {
            return Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void waitForJson(Path file, Predicate<Map<String, Object>> condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (Files.isRegularFile(file)) {
                try {
                    if (condition.test(readJson(file))) {
                        return;
                    }
                } catch (RuntimeException ignored) {
                    // File may still be atomically replaced; retry.
                }
            }
            Thread.sleep(50L);
        }
        throw new AssertionError("Player file did not reach expected state: " + file);
    }

    private static boolean hasQueuedUnit(Map<String, Object> village, int unitId, int minCount) {
        List<Object> buildings = Json.getArray(village, "buildings");
        if (buildings == null) {
            return false;
        }
        for (Object element : buildings) {
            Map<String, Object> building = Json.asObject(element);
            Map<String, Object> unitProd = Json.getObject(building, "unit_prod");
            List<Object> slots = unitProd == null ? null : Json.getArray(unitProd, "slots");
            if (slots == null) {
                continue;
            }
            for (Object slotElement : slots) {
                Map<String, Object> slot = Json.asObject(slotElement);
                if (slot != null && Json.getInt(slot, "id", -1) == unitId
                        && Json.getInt(slot, "cnt", 0) >= minCount) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean npcJsonHas(Map<String, Object> root, int index, int stars, int gold, int elixir) {
        Map<String, Object> npc = Json.getObject(root, "npc");
        List<Object> levels = npc == null ? null : Json.getArray(npc, "levels");
        if (levels == null) {
            return false;
        }
        for (Object element : levels) {
            Map<String, Object> entry = Json.asObject(element);
            if (entry != null
                    && Json.getInt(entry, "index", -1) == index
                    && Json.getInt(entry, "stars", -1) == stars
                    && Json.getInt(entry, "gold", -1) == gold
                    && Json.getInt(entry, "elixir", -1) == elixir) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> findBuildingJson(Map<String, Object> village, int buildingId) {
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> building = Json.asObject(element);
            if (building != null && Json.getInt(building, "id", -1) == buildingId) {
                return building;
            }
        }
        throw new AssertionError("Building not found in JSON: " + buildingId);
    }

    private static byte[] executePayload(int count, byte[] commands) {
        return new ByteWriter()
                .writeInt(100) // CTick
                .writeInt(0)   // checksum
                .writeInt(count)
                .writeBytes(commands)
                .toByteArray();
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = BattleFlowIntegrationTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "classpath resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
