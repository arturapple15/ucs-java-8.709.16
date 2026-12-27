package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerRepository;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ClientHome;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import com.ucs.server.testsupport.PacketTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopSyncTest {

    private static final long START = 1_800_000_000L;
    private static final int TOWN_HALL = 500_000_000;
    private static final int GOLD_MINE = 500_000_010;
    private static final int BARRACK = 500_000_020;
    private static final int SPELL_FORGE = 500_000_030;

    private static final String SHOP_VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000000,"id":500000002,"lvl":0,"x":10,"y":10,"units":[]},
                {"data":1000004,"id":500000010,"lvl":11,"x":5,"y":5,"production":{"t_lastClick":"2027-01-15T08:00:00Z"}},
                {"data":1000006,"id":500000020,"lvl":9,"x":6,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000020,"id":500000030,"lvl":4,"x":7,"y":5,"unit_prod":{"unit_type":1}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    @TempDir
    Path tempDir;

    private MutableClock clock;
    private PlayerState player;

    private void setUp(String villageJson) {
        clock = new MutableClock(START);
        String json = villageJson.replace("2027-01-15T08:00:00Z",
                Instant.ofEpochSecond(START - 3600).toString());
        Account account = Account.starter(77L, "token", "EN")
                .withResources(20_000, 100_000, 5_000)
                .withGems(15_000);
        player = PlayerState.starter(account, json, GameData.getDefault(), clock);
    }

    private void setUp() {
        setUp(SHOP_VILLAGE_JSON);
    }

    private static byte[] frame(int count, byte[] commandBytes) {
        return new ByteWriter().writeInt(100).writeInt(0).writeInt(count)
                .writeBytes(commandBytes).toByteArray();
    }

    private CommandDispatcher.Result process(byte[] commands, int count) {
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(count, commands)), player);
        assertEquals(count, result.processed());
        return result;
    }

    private Building building(int id) {
        return player.village().buildings().stream()
                .filter(building -> building.id() == id).findFirst().orElseThrow();
    }

    private static Map<String, Object> findBuildingJson(String villageJson, int id) {
        Map<String, Object> root = Json.parseObject(villageJson);
        for (Object element : Json.getArray(root, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return null;
    }

    private static Map<String, Object> findTrapJson(String villageJson, int id) {
        Map<String, Object> root = Json.parseObject(villageJson);
        for (Object element : Json.getArray(root, "traps")) {
            Map<String, Object> map = Json.asObject(element);
            if (Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return null;
    }

    @Test
    void shield590PurchaseDeductsGemsSetsShieldTimeAndPersists() throws Exception {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(590).writeInt(20_000_001).writeInt(812) // Shield 1D
                .toByteArray();

        process(commands, 1);

        assertEquals(15_000 - 100, player.account().gems());
        assertEquals(86_400, player.shieldTime());
        assertEquals(0, player.protectionTime());
        assertEquals(START, player.shieldTimestamp());

        // OwnHomeData encodes remaining shield time in ClientHome (not ClientAvatar).
        byte[] payload = OwnHomeDataMessage.encode(player, START + 3_600, 7_200);
        ByteReader reader = new ByteReader(payload);
        assertEquals(0, reader.readInt());
        assertEquals(-1, reader.readInt());
        reader.readInt();
        PacketTestSupport.ClientHomeInfo home = PacketTestSupport.readClientHome(reader);
        assertEquals(86_400 - 3_600, home.shieldTime());
        assertEquals(0, home.protectionTime());

        // Save/reload keeps the shield and its timestamp/value.
        PlayerRepository repository = new PlayerRepository(tempDir, GameData.getDefault(), clock);
        repository.save(player);
        PlayerState loaded = repository.load(77L).orElseThrow();
        loaded.refreshShieldTimes(START + 3_600);
        assertEquals(86_400 - 3_600, loaded.shieldTime());

        // Command 534 CancelShield clears both remaining and value.
        clock.advance(10);
        byte[] cancel = new ByteWriter().writeInt(534).writeInt(1000).toByteArray();
        process(cancel, 1);
        assertEquals(0, player.shieldTime());
        assertEquals(0, player.shieldTimestamp());
    }

    @Test
    void shield522GuardUsesProtectionTimePerReferenceAndExtendsActiveGuard() {
        setUp();
        byte[] guard = new ByteWriter()
                .writeInt(522).writeInt(20_000_000).writeInt(812)
                .toByteArray();
        process(guard, 1);

        assertEquals(15_000 - 10, player.account().gems());
        assertEquals(0, player.shieldTime());
        assertEquals(7_200, player.protectionTime());
        assertEquals(START, player.protectionTimestamp());

        clock.advance(1_000);
        byte[] secondGuard = new ByteWriter()
                .writeInt(522).writeInt(20_000_000).writeInt(900)
                .toByteArray();
        process(secondGuard, 1);

        assertEquals(15_000 - 20, player.account().gems());
        assertEquals(7_200 - 1_000 + 7_200, player.protectionTime());
        assertEquals(START + 1_000, player.protectionTimestamp());
    }

    @Test
    void command590RealEventsSeenLogIsNoOpAndKeepsBatchAligned() {
        setUp();
        // Real client log: 590 | 0x6b27f1d9 (event id/timestamp) | 0x0000032c (812)
        // followed by 501 MoveBuilding Town Hall to (11, 12).
        byte[] commands = new ByteWriter()
                .writeInt(590).writeInt(0x6b27f1d9).writeInt(812)
                .writeInt(501).writeInt(11).writeInt(12).writeInt(TOWN_HALL).writeUInt(0)
                .toByteArray();

        process(commands, 2);

        assertEquals(15_000, player.account().gems(), "unknown 590 event id must not buy a shield");
        assertEquals(0, player.shieldTime());
        assertEquals(0, player.protectionTime());
        assertEquals(11, building(TOWN_HALL).x());
        assertEquals(12, building(TOWN_HALL).y());
    }

    @Test
    void boost526ChargesBoostCostSetsBoostJsonAndDoublesResourceProduction() {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(526).writeInt(1).writeInt(GOLD_MINE)
                .toByteArray();

        process(commands, 1);

        // Gold Mine lvl 11 BoostCost = 10 gems, 1440 minutes, multiplier 2.
        assertEquals(15_000 - 10, player.account().gems());
        Building mine = building(GOLD_MINE);
        assertTrue(mine.isBoostActiveAt(START));
        assertEquals(START + 1_440 * 60, mine.boostEndSeconds());

        Map<String, Object> saved = findBuildingJson(player.village().toJson(), GOLD_MINE);
        assertEquals(1_440 * 60, Json.getInt(saved, "boost_t", -1));
        assertNotNull(saved.get("boost_endTime"));

        // One hour at 3500/h * 2 = 7000 gold (storage max 200000).
        assertTrue(player.village().collectResources(GOLD_MINE));
        assertEquals(20_000 + 7_000, player.account().gold());

        // After boost expiry the multiplier no longer applies and boost fields disappear.
        clock.advance(1_440 * 60 + 1);
        player.village().tick();
        Map<String, Object> expired = findBuildingJson(player.village().toJson(), GOLD_MINE);
        assertNull(expired.get("boost_t"));
    }

    @Test
    void boost526SpeedsBarracksAndSpellTraining() {
        setUp();
        byte[] boosts = new ByteWriter()
                .writeInt(526).writeInt(2).writeInt(BARRACK).writeInt(SPELL_FORGE)
                .toByteArray();
        process(boosts, 1);
        // Barrack lvl 9 BoostCost 5 + Spell Forge lvl 4 BoostCost 5.
        assertEquals(15_000 - 10, player.account().gems());
        assertTrue(building(BARRACK).isBoostActiveAt(START));
        assertEquals(START + 60 * 60, building(BARRACK).boostEndSeconds());

        byte[] trainTroop = new ByteWriter()
                .writeInt(508).writeInt(BARRACK).writeUInt(0).writeInt(4_000_000)
                .writeInt(1).writeUInt(0).writeInt(600)
                .writeInt(508).writeInt(SPELL_FORGE).writeUInt(0).writeInt(26_000_000)
                .writeInt(1).writeUInt(0).writeInt(600)
                .toByteArray();
        process(trainTroop, 2);

        // Barbarian 20s / 4 = 5s, first-unit timer -1 => 4s.
        assertEquals(START + 4, building(BARRACK).productionQueue().trainingEnd());
        // Lightning 360s / 4 = 90s, first-unit timer -1 => 89s.
        assertEquals(START + 89, building(SPELL_FORGE).productionQueue().trainingEnd());

        clock.advance(4);
        player.village().tick();
        assertEquals(1, player.unitCount(4_000_000));
        clock.advance(85);
        player.village().tick();
        assertEquals(1, player.spellCount(26_000_000));
    }

    @Test
    void boost526SkipsWhenNotEnoughGems() {
        setUp();
        player.replaceAccount(player.account().withGems(5));
        byte[] boosts = new ByteWriter()
                .writeInt(526).writeInt(1).writeInt(GOLD_MINE)
                .toByteArray();
        process(boosts, 1);
        assertEquals(5, player.account().gems());
        assertFalse(building(GOLD_MINE).isBoostActiveAt(START));
    }

    @Test
    void buyTrap510BuysAllTrapTypesDeductsGoldAndPersists() throws Exception {
        setUp();
        byte[] commands = new ByteWriter()
                // Mine 400 gold, Ejector 2000 gold, AirTrap 4000 gold, Halloweenskels 6000 gold
                .writeInt(510).writeInt(1).writeInt(2).writeInt(12_000_000).writeUInt(0)
                .writeInt(510).writeInt(3).writeInt(4).writeInt(12_000_001).writeUInt(0)
                .writeInt(510).writeInt(5).writeInt(6).writeInt(12_000_005).writeUInt(0)
                .writeInt(510).writeInt(7).writeInt(8).writeInt(12_000_008).writeUInt(0)
                .toByteArray();

        CommandDispatcher.Result result = process(commands, 4);
        assertTrue(result.immediateSaveRequested());
        assertEquals(20_000 - 400 - 2_000 - 4_000 - 6_000, player.account().gold());
        assertEquals(4, player.village().traps().size());
        List<Trap> traps = player.village().traps();
        assertEquals(12_000_000, traps.get(0).dataId());
        assertEquals(12_000_001, traps.get(1).dataId());
        assertEquals(12_000_005, traps.get(2).dataId());
        assertEquals(12_000_008, traps.get(3).dataId());
        for (int i = 0; i < traps.size(); i++) {
            assertEquals(504_000_000 + i, traps.get(i).id());
            assertEquals(0, traps.get(i).level());
            assertFalse(traps.get(i).isConstructing(), "level-0 trap build time is 0");
        }
        assertEquals(1, traps.get(0).x());
        assertEquals(8, traps.get(3).y());

        String json = player.village().toJson();
        Map<String, Object> trapJson = findTrapJson(json, 504_000_003);
        assertNotNull(trapJson);
        assertEquals(12_000_008, Json.getInt(trapJson, "data", -1));
        assertEquals(0, Json.getInt(trapJson, "lvl", -1));
        assertFalse(trapJson.containsKey("const_t"));

        PlayerRepository repository = new PlayerRepository(tempDir, GameData.getDefault(), clock);
        repository.save(player);
        PlayerState loaded = repository.load(77L).orElseThrow();
        assertEquals(4, loaded.village().traps().size());
        assertEquals(12_000_008, loaded.village().traps().get(3).dataId());
    }

    @Test
    void buyTrap510RejectsWithoutEnoughGold() {
        setUp();
        player.replaceAccount(player.account().withResources(100, 100_000, 5_000));
        byte[] commands = new ByteWriter()
                .writeInt(510).writeInt(1).writeInt(2).writeInt(12_000_001).writeUInt(0)
                .toByteArray();
        process(commands, 1);
        assertEquals(100, player.account().gold());
        assertTrue(player.village().traps().isEmpty());
    }

    @Test
    void buyDeco512DeductsDiamondsForGemDecoration() {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(512).writeInt(9).writeInt(10).writeInt(18_000_000).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = process(commands, 1);
        assertTrue(result.immediateSaveRequested());
        assertEquals(15_000 - 500, player.account().gems(), "Barbarian Statue costs 500 gems");
        assertEquals(1, player.village().decos().size());
        assertEquals(18_000_000, player.village().decos().get(0).dataId());
        assertEquals(506_000_000, player.village().decos().get(0).id());
        assertEquals(9, player.village().decos().get(0).x());
        assertEquals(10, player.village().decos().get(0).y());
    }
}
