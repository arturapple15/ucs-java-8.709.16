package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerRepository;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LabUpgradeCommandsTest {

    private static final long START = 1_800_000_000L;
    private static final int TH = 500_000_000;
    private static final int BARRACK = 500_000_010;
    private static final int LAB = 500_000_012;
    private static final int SPELL_FORGE = 500_000_109;
    private static final int MINI_SPELL_FACTORY = 500_000_110;
    private static final int BARBARIAN = 4_000_000;
    private static final int LIGHTNING = 26_000_000;
    private static final int HEALING = 26_000_001;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000006,"id":500000010,"lvl":2,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000007,"id":500000012,"lvl":1,"x":8,"y":8},
                {"data":1000020,"id":500000109,"lvl":1,"x":15,"y":15,"units":[],"unit_prod":{"unit_type":1}},
                {"data":1000029,"id":500000110,"lvl":1,"x":17,"y":15,"units":[],"unit_prod":{"unit_type":1}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    @TempDir
    Path tempDir;

    private MutableClock clock;

    private PlayerState newPlayer(int elixir, int gold, int gems) {
        clock = new MutableClock(START);
        Account account = Account.starter(424_242L, "token", "EN")
                .withResources(gold, elixir, 0)
                .withGems(gems);
        return PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);
    }

    private static byte[] frame(int count, byte[] commands) {
        return new ByteWriter().writeInt(100).writeInt(0).writeInt(count).writeBytes(commands).toByteArray();
    }

    private static CommandDispatcher.Result process(PlayerState player, int count, byte[] commands) {
        return CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(count, commands)), player);
    }

    private static Building building(PlayerState player, int id) {
        for (Building building : player.village().buildings()) {
            if (building.id() == id) {
                return building;
            }
        }
        return null;
    }

    private static Map<String, Object> buildingJson(PlayerState player, int id) {
        Map<String, Object> village = Json.parseObject(player.village().toJson());
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return Map.of();
    }

    @Test
    void lab516StartsResearchAnd517SpeedUpFinishesForGemsAndPersists() throws Exception {
        PlayerState player = newPlayer(100_000, 10_000, 10_000);
        GameData data = GameData.getDefault();

        // Real log layout: 516 | buildingId | upgradeType | dataId=4000000 | tick
        byte[] start516 = new ByteWriter()
                .writeInt(516).writeInt(LAB).writeInt(0).writeInt(BARBARIAN).writeInt(2621)
                .toByteArray();
        CommandDispatcher.Result startResult = process(player, 1, start516);
        assertEquals(1, startResult.processed());
        assertTrue(startResult.immediateSaveRequested());
        assertEquals(50_000, player.account().elixir(), "Barbarian lvl 0->1 costs 50000 elixir");
        assertEquals(0, player.unitUpgradeLevel(BARBARIAN));
        Building lab = building(player, LAB);
        assertNotNull(lab);
        assertTrue(lab.isUpgradingUnit());
        assertEquals(BARBARIAN, lab.upgradingUnitId());
        Map<String, Object> unitUpg = Json.getObject(buildingJson(player, LAB), "unit_upg");
        assertNotNull(unitUpg);
        assertEquals(BARBARIAN, Json.getInt(unitUpg, "id", -1));
        assertEquals(0, Json.getInt(unitUpg, "unit_type", -1));
        assertEquals(6 * 3600, Json.getInt(unitUpg, "t", -1));

        // Real log layout: 517 | buildingId | tick
        int expectedCost = data.speedUpCost(6 * 3600);
        assertTrue(expectedCost > 0);
        byte[] speed517 = new ByteWriter()
                .writeInt(517).writeInt(LAB).writeInt(2707)
                .toByteArray();
        CommandDispatcher.Result speedResult = process(player, 1, speed517);
        assertEquals(1, speedResult.processed());
        assertTrue(speedResult.immediateSaveRequested());
        assertEquals(10_000 - expectedCost, player.account().gems());
        assertEquals(1, player.unitUpgradeLevel(BARBARIAN));
        assertFalse(lab.isUpgradingUnit());
        assertFalse(buildingJson(player, LAB).containsKey("unit_upg"));

        PlayerRepository repository = new PlayerRepository(tempDir, data, clock);
        repository.save(player);
        Map<String, Object> saved = Json.parseObject(
                Files.readString(repository.fileFor(player.account().userId()), StandardCharsets.UTF_8));
        Map<String, Object> unitUpgrades = Json.getObject(saved, "unit_upgrades");
        assertNotNull(unitUpgrades);
        assertEquals(1, Json.getInt(unitUpgrades, Integer.toString(BARBARIAN), -1));

        PlayerState loaded = repository.load(player.account().userId()).orElseThrow();
        assertEquals(1, loaded.unitUpgradeLevel(BARBARIAN));
        assertEquals(50_000, loaded.account().elixir());
        assertEquals(10_000 - expectedCost, loaded.account().gems());
    }

    @Test
    void lab516SpellResearchCompletesOnTimerAndPersists() throws Exception {
        PlayerState player = newPlayer(500_000, 10_000, 10_000);
        GameData data = GameData.getDefault();

        byte[] start516 = new ByteWriter()
                .writeInt(516).writeInt(LAB).writeInt(0).writeInt(LIGHTNING).writeInt(100)
                .toByteArray();
        CommandDispatcher.Result result = process(player, 1, start516);
        assertEquals(1, result.processed());
        assertEquals(500_000 - 200_000, player.account().elixir(), "Lightning lvl 0->1 costs 200000");
        Map<String, Object> unitUpg = Json.getObject(buildingJson(player, LAB), "unit_upg");
        assertNotNull(unitUpg);
        assertEquals(1, Json.getInt(unitUpg, "unit_type", -1));
        assertEquals(LIGHTNING, Json.getInt(unitUpg, "id", -1));
        assertEquals(24 * 3600, Json.getInt(unitUpg, "t", -1));
        assertEquals(0, player.spellUpgradeLevel(LIGHTNING));

        clock.advance(24 * 3600L);
        player.village().tick();
        assertEquals(1, player.spellUpgradeLevel(LIGHTNING));
        assertEquals(1, player.spellUpgrades().get(LIGHTNING));
        assertFalse(buildingJson(player, LAB).containsKey("unit_upg"));

        PlayerRepository repository = new PlayerRepository(tempDir, data, clock);
        repository.save(player);
        PlayerState loaded = repository.load(player.account().userId()).orElseThrow();
        assertEquals(1, loaded.spellUpgradeLevel(LIGHTNING));
        assertEquals(1, loaded.spellUpgrades().get(LIGHTNING));
    }

    @Test
    void buyResources518ConsumesFinalTickAndKeepsFollowingCommandAligned() {
        PlayerState player = newPlayer(10_000, 10_000, 15_000);
        byte[] commands = new ByteWriter()
                // Real 21-byte 518: count, resourceId, embedded=0, Unknown1=0, final tick=1300.
                .writeInt(518).writeInt(500).writeInt(3000001).writeByte(0).writeInt(0).writeInt(1234)
                // Following 501 MoveBuilding must still be decoded after the 518 tick.
                .writeInt(501).writeInt(11).writeInt(12).writeInt(TH).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = process(player, 2, commands);
        assertEquals(2, result.processed(), "final 518 tick must not break batch parsing");
        assertFalse(result.ownHomeDataRequested());
        assertEquals(10_500, player.account().gold());
        assertEquals(15_000 - 3, player.account().gems(), "500 gold costs 3 gems");
        Building townHall = building(player, TH);
        assertNotNull(townHall);
        assertEquals(11, townHall.x());
        assertEquals(12, townHall.y());
    }

    @Test
    void spellFactory508And513CraftSpellsAndPersistThem() throws Exception {
        PlayerState player = newPlayer(500_000, 10_000, 10_000);
        GameData data = GameData.getDefault();

        // 508 TrainUnitCommand for Lightning in Spell Forge 1000020.
        byte[] train508 = new ByteWriter()
                .writeInt(508).writeInt(SPELL_FORGE).writeUInt(0).writeInt(LIGHTNING)
                .writeInt(1).writeUInt(0).writeInt(600)
                .toByteArray();
        assertEquals(1, process(player, 1, train508).processed());
        assertEquals(500_000 - 15_000, player.account().elixir());
        assertEquals(0, player.spellCount(LIGHTNING));
        Building forge = building(player, SPELL_FORGE);
        assertNotNull(forge);
        assertNotNull(forge.productionQueue());
        assertTrue(forge.productionQueue().isSpellForge());
        assertEquals(1, forge.productionQueue().slots().size());

        // 513 SpeedUpTrainingCommand: buildingId, Spells=true, tick.
        int remaining = (int) Math.max(0, forge.productionQueue().trainingEnd() - START);
        int expectedCost = data.speedUpCost(remaining * 4);
        byte[] speed513 = new ByteWriter()
                .writeInt(513).writeInt(SPELL_FORGE).writeByte(1).writeInt(612)
                .toByteArray();
        assertEquals(1, process(player, 1, speed513).processed());
        assertEquals(1, player.spellCount(LIGHTNING));
        assertTrue(forge.productionQueue().isEmpty());
        assertEquals(10_000 - expectedCost, player.account().gems());

        // Mini Spell Factory 1000029 uses the same spell-forge path (direct building id).
        byte[] trainHealing = new ByteWriter()
                .writeInt(508).writeInt(MINI_SPELL_FACTORY).writeUInt(0).writeInt(HEALING)
                .writeInt(1).writeUInt(0).writeInt(700)
                .toByteArray();
        assertEquals(1, process(player, 1, trainHealing).processed());
        Building mini = building(player, MINI_SPELL_FACTORY);
        assertNotNull(mini);
        assertNotNull(mini.productionQueue());
        int miniRemaining = (int) Math.max(0, mini.productionQueue().trainingEnd() - START);
        // Natural timer completion adds the spell without gems.
        clock.advance(miniRemaining);
        player.village().tick();
        assertEquals(1, player.spellCount(HEALING));

        PlayerRepository repository = new PlayerRepository(tempDir, data, clock);
        repository.save(player);
        Map<String, Object> saved = Json.parseObject(
                Files.readString(repository.fileFor(player.account().userId()), StandardCharsets.UTF_8));
        Map<String, Object> army = Json.getObject(saved, "army");
        assertNotNull(army);
        List<Object> savedSpells = Json.getArray(army, "spells");
        assertNotNull(savedSpells);
        boolean hasLightning = false;
        boolean hasHealing = false;
        for (Object element : savedSpells) {
            Map<String, Object> slot = Json.asObject(element);
            int id = Json.getInt(slot, "id", -1);
            hasLightning |= id == LIGHTNING;
            hasHealing |= id == HEALING;
        }
        assertTrue(hasLightning, "Lightning saved in army.spells");
        assertTrue(hasHealing, "Healing saved in army.spells");

        PlayerState loaded = repository.load(player.account().userId()).orElseThrow();
        assertEquals(1, loaded.spellCount(LIGHTNING));
        assertEquals(1, loaded.spellCount(HEALING));
    }
}
