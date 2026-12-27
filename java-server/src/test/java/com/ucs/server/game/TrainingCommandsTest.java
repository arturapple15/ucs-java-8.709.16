package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainingCommandsTest {

    private static final long START = 1_800_000_000L;
    private static final int TH = 500_000_000;
    private static final int BARRACK = 500_000_010;
    private static final int ARMY_CAMP = 500_000_002;
    private static final int SPELL_FORGE = 500_000_109;
    private static final int BARBARIAN = 4_000_000;
    private static final int LIGHTNING = 26_000_000;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000006,"id":500000010,"lvl":0,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000000,"id":500000002,"lvl":0,"x":10,"y":10,"units":[]},
                {"data":1000020,"id":500000109,"lvl":0,"x":15,"y":15,"units":[],"unit_prod":{"unit_type":1}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    private MutableClock clock;
    private PlayerState player;

    private void setUp() {
        clock = new MutableClock(START);
        Account account = Account.starter(424_242L, "token", "EN")
                .withResources(10_000, 50_000, 2_000)
                .withGems(15_000);
        player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);
    }

    private Building building(int id) {
        for (Building building : player.village().buildings()) {
            if (building.id() == id) {
                return building;
            }
        }
        return null;
    }

    private static byte[] frame(int count, byte[] commands) {
        return new ByteWriter().writeInt(100).writeInt(0).writeInt(count).writeBytes(commands).toByteArray();
    }

    private void train(int buildingId, int unitType, int count) {
        byte[] commands = new ByteWriter()
                .writeInt(508)
                .writeInt(buildingId)
                .writeUInt(0)       // slotId2
                .writeInt(unitType)
                .writeInt(count)
                .writeUInt(0)       // slotId
                .writeInt(600)      // Tick (minorversion >= 551)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, commands)), player);
        assertEquals(1, result.processed());
    }

    private void cancel(int buildingId, int unitType, int count, int slotId) {
        byte[] commands = new ByteWriter()
                .writeInt(509)
                .writeInt(buildingId)
                .writeInt(0)
                .writeInt(unitType)
                .writeInt(count)
                .writeInt(slotId)
                .writeInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, commands)), player);
        assertEquals(1, result.processed());
    }

    @Test
    void trainBarbarian508DeductsElixirQueuesUnitAndCompletesAfterTimer() {
        setUp();
        int elixirBefore = player.account().elixir();

        train(BARRACK, BARBARIAN, 1);

        assertEquals(elixirBefore - 25, player.account().elixir(), "Barbarian costs 25 elixir");
        assertEquals(0, player.unitCount(BARBARIAN));
        Building barrack = building(BARRACK);
        ProductionQueue queue = barrack.productionQueue();
        assertNotNull(queue);
        assertEquals(1, queue.slots().size());
        assertEquals(BARBARIAN, queue.slots().get(0).unitId());
        assertEquals(1, queue.slots().get(0).count());
        assertTrue(queue.hasTimer());
        assertEquals(START + 19, queue.trainingEnd(), "20s training with C# first-timer -1");

        Map<String, Object> savedBuilding = findBuildingJson(player.village().toJson(), BARRACK);
        Map<String, Object> unitProd = Json.getObject(savedBuilding, "unit_prod");
        assertEquals(0, Json.getInt(unitProd, "unit_type", -1));
        assertEquals(19, Json.getInt(unitProd, "t", -1));
        @SuppressWarnings("unchecked")
        Map<String, Object> slot = (Map<String, Object>) ((List<Object>) unitProd.get("slots")).get(0);
        assertEquals(BARBARIAN, Json.getInt(slot, "id", -1));
        assertEquals(1, Json.getInt(slot, "cnt", -1));

        clock.advance(18);
        player.village().tick();
        assertEquals(0, player.unitCount(BARBARIAN), "not finished one second before timer");
        assertEquals(1, queue.slots().size());

        clock.advance(1);
        player.village().tick();
        assertEquals(1, player.unitCount(BARBARIAN));
        assertTrue(queue.isEmpty());
        assertFalse(queue.hasTimer());
        Map<String, Object> finishedProd = Json.getObject(
                findBuildingJson(player.village().toJson(), BARRACK), "unit_prod");
        assertEquals(0, Json.getInt(finishedProd, "unit_type", -1));
        assertFalse(finishedProd.containsKey("slots"));
        assertFalse(finishedProd.containsKey("t"));
    }

    @Test
    void trainingQueuesBeyondArmyCampCapacityAndWaitsForSpace() {
        setUp();
        // Camp level 0 stores 20 housing; Barbarian takes 1. C# TrainUnitCommand uses
        // AddUnitToProductionQueue(cd, true), which bypasses the capacity check, so an extra
        // unit is queued and paid for; completion waits until army space is available.
        train(BARRACK, BARBARIAN, 21);
        assertEquals(50_000 - 21 * 25, player.account().elixir());
        assertEquals(21, player.village().usedTroopHousing());

        clock.advance(1000);
        player.village().tick();
        assertEquals(20, player.unitCount(BARBARIAN), "only 20 housing can be stored in the camp");
        assertEquals(1, building(BARRACK).productionQueue().slots().get(0).count(),
                "21st Barbarian stays queued waiting for space");

        // Free camp space: the waiting unit finishes on the next tick.
        player.addTroop(BARBARIAN, -20);
        player.village().tick();
        assertEquals(1, player.unitCount(BARBARIAN));
        assertTrue(building(BARRACK).productionQueue().isEmpty());
        assertFalse(building(BARRACK).productionQueue().hasTimer());
    }

    @Test
    void trainSpell508QueuesInSpellForgeAndFinishesIntoSpells() {
        setUp();

        train(SPELL_FORGE, LIGHTNING, 1);

        assertEquals(50_000 - 15_000, player.account().elixir(), "Lightning costs 15000 elixir");
        assertEquals(0, player.spellCount(LIGHTNING));
        ProductionQueue queue = building(SPELL_FORGE).productionQueue();
        assertTrue(queue.isSpellForge());
        assertEquals(1, queue.slots().size());
        assertEquals(LIGHTNING, queue.slots().get(0).unitId());
        assertEquals(START + 359, queue.trainingEnd(), "360s spell training with first-timer -1");

        clock.advance(359);
        player.village().tick();
        assertEquals(1, player.spellCount(LIGHTNING));
        assertTrue(queue.isEmpty());
        assertFalse(queue.hasTimer());

        // Spell factory level 0 has 2 spell housing: one Lightning (2) fills it. As in C#
        // TrainUnitCommand(cd, true), a second spell is still queued and paid for; it waits
        // for camp space instead of being rejected.
        int elixirBefore = player.account().elixir();
        byte[] second = new ByteWriter()
                .writeInt(508).writeInt(SPELL_FORGE).writeUInt(0).writeInt(LIGHTNING)
                .writeInt(1).writeUInt(0).writeInt(600).toByteArray();
        CommandDispatcher.process(ExecuteCommandsMessage.decode(frame(1, second)), player);
        assertEquals(elixirBefore - 15_000, player.account().elixir());
        assertEquals(1, queue.slots().size());
        assertTrue(queue.hasTimer());

        clock.advance(1_000);
        player.village().tick();
        assertEquals(1, player.spellCount(LIGHTNING), "spell housing is full; second spell waits");
        assertFalse(queue.isEmpty());
    }

    @Test
    void cancelUnitProduction509RefundsAndRemovesQueuedUnits() {
        setUp();
        train(BARRACK, BARBARIAN, 2);
        assertEquals(50_000 - 50, player.account().elixir());
        ProductionQueue queue = building(BARRACK).productionQueue();
        assertEquals(2, queue.slots().get(0).count());
        long timerEnd = queue.trainingEnd();

        cancel(BARRACK, BARBARIAN, 1, 0);
        assertEquals(50_000 - 25, player.account().elixir(), "one cancelled Barbarian refunded");
        assertEquals(1, queue.slots().get(0).count());
        assertTrue(queue.hasTimer());
        assertEquals(timerEnd, queue.trainingEnd(), "remaining unit keeps its timer");

        cancel(BARRACK, BARBARIAN, 1, 0);
        assertEquals(50_000, player.account().elixir());
        assertTrue(queue.isEmpty());
        assertFalse(queue.hasTimer());

        cancel(BARRACK, BARBARIAN, 1, 0);
        assertEquals(50_000, player.account().elixir(), "nothing to cancel -> no refund");
    }

    @Test
    void trainingTickCatchesUpMultipleCompletedUnits() {
        setUp();
        train(BARRACK, BARBARIAN, 3);
        // First unit finishes at +19s; following units use full 20s each: +39, +59.
        clock.advance(59);
        player.village().tick();
        assertEquals(3, player.unitCount(BARBARIAN));
        assertTrue(building(BARRACK).productionQueue().isEmpty());
    }

    @Test
    void debugFlagsSkip508And509And513SideEffectsButAdvanceParsing() {
        setUp();
        int elixirBefore = player.account().elixir();
        int gemsBefore = player.account().gems();
        ByteWriter commands = new ByteWriter()
                .writeInt(508).writeInt(BARRACK).writeUInt(0).writeInt(BARBARIAN)
                .writeInt(2).writeUInt(0).writeInt(600)
                .writeInt(509).writeInt(BARRACK).writeInt(0).writeInt(BARBARIAN)
                .writeInt(1).writeInt(0).writeInt(0)
                .writeInt(513).writeInt(BARRACK).writeByte(0).writeInt(601);
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(3, commands.toByteArray())),
                player, new BattleSession(player), ClanCommandHooks.NONE, true, true);
        assertEquals(3, result.processed(), "skipped commands must still be parsed");
        assertEquals(elixirBefore, player.account().elixir());
        assertEquals(gemsBefore, player.account().gems());
        assertTrue(building(BARRACK).productionQueue().isEmpty());
        assertFalse(building(BARRACK).productionQueue().hasTimer());
    }

    private static Map<String, Object> findBuildingJson(String json, int id) {
        Map<String, Object> root = Json.parseObject(json);
        for (Object element : Json.getArray(root, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return null;
    }
}
