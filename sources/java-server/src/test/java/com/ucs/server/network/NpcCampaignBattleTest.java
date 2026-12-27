package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.BuildingData;
import com.ucs.server.data.GameData.TrapData;
import com.ucs.server.game.BattleSession;
import com.ucs.server.game.NpcCampaign;
import com.ucs.server.game.ProceduralBaseGenerator;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.packets.EnemyHomeDataMessage;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.packets.GoHomeMessage;
import com.ucs.server.packets.NpcDataMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.EnemyHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.Slot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Native-client battle validation for all 50 goblin campaign maps and procedural
 * multiplayer targets for TH1..TH11, including the full 700 -> 24107 -> 600 -> 14101 cycle.
 */
class NpcCampaignBattleTest {

    private static final long START = 1_800_000_000L;
    private static final int BARBARIAN = 4_000_000;
    private static final String MINIMAL_VILLAGE = """
            {"exp_ver":1,"buildings":[],"obstacles":[],"traps":[],"decos":[]}
            """;

    static IntStream goblinLevels() {
        return IntStream.rangeClosed(17_000_000, 17_000_049);
    }

    @ParameterizedTest(name = "goblin level {0} -> 24133")
    @MethodSource("goblinLevels")
    void npcData24133EncodesEveryGoblinLevelWithValidNativeJson(int levelId) {
        GameData data = GameData.getDefault();
        int index = NpcCampaign.indexForLevelId(levelId);
        assertTrue(index >= 0 && data.npc(index) != null, "npc row for " + levelId);
        String villageJson = NpcCampaign.levelJson(index, data);
        assertNotNull(villageJson, "map JSON for " + levelId);
        assertFalse(villageJson.isBlank());

        validateNpcMap(data, Json.parseObject(villageJson), levelId);

        MutableClock clock = new MutableClock(START);
        Account account = Account.starter(2_000_000L + index, "tok-" + levelId, "EN");
        PlayerState player = PlayerState.starter(account, MINIMAL_VILLAGE, data, clock);
        BattleSession session = new BattleSession(player);
        BattleSession.NpcEncounter encounter = session.startNpc(levelId);
        assertNotNull(encounter, "BattleSession accepts goblin level " + levelId);
        assertEquals(villageJson, encounter.villageJson());

        long lastTick = START + 123;
        byte[] payload = NpcDataMessage.encode(player, levelId, encounter.villageJson(), lastTick);
        ByteReader reader = new ByteReader(payload);
        assertEquals(0, reader.readInt());
        assertEquals((int) lastTick, Integer.toUnsignedLong(reader.readInt()));
        PacketTestSupport.ClientHomeInfo home = PacketTestSupport.readClientHome(reader);
        PacketTestSupport.ParsedAvatar parsedAvatar = PacketTestSupport.parseAvatarDynamic(
                reader, List.of(), List.of(), Map.of());
        assertEquals(levelId, reader.readInt(), "trailing LevelId");
        assertTrue(reader.endOfStream(), "NpcData payload has unconsumed bytes");

        assertEquals(levelId, home.homeId(), "ClientHome.Id is the NPC level id");
        assertTrue(home.homeId() != account.userId(),
                "NPC ClientHome.Id must not collide with attacker id");
        assertEquals(player.shieldTime(), home.shieldTime());
        assertEquals(player.protectionTime(), home.protectionTime());
        assertEquals(0, home.timeout());
        assertEquals(villageJson, home.villageJson());
        assertEquals(levelId, parsedAvatar.info().userId(),
                "NPC ClientAvatar.UserId is the level id");
        assertEquals(levelId, parsedAvatar.info().currentHomeId(),
                "NPC ClientAvatar.CurrentHomeId is the level id");
        assertTrue(parsedAvatar.info().userId() != account.userId(),
                "NPC avatar id must not collide with attacker id");
        assertEquals(encounter.npc().name(), parsedAvatar.info().name(),
                "NPC avatar name comes from npcs.csv");
    }

