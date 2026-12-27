package com.ucs.server.model;

import com.ucs.server.data.GameData;
import com.ucs.server.game.Building;
import com.ucs.server.json.Json;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline timer restoration based on lastLogin/lastTickSaved in players/<id>.json. */
class OfflineTimerRestoreTest {

    private static final long START = 1_800_000_000L;
    private static final long USER_ID = 42L;
    private static final int BARRACK = 500_000_010;
    private static final int ALTAR_BK = 500_000_020;
    private static final int BARBARIAN = 4_000_000;
    private static final int HERO_BK = 28_000_000;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000015,"id":500000001,"lvl":0,"x":1,"y":1},
                {"data":1000015,"id":500000003,"lvl":0,"x":2,"y":1},
                {"data":1000015,"id":500000004,"lvl":0,"x":3,"y":1},
                {"data":1000006,"id":500000010,"lvl":0,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000022,"id":500000020,"lvl":0,"x":7,"y":7},
                {"data":1000000,"id":500000002,"lvl":0,"x":10,"y":10,"units":[]},
                {"data":1000020,"id":500000109,"lvl":0,"x":15,"y":15,"units":[],"unit_prod":{"unit_type":1}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    @TempDir
    Path tempDir;

    private static Building building(PlayerState player, int id) {
        return player.village().buildings().stream()
                .filter(b -> b.id() == id)
                .findFirst().orElse(null);
    }

    @Test
    void offlineElapsedTimeFromLastTickSavedCompletesBuildingTrainingHeroAndShieldTimers() throws Exception {
        Path playersDir = tempDir.resolve("players");
        MutableClock clock = new MutableClock(START);
        GameData data = GameData.getDefault();
        AccountStore store = AccountStore.openWithTemplate(playersDir, VILLAGE_JSON, data, clock);
        PlayerState player = store.loginPlayer(USER_ID, 0L, "token", "EN");
        player.replaceAccount(player.account()
                .withResources(5_000_000, 5_000_000, 100_000).withGems(1_000));

        // Start barracks training, a building construction timer and a hero upgrade at START.
        assertTrue(player.village().trainUnit(BARRACK, BARBARIAN, 1));
        assertTrue(player.village().upgradeBuilding(500_000002, false),
                "Army Camp upgrade starts a construction timer");
        Building altar = building(player, ALTAR_BK);
        assertNotNull(altar);
        assertTrue(player.village().upgradeHero(ALTAR_BK));
        GameData.ShieldData shield = data.shield(20_000_001); // Shield 1D, 24h
        assertNotNull(shield);
        assertTrue(player.buyShield(shield, START));

        store.savePlayerNow(player);
        Map<String, Object> saved = Json.parseObject(Files.readString(
                playersDir.resolve(USER_ID + ".json"), StandardCharsets.UTF_8));
        assertEquals(START, Json.getLong(saved, "lastLogin", -1L));
        assertEquals(START, Json.getLong(saved, "lastTickSaved", -1L));

        // Log back in 13 hours later: all elapsed timers must advance from START, not from now.
        long offline = 13L * 3600L + 123L;
        clock.advance(offline);
        AccountStore reopened = AccountStore.openWithTemplate(playersDir, VILLAGE_JSON, data, clock);
        PlayerState loaded = reopened.loginPlayer(USER_ID, 0L, null, "EN");
        assertEquals(START, loaded.village().lastTickSaved(),
                "loaded village timers must stay anchored to saved lastTickSaved until login tick");

        loaded.village().tick();
        assertEquals(clock.getAsLong(), loaded.village().lastTickSaved());

        assertTrue(loaded.unitCount(BARBARIAN) >= 1, "queued troop finished during offline time");
        assertTrue(building(loaded, BARRACK).productionQueue().isEmpty());

        Building camp = building(loaded, 500_000002);
        assertNotNull(camp);
        assertFalse(camp.isConstructing(), "construction finished during offline time");

        Building loadedAltar = building(loaded, ALTAR_BK);
        assertNotNull(loadedAltar);
        assertFalse(loadedAltar.isUpgradingHero(), "hero upgrade finished during offline time");
        assertEquals(1, loaded.heroUpgradeLevel(HERO_BK));
        assertEquals(PlayerState.HERO_STATE_READY, loaded.heroState(HERO_BK));
        assertEquals(PlayerState.HERO_HEALTH_READY, loaded.heroHealthValue(HERO_BK));

        loaded.refreshShieldTimes(clock.getAsLong());
        assertEquals(24 * 3600 - offline, loaded.shieldTime(),
                "shield remaining is reduced by the offline elapsed seconds");
    }

    @Test
    void missingOrBrokenLastLoginFallsBackToNowWithoutStoppingTimers() throws Exception {
        Path playersDir = tempDir.resolve("players");
        MutableClock clock = new MutableClock(START);
        GameData data = GameData.getDefault();
        AccountStore store = AccountStore.openWithTemplate(playersDir, VILLAGE_JSON, data, clock);
        PlayerState player = store.loginPlayer(USER_ID, 0L, "token", "EN");
        player.replaceAccount(player.account().withResources(5_000_000, 5_000_000, 100_000));
        assertTrue(player.village().upgradeBuilding(500_000002, false));
        store.savePlayerNow(player);

        Path file = playersDir.resolve(USER_ID + ".json");
        Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        root.remove("lastLogin");
        root.put("lastTickSaved", "not-a-timestamp");
        Files.writeString(file, Json.stringify(root), StandardCharsets.UTF_8);

        clock.advance(1_000);
        AccountStore reopened = AccountStore.openWithTemplate(playersDir, VILLAGE_JSON, data, clock);
        PlayerState loaded = reopened.loginPlayer(USER_ID, 0L, null, "EN");
        assertEquals(clock.getAsLong(), loaded.village().lastTickSaved(),
                "broken timestamp must fall back to current Unix time");
        loaded.village().tick();
        Building camp = building(loaded, 500_000002);
        assertNotNull(camp);
        assertTrue(camp.isConstructing(), "timer still runs from now instead of crashing/resetting");
    }
}
