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

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainingSyncTest {

    private static final long START = 1_800_000_000L;
    private static final int TOWN_HALL = 500_000_000;
    private static final int ARMY_CAMP = 500_000_002;
    private static final int BARRACK = 500_000_010;
    private static final int BARRACK_2 = 500_000_011;
    private static final int DARK_BARRACK = 500_000_020;
    private static final int SPELL_FORGE = 500_000_030;
    private static final int MINI_SPELL_FACTORY = 500_000_040;

    private static final int BARBARIAN = 4_000_000;
    private static final int GARGOYLE = 4_000_010;
    private static final int LIGHTNING = 26_000_000;
    private static final int POISON = 26_000_009;

    private static final String ALL_FOUR_VILLAGE = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000000,"id":500000002,"lvl":0,"x":10,"y":10,"units":[]},
                {"data":1000006,"id":500000010,"lvl":0,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000026,"id":500000020,"lvl":0,"x":6,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000020,"id":500000030,"lvl":0,"x":7,"y":5,"unit_prod":{"unit_type":1}},
                {"data":1000029,"id":500000040,"lvl":0,"x":8,"y":5,"unit_prod":{"unit_type":1}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    private static final String SINGLE_BARRACK_VILLAGE = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000000,"id":500000002,"lvl":0,"x":10,"y":10,"units":[]},
                {"data":1000006,"id":500000010,"lvl":0,"x":5,"y":5,"unit_prod":{"unit_type":0}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    private static final String TWO_BARRACKS_VILLAGE = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000000,"id":500000002,"lvl":0,"x":10,"y":10,"units":[]},
                {"data":1000006,"id":500000010,"lvl":0,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000006,"id":500000011,"lvl":0,"x":6,"y":5,"unit_prod":{"unit_type":0}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    private static final String SPELL_VILLAGE = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000006,"id":500000010,"lvl":0,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000020,"id":500000030,"lvl":0,"x":7,"y":5,"unit_prod":{"unit_type":1}}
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

    private void setUp(String villageJson, int elixir, int darkElixir, int gems) {
        clock = new MutableClock(START);
        Account account = Account.starter(88L, "token", "EN")
                .withResources(50_000, elixir, darkElixir)
                .withGems(gems);
        player = PlayerState.starter(account, villageJson, GameData.getDefault(), clock);
    }

    private void setUp(String villageJson) {
        setUp(villageJson, 100_000, 10_000, 15_000);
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

    private static void writeTrain(ByteWriter writer, int buildingId, int unitType, int count) {
        writer.writeInt(508).writeInt(buildingId).writeUInt(0).writeInt(unitType)
                .writeInt(count).writeUInt(0).writeInt(600);
    }

    private static void writeCancel(ByteWriter writer, int buildingId, int unitType,
                                    int count, int slotId) {
        writer.writeInt(509).writeInt(buildingId).writeInt(0).writeInt(unitType)
                .writeInt(count).writeInt(slotId).writeInt(0);
    }

    private static void writeSpeedUp(ByteWriter writer, boolean spells) {
        writer.writeInt(513).writeInt(0).writeByte(spells ? 1 : 0).writeInt(0);
    }

    @Test
    void allFourProductionQueuesWorkIndependentlyAndPersist() throws Exception {
        setUp(ALL_FOUR_VILLAGE);
        int elixirBefore = player.account().elixir();
        int darkBefore = player.account().darkElixir();

        ByteWriter writer = new ByteWriter();
        writeTrain(writer, BARRACK, BARBARIAN, 2);
        writeTrain(writer, DARK_BARRACK, GARGOYLE, 1);
        writeTrain(writer, SPELL_FORGE, LIGHTNING, 1);
        writeTrain(writer, MINI_SPELL_FACTORY, POISON, 1);
        process(writer.toByteArray(), 4);

        assertEquals(elixirBefore - 2 * 25 - 15_000, player.account().elixir());
        assertEquals(darkBefore - 6 - 95, player.account().darkElixir());

        ProductionQueue barrackQueue = building(BARRACK).productionQueue();
        ProductionQueue darkBarrackQueue = building(DARK_BARRACK).productionQueue();
        ProductionQueue spellQueue = building(SPELL_FORGE).productionQueue();
        ProductionQueue darkSpellQueue = building(MINI_SPELL_FACTORY).productionQueue();
        assertNotNull(barrackQueue);
        assertNotNull(darkBarrackQueue);
        assertNotNull(spellQueue);
        assertNotNull(darkSpellQueue);

        assertEquals(BARBARIAN, barrackQueue.slots().get(0).unitId());
        assertEquals(2, barrackQueue.slots().get(0).count());
        assertEquals(START + 19, barrackQueue.trainingEnd());

        assertEquals(GARGOYLE, darkBarrackQueue.slots().get(0).unitId());
        assertEquals(START + 35, darkBarrackQueue.trainingEnd());

        assertEquals(LIGHTNING, spellQueue.slots().get(0).unitId());
        assertEquals(START + 359, spellQueue.trainingEnd());

        assertEquals(POISON, darkSpellQueue.slots().get(0).unitId());
        assertEquals(START + 179, darkSpellQueue.trainingEnd());

        String json = player.village().toJson();
        assertQueueJson(json, BARRACK, 0, BARBARIAN, 2);
        assertQueueJson(json, DARK_BARRACK, 0, GARGOYLE, 1);
        assertQueueJson(json, SPELL_FORGE, 1, LIGHTNING, 1);
        assertQueueJson(json, MINI_SPELL_FACTORY, 1, POISON, 1);

        PlayerRepository repository = new PlayerRepository(tempDir, GameData.getDefault(), clock);
        repository.save(player);
        PlayerState loaded = repository.load(88L).orElseThrow();
        Building loadedBarrack = loaded.village().buildings().stream()
                .filter(b -> b.id() == BARRACK).findFirst().orElseThrow();
        Building loadedDarkBarrack = loaded.village().buildings().stream()
                .filter(b -> b.id() == DARK_BARRACK).findFirst().orElseThrow();
        Building loadedSpell = loaded.village().buildings().stream()
                .filter(b -> b.id() == SPELL_FORGE).findFirst().orElseThrow();
        Building loadedDarkSpell = loaded.village().buildings().stream()
                .filter(b -> b.id() == MINI_SPELL_FACTORY).findFirst().orElseThrow();
        assertEquals(BARBARIAN, loadedBarrack.productionQueue().slots().get(0).unitId());
        assertEquals(2, loadedBarrack.productionQueue().slots().get(0).count());
        assertEquals(GARGOYLE, loadedDarkBarrack.productionQueue().slots().get(0).unitId());
        assertEquals(LIGHTNING, loadedSpell.productionQueue().slots().get(0).unitId());
        assertEquals(POISON, loadedDarkSpell.productionQueue().slots().get(0).unitId());
        assertTrue(loadedSpell.productionQueue().isSpellForge());
        assertTrue(loadedDarkSpell.productionQueue().isSpellForge());
        assertFalse(loadedBarrack.productionQueue().isSpellForge());
        assertFalse(loadedDarkBarrack.productionQueue().isSpellForge());
    }

    private static void assertQueueJson(String json, int buildingId, int unitType,
                                        int expectedUnitId, int expectedCount) {
        Map<String, Object> root = Json.parseObject(json);
        for (Object element : Json.getArray(root, "buildings")) {
            Map<String, Object> building = Json.asObject(element);
            if (Json.getInt(building, "id", -1) != buildingId) {
                continue;
            }
            Map<String, Object> unitProd = Json.getObject(building, "unit_prod");
            assertNotNull(unitProd, "unit_prod missing for building " + buildingId);
            assertEquals(unitType, Json.getInt(unitProd, "unit_type", -1));
            Map<String, Object> slot = Json.asObject(Json.getArray(unitProd, "slots").get(0));
            assertEquals(expectedUnitId, Json.getInt(slot, "id", -1));
            assertEquals(expectedCount, Json.getInt(slot, "cnt", -1));
            return;
        }
        throw new AssertionError("building not found: " + buildingId);
    }

    @Test
    void cancel509RefundsFullCostForPartiallyTrainedUnitAnd513ChargesFromRemainingTime() {
        setUp(SINGLE_BARRACK_VILLAGE, 50_000, 10_000, 15_000);
        ByteWriter train = new ByteWriter();
        writeTrain(train, BARRACK, BARBARIAN, 2);
        process(train.toByteArray(), 1);
        assertEquals(50_000 - 50, player.account().elixir());
        assertEquals(START + 19, building(BARRACK).productionQueue().trainingEnd());

        // Partially train for 10s.
        clock.advance(10);
        player.village().tick();
        assertEquals(0, player.unitCount(BARBARIAN));

        ByteWriter cancel = new ByteWriter();
        writeCancel(cancel, BARRACK, BARBARIAN, 1, 0);
        process(cancel.toByteArray(), 1);

        assertEquals(50_000 - 25, player.account().elixir(),
                "partially trained cancelled unit refunds its full 25 elixir");
        ProductionQueue queue = building(BARRACK).productionQueue();
        assertEquals(1, queue.slots().get(0).count());
        assertEquals(START + 19, queue.trainingEnd(), "remaining unit keeps its timer");

        ByteWriter speedUp = new ByteWriter();
        writeSpeedUp(speedUp, false);
        process(speedUp.toByteArray(), 1);

        // Remaining timer = 9s; 9 * 4 = 36s -> below 60s -> 1 gem.
        assertEquals(15_000 - 1, player.account().gems());
        assertEquals(1, player.unitCount(BARBARIAN));
        assertTrue(queue.isEmpty());
        assertFalse(queue.hasTimer());
    }

    @Test
    void cancel509RefundIsClippedAtStorageCap() {
        setUp(SINGLE_BARRACK_VILLAGE, 9_999_990, 10_000, 15_000);
        ByteWriter train = new ByteWriter();
        writeTrain(train, BARRACK, BARBARIAN, 1);
        process(train.toByteArray(), 1);
        assertEquals(9_999_965, player.account().elixir());

        // Storage becomes almost full before cancellation: refund must not exceed 10,000,000.
        player.replaceAccount(player.account().withResources(50_000, 9_999_990, 10_000));
        ByteWriter cancel = new ByteWriter();
        writeCancel(cancel, BARRACK, BARBARIAN, 1, 0);
        process(cancel.toByteArray(), 1);

        assertEquals(PlayerState.ELIXIR_CAP, player.account().elixir());
        assertTrue(building(BARRACK).productionQueue().isEmpty());
    }

    @Test
    void cancel509DarkTroopAndDarkSpellRefundCorrectResourcesAndKeepOtherQueues() {
        setUp(ALL_FOUR_VILLAGE);
        ByteWriter train = new ByteWriter();
        writeTrain(train, BARRACK, BARBARIAN, 2);
        writeTrain(train, DARK_BARRACK, GARGOYLE, 1);
        writeTrain(train, SPELL_FORGE, LIGHTNING, 1);
        writeTrain(train, MINI_SPELL_FACTORY, POISON, 1);
        process(train.toByteArray(), 4);
        int darkAfterTrain = player.account().darkElixir();
        int elixirAfterTrain = player.account().elixir();

        ByteWriter cancel = new ByteWriter();
        writeCancel(cancel, DARK_BARRACK, GARGOYLE, 1, 0);
        writeCancel(cancel, MINI_SPELL_FACTORY, POISON, 1, 0);
        process(cancel.toByteArray(), 2);

        assertEquals(darkAfterTrain + 6 + 95, player.account().darkElixir());
        assertEquals(elixirAfterTrain, player.account().elixir());
        assertTrue(building(DARK_BARRACK).productionQueue().isEmpty());
        assertTrue(building(MINI_SPELL_FACTORY).productionQueue().isEmpty());
        assertEquals(2, building(BARRACK).productionQueue().slots().get(0).count());
        assertEquals(LIGHTNING, building(SPELL_FORGE).productionQueue().slots().get(0).unitId());
    }

    @Test
    void speedUpTraining513SpellsUsesMultiplyByFourAndBankersRounding() {
        setUp(SPELL_VILLAGE, 50_000, 10_000, 15_000);
        ByteWriter train = new ByteWriter();
        writeTrain(train, SPELL_FORGE, LIGHTNING, 1);
        process(train.toByteArray(), 1);
        assertEquals(50_000 - 15_000, player.account().elixir());

        // 360s spell -> first timer 359s. 359 * 4 = 1436s.
        // GetSpeedUpCost(1436) = rint((20-1)*(1436-60)/(3600-60)) + 1 = rint(7.385) + 1 = 8.
        ByteWriter speedUp = new ByteWriter();
        writeSpeedUp(speedUp, true);
        process(speedUp.toByteArray(), 1);

        assertEquals(15_000 - 8, player.account().gems());
        assertEquals(1, player.spellCount(LIGHTNING));
        assertTrue(building(SPELL_FORGE).productionQueue().isEmpty());
    }

    @Test
    void speedUpTraining513SpeedUpsOnlySelectedCategoryAndChargesPerBuilding() {
        setUp(ALL_FOUR_VILLAGE);
        ByteWriter train = new ByteWriter();
        writeTrain(train, BARRACK, BARBARIAN, 1);
        writeTrain(train, SPELL_FORGE, LIGHTNING, 1);
        writeTrain(train, MINI_SPELL_FACTORY, POISON, 1);
        process(train.toByteArray(), 3);

        // spells=true completes both spell queues only:
        // Lightning: 359 * 4 = 1436 -> 8 gems.
        // Poison: 179 * 4 = 716 -> rint(19*656/3540)+1 = rint(3.52)+1 = 5 gems.
        ByteWriter spellSpeedUp = new ByteWriter();
        writeSpeedUp(spellSpeedUp, true);
        process(spellSpeedUp.toByteArray(), 1);
        assertEquals(15_000 - 8 - 5, player.account().gems());
        assertEquals(1, player.spellCount(LIGHTNING));
        assertEquals(1, player.spellCount(POISON));
        assertEquals(0, player.unitCount(BARBARIAN), "troop queue untouched by spells=true");
        assertEquals(1, building(BARRACK).productionQueue().slots().get(0).count());

        // spells=false completes the troop queue: remaining 19s * 4 = 76s -> 1 gem.
        ByteWriter troopSpeedUp = new ByteWriter();
        writeSpeedUp(troopSpeedUp, false);
        process(troopSpeedUp.toByteArray(), 1);
        assertEquals(15_000 - 8 - 5 - 1, player.account().gems());
        assertEquals(1, player.unitCount(BARBARIAN));
        assertTrue(building(BARRACK).productionQueue().isEmpty());
    }

    @Test
    void speedUpTraining513DividesTroopTrainingTimeByWorkingBarracksCount() {
        setUp(TWO_BARRACKS_VILLAGE, 50_000, 10_000, 15_000);
        ByteWriter train = new ByteWriter();
        writeTrain(train, BARRACK, BARBARIAN, 2);
        process(train.toByteArray(), 1);

        // 20s / 2 barracks = 10s per unit; first timer = 9s, second +10s => 19s total.
        // 19s * 4 = 76s -> GetSpeedUpCost(76) = rint(19*16/3540)+1 = 1 gem.
        assertEquals(START + 9, building(BARRACK).productionQueue().trainingEnd());
        ByteWriter speedUp = new ByteWriter();
        writeSpeedUp(speedUp, false);
        process(speedUp.toByteArray(), 1);

        assertEquals(15_000 - 1, player.account().gems());
        assertEquals(2, player.unitCount(BARBARIAN));
        assertTrue(building(BARRACK).productionQueue().isEmpty());
        assertEquals(0, building(BARRACK_2).productionQueue().slots().size());
    }

    @Test
    void speedUpTraining513WithoutEnoughGemsKeepsQueue() {
        setUp(SPELL_VILLAGE, 50_000, 10_000, 0);
        ByteWriter train = new ByteWriter();
        writeTrain(train, SPELL_FORGE, LIGHTNING, 1);
        process(train.toByteArray(), 1);

        ByteWriter speedUp = new ByteWriter();
        writeSpeedUp(speedUp, true);
        process(speedUp.toByteArray(), 1);

        assertEquals(0, player.account().gems());
        assertEquals(0, player.spellCount(LIGHTNING));
        assertEquals(LIGHTNING, building(SPELL_FORGE).productionQueue().slots().get(0).unitId());
        assertTrue(building(SPELL_FORGE).productionQueue().hasTimer());
    }
}
