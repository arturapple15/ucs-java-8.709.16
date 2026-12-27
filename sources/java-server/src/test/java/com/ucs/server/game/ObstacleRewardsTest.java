package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObstacleRewardsTest {

    private static final long START = 1_800_000_000L;

    private static final String OBSTACLE_VILLAGE = """
            {
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":0,"x":24,"y":23},
                {"data":1000015,"id":500000001,"lvl":0,"x":21,"y":23}
              ],
              "obstacles": [
                {"data":8000000,"id":503000000,"x":10,"y":10},
                {"data":8000000,"id":503000001,"x":12,"y":10},
                {"data":8000030,"id":503000002,"x":14,"y":10},
                {"data":8000000,"id":503000003,"x":16,"y":10}
              ],
              "traps": [],
              "decos": [],
              "respawnVars": {
                "secondsFromLastRespawn": 0,
                "respawnSeed": 1,
                "obstacleClearCounter": 0
              }
            }
            """;

    @Test
    void clearObstacleGrantsSequenceGemsGemBox25XpAchievementAndFreesBuilder() {
        MutableClock clock = new MutableClock(START);
        Account account = Account.starter(77_001L, "token", "EN")
                .withResources(100_000, 100_000, 0)
                .withGems(1_000);
        PlayerState player = PlayerState.starter(account, OBSTACLE_VILLAGE,
                GameData.getDefault(), clock);
        Village village = player.village();
        assertEquals(1, village.freeWorkers());

        // Counter 0 -> Pine Tree awards 6 gems (first Supercell sequence entry) and 10 XP
        // (construction time 10 -> floor(sqrt(10)) = 3 XP).
        int xpBefore = player.account().experience();
        assertTrue(village.clearObstacle(503000000));
        assertEquals(0, village.freeWorkers());
        assertEquals(98_000, player.account().elixir());
        clock.advance(10);
        assertTrue(village.tick());
        assertEquals(3, village.obstacles().size());
        assertEquals(1, village.freeWorkers(), "builder is released after obstacle completion");
        assertEquals(1_006, player.account().gems());
        assertEquals(xpBefore + 3, player.account().experience());
        assertEquals(1, village.obstacleClearCount());
        assertEquals(1, player.achievementProgress(23_000_009), "Nice and Tidy +1");
        assertEquals(1, player.achievementProgress(23_000_010));
        assertEquals(1, player.achievementProgress(23_000_011));

        // Counter 1 -> second sequence entry is 0 gems.
        assertTrue(village.clearObstacle(503000001));
        clock.advance(10);
        assertTrue(village.tick());
        assertEquals(1_006, player.account().gems());
        assertEquals(2, village.obstacleClearCount());
        assertEquals(2, player.achievementProgress(23_000_009));

        // Gem Box always awards 25 gems regardless of the cyclic sequence.
        assertTrue(village.clearObstacle(503000002));
        clock.advance(30);
        assertTrue(village.tick());
        assertEquals(1_031, player.account().gems());
        assertEquals(3, village.obstacleClearCount());
        assertEquals(3, player.achievementProgress(23_000_009));
        assertEquals(1, village.obstacles().size(), "one obstacle remains");

        // Counter 3 -> next sequence entry is 5 gems, via the 514 speed-up command.
        int gemsBeforeSpeedUp = player.account().gems();
        assertTrue(village.clearObstacle(503000003));
        assertTrue(village.speedUpClearing(503000003));
        assertTrue(village.obstacles().isEmpty());
        assertEquals(1, village.freeWorkers());
        assertTrue(player.account().gems() > gemsBeforeSpeedUp,
                "counter 3 awards 5 gems minus the 1-gem speed-up cost");
        Map<String, Object> saved = Json.parseObject(village.toJson());
        assertTrue(Json.getArray(saved, "obstacles").isEmpty());
        assertEquals(4, Json.getInt(Json.getObject(saved, "respawnVars"),
                "obstacleClearCounter", -1));
    }

    @Test
    void speedUpConstruction504AlsoHandlesObstacleIds() {
        MutableClock clock = new MutableClock(START);
        Account account = Account.starter(77_002L, "token", "EN")
                .withResources(100_000, 100_000, 0)
                .withGems(1_000);
        PlayerState player = PlayerState.starter(account, OBSTACLE_VILLAGE,
                GameData.getDefault(), clock);
        Village village = player.village();
        assertTrue(village.clearObstacle(503000000));
        assertFalse(village.obstacles().isEmpty());
        assertTrue(village.speedUpConstruction(503000000));
        assertEquals(3, village.obstacles().size());
        assertEquals(1, village.freeWorkers());
        assertEquals(1, village.obstacleClearCount());
    }
}
