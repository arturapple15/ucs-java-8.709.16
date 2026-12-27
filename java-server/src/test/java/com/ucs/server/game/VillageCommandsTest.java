package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VillageCommandsTest {

    private static final long START = 1_800_000_000L;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "layout_state": [0,0,0,0,0,0],
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000015,"id":500000001,"lvl":0,"x":1,"y":1},
                {"data":1000015,"id":500000002,"lvl":0,"x":2,"y":1},
                {"data":1000004,"id":500000010,"lvl":0,"x":5,"y":5,"res_time":3600},
                {"data":1000008,"id":500000020,"lvl":0,"x":8,"y":8}
              ],
              "obstacles": [
                {"data":8000000,"id":503000000,"x":30,"y":30}
              ],
              "traps": [],
              "decos": [
                {"data":18000033,"id":506000000,"x":35,"y":45}
              ],
              "respawnVars": {
                "secondsFromLastRespawn": 0,
                "respawnSeed": 1,
                "obstacleClearCounter": 0,
                "time_to_gembox_drop": 0,
                "time_in_gembox_period": 0,
                "time_to_special_drop": 0,
                "time_to_special_period": 0
              }
            }
            """;

    private MutableClock clock;
    private PlayerState player;

    private void setUp(long gold, long elixir, long darkElixir, int gems, String villageJson) {
        clock = new MutableClock(START);
        Account starter = Account.starter(424_242L, "token", "EN")
                .withResources((int) gold, (int) elixir, (int) darkElixir)
                .withGems(gems);
        player = PlayerState.starter(starter, villageJson, GameData.getDefault(), clock);
    }

    private void setUp() {
        setUp(10_000, 10_000, 2_000, 15_000, VILLAGE_JSON);
    }

    private Village village() {
        return player.village();
    }

    private Account account() {
        return player.account();
    }

    @Test
    void collectResourcesAddsAccumulatedProductionAndResetsTimer() {
        setUp(2_000, 2_000, 2_000, 15_000, VILLAGE_JSON);
        Village village = village();
        Building mine = findBuilding(500000010);
        // res_time=3600 means 5400s of production elapsed: 200/h * 1.5h = 300 gold.
        assertEquals(START - 5400, mine.lastClick());

        assertTrue(village.collectResources(500000010));
        assertEquals(2_300, account().gold());
        assertEquals(START, mine.lastClick());

        // Immediately collecting again yields nothing.
        assertTrue(village.collectResources(500000010));
        assertEquals(2_300, account().gold());

        // One hour later the mine has produced another 200 gold.
        clock.advance(3600);
        village.tick();
        assertTrue(village.collectResources(500000010));
        assertEquals(2_500, account().gold());

        Map<String, Object> saved = findBuildingJson(village.toJson(), 500000010);
        assertEquals(9000, Json.getInt(saved, "res_time", -1));
        Map<String, Object> production = Json.getObject(saved, "production");
        assertNotNull(production);
        assertEquals(Instant.ofEpochSecond(START + 3600).toString(), production.get("t_lastClick"));
    }

    @Test
    void buyBuildingStartsConstructionConsumesResourceAndFinishesWithExperience() {
        setUp();
        Village village = village();
        assertEquals(2, village.freeWorkers());

        assertTrue(village.buyBuilding(10, 11, 1000004));

        assertEquals(9_850, account().elixir(), "Gold Mine level 0 costs 150 elixir");
        assertEquals(6, village.buildings().size());
        assertEquals(1, village.freeWorkers());
        Building built = findBuilding(500000021);
        assertNotNull(built);
        assertEquals(10, built.x());
        assertEquals(11, built.y());
        assertTrue(built.isConstructing());
        assertEquals(-1, built.level());

        Map<String, Object> constructingJson = findBuildingJson(village.toJson(), 500000021);
        assertEquals(-1, Json.getInt(constructingJson, "lvl", 999));
        assertEquals(10, Json.getInt(constructingJson, "const_t", -1));

        clock.advance(10);
        village.tick();

        assertFalse(built.isConstructing());
        assertEquals(0, built.level());
        assertEquals(2, village.freeWorkers());
        assertEquals(3, account().experience(), "(int)sqrt(10s) = 3 experience");
        Map<String, Object> finishedJson = findBuildingJson(village.toJson(), 500000021);
        assertEquals(0, Json.getInt(finishedJson, "lvl", 999));
        assertFalse(finishedJson.containsKey("const_t"));
        assertNotNull(Json.getObject(finishedJson, "production"));
        assertNotNull(finishedJson.get("res_time"));
    }

    @Test
    void buyBuildingFailsWithoutFreeWorkersOrEnoughResources() {
        setUp();
        // Spend both builders.
        assertTrue(village().buyBuilding(10, 10, 1000004));
        assertTrue(village().buyBuilding(12, 12, 1000004));
        assertEquals(0, village().freeWorkers());
        int countBefore = village().buildings().size();
        int elixirBefore = account().elixir();

        assertFalse(village().buyBuilding(14, 14, 1000004));
        assertEquals(countBefore, village().buildings().size());
        assertEquals(elixirBefore, account().elixir());

        String richVillage = VILLAGE_JSON;
        setUp(10_000, 100, 2_000, 15_000, richVillage);
        assertFalse(village().buyBuilding(10, 11, 1000004), "150 elixir is required");
        assertEquals(100, account().elixir());
        assertEquals(5, village().buildings().size());
    }

    @Test
    void upgradeBuildingConsumesResourceStartsTimerAndCompletes() {
        setUp();
        Village village = village();
        Building mine = findBuilding(500000010);
        assertEquals(2, village.freeWorkers());

        assertTrue(village.upgradeBuilding(500000010, false));

        assertEquals(9_700, account().elixir(), "Gold Mine level 1 costs 300 elixir");
        assertTrue(mine.isConstructing());
        assertEquals(0, mine.level());
        assertEquals(1, village.freeWorkers());

        Map<String, Object> constructingJson = findBuildingJson(village.toJson(), 500000010);
        assertEquals(60, Json.getInt(constructingJson, "const_t", -1), "level 1 takes 1 minute");

        clock.advance(60);
        village.tick();

        assertFalse(mine.isConstructing());
        assertEquals(1, mine.level());
        assertEquals(2, village.freeWorkers());
        assertEquals(START + 60, mine.lastClick(), "production component is reset on finish");

        // Upgrade with the "use elixir" flag (command 502 flag=1) on a gold-cost building.
        setUp();
        Village elixirVillage = village();
        assertTrue(elixirVillage.upgradeBuilding(500000020, true), "Cannon lvl 1 costs 1000 (elixir forced)");
        assertEquals(9_000, account().elixir());
        assertEquals(10_000, account().gold());
        assertTrue(findBuilding(500000020).isConstructing());
    }

    @Test
    void speedUpConstructionFinishesForGems() {
        setUp();
        Village village = village();
        assertTrue(village.upgradeBuilding(500000010, false));
        assertEquals(1, village.freeWorkers());
        assertFalse(village.speedUpConstruction(500000000), "non-constructing Town Hall cannot be sped up");

        assertTrue(village.speedUpConstruction(500000010));

        Building mine = findBuilding(500000010);
        assertFalse(mine.isConstructing());
        assertEquals(1, mine.level());
        assertEquals(2, village.freeWorkers());
        // Remaining timer is exactly 60s -> SPEED_UP_DIAMOND_COST_1_MIN = 1 gem.
        assertEquals(14_999, account().gems());
        assertEquals(7, account().experience(), "(int)sqrt(60s) = 7 experience");
    }

    @Test
    void moveSingleAndMultipleBuildingsUpdateCoordinates() {
        setUp();
        Village village = village();

        assertTrue(village.moveBuilding(12, 13, 500000010));
        assertEquals(12, findBuilding(500000010).x());
        assertEquals(13, findBuilding(500000010).y());
        assertFalse(village.moveBuilding(1, 1, 999_999_999));

        int moved = village.moveMultipleBuildings(List.of(
                new Village.Move(3, 4, 500000010),
                new Village.Move(7, 8, 500000001),
                new Village.Move(9, 10, 506000000),
                new Village.Move(1, 1, 123_456_789)));
        assertEquals(3, moved);
        assertEquals(3, findBuilding(500000010).x());
        assertEquals(4, findBuilding(500000010).y());
        assertEquals(7, findBuilding(500000001).x());
        assertEquals(8, findBuilding(500000001).y());
        assertEquals(9, village.decos().get(0).x());
        assertEquals(10, village.decos().get(0).y());

        String json = village.toJson();
        assertEquals(4, Json.getInt(findBuildingJson(json, 500000010), "y", -1));
        Map<String, Object> root = Json.parseObject(json);
        Map<String, Object> deco = Json.asObject(Json.getArray(root, "decos").get(0));
        assertEquals(9, Json.getInt(deco, "x", -1));
        assertEquals(10, Json.getInt(deco, "y", -1));
    }

    @Test
    void clearObstacleStartsClearingConsumesElixirAndFinishesWithLoot() {
        setUp(10_000, 5_000, 2_000, 15_000, VILLAGE_JSON);
        Village village = village();
        Obstacle obstacle = village.obstacles().get(0);

        assertTrue(village.clearObstacle(503000000));

        assertEquals(3_000, account().elixir(), "Pine Tree costs 2000 elixir");
        assertTrue(obstacle.isClearing());
        assertEquals(1, village.freeWorkers());

        clock.advance(9);
        village.tick();
        assertTrue(obstacle.isClearing(), "clearing takes 10 - 0.5 = 9.5 seconds");
        assertEquals(1, village.obstacles().size());

        clock.advance(1);
        village.tick();
        assertTrue(village.obstacles().isEmpty());
        assertEquals(15_006, account().gems(), "Pine Tree loots 6 diamonds (first gem sequence entry)");
        assertEquals(3, account().experience(), "(int)sqrt(10s) = 3 experience");
        assertEquals(2, village.freeWorkers());
        assertEquals(1, village.obstacleClearCount());

        Map<String, Object> root = Json.parseObject(village.toJson());
        assertTrue(Json.getArray(root, "obstacles").isEmpty());
        assertEquals(1, Json.getInt(Json.getObject(root, "respawnVars"), "obstacleClearCounter", -1));
    }

    @Test
    void buyDecoConsumesResourceAndAddsDeco() {
        setUp();
        Village village = village();

        assertTrue(village.buyDeco(11, 12, 18000001));

        assertEquals(9_500, account().elixir(), "Torch costs 500 elixir");
        assertEquals(2, village.decos().size());
        Deco deco = village.decos().get(1);
        assertEquals(506000001, deco.id());
        assertEquals(18000001, deco.dataId());
        assertEquals(11, deco.x());
        assertEquals(12, deco.y());

        String json = village.toJson();
        assertEquals(2, Json.getArray(Json.parseObject(json), "decos").size());
        assertFalse(village.buyDeco(1, 1, 999_999));

        setUp(10_000, 100, 2_000, 15_000, VILLAGE_JSON);
        assertFalse(village().buyDeco(1, 1, 18000001), "not enough elixir");
        assertNull(findDecoOrNull(506000001));
    }

    private Deco findDecoOrNull(int id) {
        for (Deco deco : village().decos()) {
            if (deco.id() == id) {
                return deco;
            }
        }
        return null;
    }

    private Building findBuilding(int id) {
        for (Building building : village().buildings()) {
            if (building.id() == id) {
                return building;
            }
        }
        return null;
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