    @Test
    void allFiftyGoblinMapsContainValidDefensesAndNoDuplicateIds() {
        GameData data = GameData.getDefault();
        Set<Integer> allDefenseTypes = Set.of(1_000_008, 1_000_009, 1_000_011, 1_000_012,
                1_000_013, 1_000_019);
        Set<Integer> seenDefenseTypes = new HashSet<>();
        for (int levelId = 17_000_000; levelId <= 17_000_049; levelId++) {
            int index = NpcCampaign.indexForLevelId(levelId);
            Map<String, Object> root = Json.parseObject(NpcCampaign.levelJson(index, data));
            validateNpcMap(data, root, levelId);
            for (Object element : Json.getArray(root, "buildings")) {
                int dataId = Json.getInt(Json.asObject(element), "data", 0);
                if (allDefenseTypes.contains(dataId)) {
                    seenDefenseTypes.add(dataId);
                }
            }
        }
        assertEquals(allDefenseTypes, seenDefenseTypes,
                "campaign exercises every defense family (cannons, archers, mortars, tesla)");
    }

    @ParameterizedTest(name = "TH{0} generated base -> 24107")
    @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11})
    void enemyHomeData24107EncodesGeneratedBaseForEveryTownHall(int displayedTH) {
        GameData data = GameData.getDefault();
        ProceduralBaseGenerator.GeneratedBase base = ProceduralBaseGenerator.generateForTownHall(
                displayedTH, 777_000L + displayedTH, 200, new Random(10_000L + displayedTH));

        Map<String, Object> root = Json.parseObject(base.villageJson());
        validateGeneratedBase(data, root, displayedTH);

        int internalTH = displayedTH - 1;
        Account attackerAccount = Account.starter(3_000_000L + displayedTH, "tok", "EN")
                .withTownHallLevel(internalTH);
        PlayerState attacker = PlayerState.starter(attackerAccount, MINIMAL_VILLAGE, data,
                new MutableClock(START));
        attacker.addTroop(BARBARIAN, 2);

        Account owner = base.account();
        long lastTick = START + 456;
        BattleSession.BattleTarget target = new BattleSession.BattleTarget(
                owner.userId(), owner.name(), owner.townHallLevel(), owner.region(), owner,
                base.villageJson(), lastTick, 0, 0, Map.of(), Map.of(), null);
        byte[] payload = EnemyHomeDataMessage.encode(target, attacker);

        EnemyHomeInfo info = PacketTestSupport.parseEnemyHomeData(
                payload, owner, attacker.account(), List.of(), List.of(),
                List.of(new Slot(BARBARIAN, 2)), List.of(), Map.of());
        assertEquals(100, info.delaySeconds());
        assertEquals(-1, info.secondField());
        assertEquals(lastTick, info.ownerLastTick());
        assertEquals(owner.userId(), info.home().homeId());
        assertTrue(info.home().homeId() != attacker.account().userId(),
                "EnemyHomeData ClientHome.Id must not collide with attacker id");
        assertEquals(owner.userId(), info.owner().userId());
        assertTrue(info.owner().userId() != attacker.account().userId(),
                "EnemyAvatar.UserId must not collide with attacker id");
        assertEquals(attacker.account().userId(), info.visitor().userId());
        assertEquals(0, info.home().shieldTime());
        assertEquals(0, info.home().protectionTime());
        assertEquals(0, info.home().timeout());
        assertEquals(base.villageJson(), info.home().villageJson());
        assertEquals(owner.userId(), info.owner().userId());
        assertEquals(owner.name(), info.owner().name());
        assertEquals(attacker.account().userId(), info.visitor().userId());
        assertEquals(3, info.mode());
        assertEquals(0, info.trailingInt());
        assertEquals(0, info.trailingByte());
    }

    @Test
    void fullMultiplayerCycle700To24107To600To14101WorksForAllTownHalls(@TempDir Path tempDir)
            throws Exception {
        for (int displayedTH = 1; displayedTH <= 11; displayedTH++) {
            AccountStore store = AccountStore.open(tempDir.resolve("players-" + displayedTH));
            int port = findFreePort();
            NetworkServer server = new NetworkServer(
                    new ServerConfig(port, "8.709.16", 10, false), store);
            server.start();
            long userId = 4_000_000L + displayedTH;
            String token = "token-mp-" + displayedTH;
            try (TestClient client = new TestClient(port)) {
                client.handshake();
                client.sendLogin(userId, token, "ru-RU", sequence(24, 60 + displayedTH * 3));
                client.readLoginOk(userId, token, "RU", 8, 709, 16);
                client.readOwnHomeData(userId);

                PlayerState state = store.findPlayer(userId);
                assertNotNull(state);
                state.setTownHallLevel(displayedTH - 1);
                state.addTroop(BARBARIAN, 2);

                byte[] search = new ByteWriter()
                        .writeInt(700).writeUInt(0).writeInt(0).writeInt(0)
                        .toByteArray();
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID, buildFrame(1, search));

                byte[] enemyPayload = client.decryptNextServerFrame(EnemyHomeDataMessage.ID);
                ByteReaderProbe probe = probeEnemyHome(enemyPayload);
                EnemyHomeInfo enemy = PacketTestSupport.parseEnemyHomeData(
                        enemyPayload, probe.ownerAccount, state.account(),
                        List.of(), List.of(), List.of(new Slot(BARBARIAN, 2)), List.of(), Map.of());
                assertEquals(100, enemy.delaySeconds());
                assertEquals(-1, enemy.secondField());
                assertEquals(3, enemy.mode());
                assertEquals(0, enemy.trailingInt());
                assertEquals(0, enemy.trailingByte());
                assertEquals(0, enemy.home().timeout());
                assertTrue(enemy.home().homeId() != state.account().userId(),
                        "EnemyHomeData ClientHome.Id must not collide with attacker id");
                assertTrue(enemy.owner().userId() != state.account().userId(),
                        "EnemyAvatar.UserId must not collide with attacker id");

                Map<String, Object> enemyRoot = Json.parseObject(enemy.home().villageJson());
                validateGeneratedBase(GameData.getDefault(), enemyRoot,
                        enemy.owner().townHallLevel() + 1);
                assertTrue(Math.abs(enemy.owner().townHallLevel() - (displayedTH - 1)) <= 1,
                        "opponent TH within attacker TH +-1");

                byte[] deploy = new ByteWriter()
                        .writeInt(600).writeInt(10).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                        .writeInt(600).writeInt(12).writeInt(10).writeInt(BARBARIAN).writeUInt(0)
                        .writeInt(605).writeInt(14).writeInt(10).writeInt(28_000_000).writeInt(0)
                        .toByteArray();
                client.sendEncryptedFrame(ExecuteCommandsMessage.ID, buildFrame(3, deploy));
                client.sendKeepAliveAndExpectOk();

                int goldBefore = state.account().gold();
                int elixirBefore = state.account().elixir();
                int trophiesBefore = state.account().trophies();
                client.sendEncryptedFrame(GoHomeMessage.ID,
                        new ByteWriter().writeInt(0).toByteArray());

                byte[] homePayload = client.decryptNextServerFrame(OwnHomeDataMessage.ID);
                OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(
                        homePayload, state.account(), List.of(), List.of(), Map.of());
                assertTrue(home.avatar().gold() > goldBefore,
                        "TH" + displayedTH + " 3-star win adds looted gold");
                assertTrue(home.avatar().elixir() > elixirBefore,
                        "TH" + displayedTH + " 3-star win adds looted elixir");
                assertTrue(state.account().trophies() > trophiesBefore,
                        "TH" + displayedTH + " 3-star win adds trophies");
            } finally {
                server.close();
            }
        }
    }

    private record ByteReaderProbe(Account ownerAccount) {
    }

    private static ByteReaderProbe probeEnemyHome(byte[] payload) {
        com.ucs.server.protocol.ByteReader reader = new com.ucs.server.protocol.ByteReader(payload);
        assertEquals(100, reader.readInt());
        assertEquals(-1, reader.readInt());
        reader.readInt();
        PacketTestSupport.readClientHome(reader);
        PacketTestSupport.ParsedAvatar owner =
                PacketTestSupport.parseAvatarDynamic(reader, List.of(), List.of(), Map.of());
        return new ByteReaderProbe(owner.account());
    }

    private static byte[] buildFrame(int count, byte[] commands) {
        return new ByteWriter()
                .writeInt(100).writeInt(0).writeInt(count).writeBytes(commands).toByteArray();
    }

    private static void validateNpcMap(GameData data, Map<String, Object> root, int levelId) {
        assertNotNull(root, "NPC JSON root for " + levelId);
        List<Object> buildings = Json.getArray(root, "buildings");
        assertNotNull(buildings, "buildings for " + levelId);
        assertFalse(buildings.isEmpty(), "NPC buildings non-empty for " + levelId);
        Set<Integer> ids = new HashSet<>();
        int townHalls = 0;
        for (Object element : buildings) {
            Map<String, Object> entry = Json.asObject(element);
            int dataId = Json.getInt(entry, "data", 0);
            BuildingData type = data.building(dataId);
            assertNotNull(type, "unknown building data " + dataId + " in level " + levelId);
            int id = Json.getInt(entry, "id", -1);
            assertTrue(id > 0, "building id present in level " + levelId);
            assertTrue(ids.add(id), "duplicate id " + id + " in level " + levelId);
            int lvl = Json.getInt(entry, "lvl", -99);
            assertTrue(lvl >= 0, "negative building level in level " + levelId);
            int x = Json.getInt(entry, "x", -99);
            int y = Json.getInt(entry, "y", -99);
            assertTrue(x >= 0 && y >= 0 && x < 44 && y < 44,
                    "building position in level " + levelId);
            if (dataId == 1_000_001) {
                townHalls++;
            }
        }
        assertEquals(1, townHalls, "exactly one Town Hall in level " + levelId);

        List<Object> traps = Json.getArray(root, "traps");
        if (traps != null) {
            for (Object element : traps) {
                Map<String, Object> entry = Json.asObject(element);
                int dataId = Json.getInt(entry, "data", 0);
                TrapData type = data.trap(dataId);
                assertNotNull(type, "unknown trap " + dataId + " in level " + levelId);
                assertTrue(ids.add(Json.getInt(entry, "id", -1)));
                assertTrue(Json.getInt(entry, "lvl", -1) >= 0);
            }
        }
        List<Object> obstacles = Json.getArray(root, "obstacles");
        if (obstacles != null) {
            for (Object element : obstacles) {
                Map<String, Object> entry = Json.asObject(element);
                int dataId = Json.getInt(entry, "data", 0);
                assertNotNull(data.obstacle(dataId), "unknown obstacle " + dataId);
                assertTrue(ids.add(Json.getInt(entry, "id", -1)));
            }
        }
        List<Object> decos = Json.getArray(root, "decos");
        if (decos != null) {
            for (Object element : decos) {
                Map<String, Object> entry = Json.asObject(element);
                int dataId = Json.getInt(entry, "data", 0);
                assertNotNull(data.deco(dataId), "unknown deco " + dataId);
                assertTrue(ids.add(Json.getInt(entry, "id", -1)));
            }
        }
    }

    private static void validateGeneratedBase(GameData data, Map<String, Object> root,
                                              int displayedTH) {
        assertNotNull(Json.getArray(root, "buildings"), "buildings array");
        assertNotNull(Json.getArray(root, "traps"), "traps array");
        assertNotNull(Json.getArray(root, "obstacles"), "obstacles array");
        assertNotNull(Json.getArray(root, "decos"), "decos array");
        Set<Integer> ids = new HashSet<>();
        Map<Integer, Integer> counts = new HashMap<>();
        int townHalls = 0;
        List<Object> buildings = Json.getArray(root, "buildings");
        for (Object element : buildings) {
            Map<String, Object> entry = Json.asObject(element);
            int dataId = Json.getInt(entry, "data", 0);
            BuildingData type = data.building(dataId);
            assertNotNull(type, "unknown generated building " + dataId);
            int id = Json.getInt(entry, "id", -1);
            assertTrue(id >= 500_000_000 && ids.add(id), "valid unique building id");
            int level = Json.getInt(entry, "lvl", -99);
            assertTrue(level >= 0, "non-negative level for " + type.name());
            if (dataId == 1_000_001) {
                townHalls++;
                assertEquals(displayedTH - 1, level);
            } else {
                assertTrue(level <= type.maxLevelForTownHall(displayedTH),
                        "level cap for " + type.name() + " TH" + displayedTH);
            }
            int x = Json.getInt(entry, "x", -99);
            int y = Json.getInt(entry, "y", -99);
            assertTrue(x >= 2 && y >= 2 && x + type.width() - 1 <= 41
                    && y + type.height() - 1 <= 41, "in-bounds placement");
            if (type.hasUnitStorage() && !type.bunker()) {
                assertTrue(entry.containsKey("units"), "units field for " + type.name());
                assertEquals(type.isSpellForge() ? 1 : 0,
                        Json.getInt(entry, "storage_type", -1));
                assertNotNull(Json.getArray(entry, "units"));
            }
            if (type.hasUnitProduction()) {
                Map<String, Object> unitProd = Json.getObject(entry, "unit_prod");
                assertNotNull(unitProd, "unit_prod field for " + type.name());
                assertEquals(type.isSpellForge() ? 1 : 0,
                        Json.getInt(unitProd, "unit_type", -1));
            }
            if (type.combat()) {
                assertTrue(entry.containsKey("ammo"), "ammo for " + type.name());
                assertTrue(entry.containsKey("attack_mode"));
                assertTrue(entry.containsKey("attack_mode_war"));
                assertTrue(entry.containsKey("aim_angle"));
                assertTrue(entry.containsKey("aim_angle_war"));
            } else if (type.ammoCount() > 0) {
                assertEquals(type.ammoCount(), Json.getInt(entry, "ammo", -1));
            }
            counts.merge(dataId, 1, Integer::sum);
        }
        assertEquals(1, townHalls, "one Town Hall");

        for (Object element : Json.getArray(root, "traps")) {
            Map<String, Object> entry = Json.asObject(element);
            int dataId = Json.getInt(entry, "data", 0);
            TrapData type = data.trap(dataId);
            assertNotNull(type, "unknown generated trap " + dataId);
            assertTrue(ids.add(Json.getInt(entry, "id", -1)), "unique trap id");
            int level = Json.getInt(entry, "lvl", -99);
            assertTrue(level >= 0 && level <= type.maxLevelForTownHall(displayedTH));
        }

        assertTrue(counts.getOrDefault(1_000_008, 0) >= 1, "Cannon present TH" + displayedTH);
        if (displayedTH >= 3) {
            assertTrue(counts.getOrDefault(1_000_013, 0) >= 1, "Mortar present TH" + displayedTH);
        }
        if (displayedTH >= 7) {
            assertTrue(counts.getOrDefault(1_000_019, 0) >= 1, "Tesla present TH" + displayedTH);
        }
        if (displayedTH >= 9) {
            assertTrue(counts.getOrDefault(1_000_021, 0) >= 1, "X-Bow present TH" + displayedTH);
        }
        if (displayedTH >= 10) {
            assertTrue(counts.getOrDefault(1_000_027, 0) >= 1, "Inferno present TH" + displayedTH);
        }
    }
}
