package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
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

class UnlockAndCompletionTest {

    private static final long START = 1_800_000_000L;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000015,"id":500000001,"lvl":0,"x":1,"y":1},
                {"data":1000015,"id":500000002,"lvl":0,"x":2,"y":1},
                {"data":1000014,"id":500000004,"lvl":0,"locked":true,"x":28,"y":35}
              ],
              "obstacles": [], "traps": [], "decos": []
            }
            """;

    @Test
    void unlock520ClearsLockedFlagAndChargesGold() {
        MutableClock clock = new MutableClock(START);
        Account account = Account.starter(101L, "tok", "EN")
                .withResources(10_000, 10_000, 0);
        PlayerState player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);
        assertFalse(player.village().isCastleUnlocked());
        Map<String, Object> beforeUnlock = buildingJson(player.village().toJson(), 500000004);
        assertTrue(Json.getBoolean(beforeUnlock, "locked", false));
        assertEquals(0, Json.getInt(beforeUnlock, "lvl", -1));
        assertEquals(1, Json.getInt(beforeUnlock, "storage_type", -1));
        assertTrue(Json.getArray(beforeUnlock, "units") != null
                && Json.getArray(beforeUnlock, "units").isEmpty(), "locked castle carries units: []");

        byte[] commands = new ByteWriter()
                .writeInt(520).writeInt(500000004).writeInt(0)
                .toByteArray();
        byte[] frame = new ByteWriter()
                .writeInt(1).writeInt(0).writeInt(1).writeBytes(commands).toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame), player);

        assertEquals(1, result.processed());
        assertTrue(result.immediateSaveRequested());
        assertTrue(player.village().isCastleUnlocked());
        assertEquals(0, player.account().gold(), "Alliance Castle costs 10000 gold");
        assertEquals(10_000, player.account().elixir());
        Map<String, Object> json = buildingJson(player.village().toJson(), 500000004);
        assertFalse(Json.getBoolean(json, "locked", false));
        assertFalse(json.containsKey("locked"));
        assertEquals(0, Json.getInt(json, "lvl", -1));
        assertEquals(1, Json.getInt(json, "storage_type", -1));
        assertTrue(Json.getArray(json, "units") != null && Json.getArray(json, "units").isEmpty());
    }

    @Test
    void unlock520FailsWithoutRequiredGold() {
        MutableClock clock = new MutableClock(START);
        Account account = Account.starter(102L, "tok", "EN")
                .withResources(9_999, 10_000, 0);
        PlayerState player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);
        assertFalse(player.village().unlockBuilding(500000004));
        assertFalse(player.village().isCastleUnlocked());
        assertEquals(9_999, player.account().gold());
    }

    @Test
    void finishedResourceUnitProductionAndUnitStorageBuildingsHaveNormalizedJson() {
        MutableClock clock = new MutableClock(START);
        Account account = Account.starter(103L, "tok", "EN")
                .withResources(100_000, 100_000, 0)
                .withGems(10_000);
        PlayerState player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);
        Village village = player.village();

        // Resource producer: finishes on timer -> res_time 0, lvl >= 0, no const_t.
        assertTrue(village.buyBuilding(10, 11, 1_000_004));
        int mineId = maxBuildingId(village, 1_000_004);
        clock.advance(10);
        village.tick();
        Map<String, Object> mine = buildingJson(village.toJson(), mineId);
        assertEquals(0, Json.getInt(mine, "lvl", -1));
        assertFalse(mine.containsKey("const_t"));
        assertEquals(0, Json.getInt(mine, "res_time", -1));
        assertNotNull(Json.getObject(mine, "production"));

        // Unit production building finished via 504: unit_prod initialized like townhall1.json.
        assertTrue(village.buyBuilding(12, 12, 1_000_006));
        int barrackId = maxBuildingId(village, 1_000_006);
        byte[] commands = new ByteWriter()
                .writeInt(504).writeInt(barrackId).writeInt(0)
                .toByteArray();
        byte[] frame = new ByteWriter()
                .writeInt(2).writeInt(0).writeInt(1).writeBytes(commands).toByteArray();
        assertEquals(1, CommandDispatcher.process(ExecuteCommandsMessage.decode(frame), player).processed());
        Map<String, Object> barrack = buildingJson(village.toJson(), barrackId);
        assertEquals(0, Json.getInt(barrack, "lvl", -1));
        assertFalse(barrack.containsKey("const_t"));
        Map<String, Object> unitProd = Json.getObject(barrack, "unit_prod");
        assertNotNull(unitProd);
        assertEquals(0, Json.getInt(unitProd, "unit_type", -1));
        assertFalse(unitProd.containsKey("t"));
        assertFalse(unitProd.containsKey("slots"));

        // Unit storage building finished via 504: units [] and storage_type.
        assertTrue(village.buyBuilding(14, 14, 1_000_000));
        int campId = maxBuildingId(village, 1_000_000);
        assertTrue(village.speedUpConstruction(campId));
        Map<String, Object> camp = buildingJson(village.toJson(), campId);
        assertEquals(0, Json.getInt(camp, "lvl", -1));
        assertFalse(camp.containsKey("const_t"));
        assertTrue(Json.getArray(camp, "units") != null && Json.getArray(camp, "units").isEmpty());
        assertEquals(0, Json.getInt(camp, "storage_type", -1));
    }

    private static int maxBuildingId(Village village, int dataId) {
        return village.buildings().stream()
                .filter(b -> b.data().globalId() == dataId)
                .mapToInt(GameObject::id)
                .max().orElseThrow();
    }

    private static Map<String, Object> buildingJson(String villageJson, int id) {
        Map<String, Object> root = Json.parseObject(villageJson);
        for (Object element : Json.getArray(root, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        throw new AssertionError("building " + id + " not found in " + villageJson);
    }
}
