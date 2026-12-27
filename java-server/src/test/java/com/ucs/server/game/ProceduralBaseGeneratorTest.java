package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.BuildingData;
import com.ucs.server.data.GameData.TrapData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProceduralBaseGeneratorTest {

    private static final int GRID = 44;

    @Test
    void generatesValidNonOverlappingBasesForAllTownHalls() {
        GameData data = GameData.getDefault();
        for (int displayedTH = 1; displayedTH <= 11; displayedTH++) {
            for (int seed = 1; seed <= 4; seed++) {
                int internalTH = displayedTH - 1;
                long attackerId = 555_000L + displayedTH;
                ProceduralBaseGenerator.GeneratedBase base =
                        ProceduralBaseGenerator.generateForTownHall(displayedTH, attackerId, 120,
                                new Random(displayedTH * 1000L + seed));
                Account account = base.account();
                assertEquals(internalTH, account.townHallLevel(), "internal zero-based Town Hall");
                assertEquals(internalTH, base.townHallLevel());
                assertEquals(displayedTH, base.displayedTownHallLevel());
                assertNotNull(account.name());
                assertFalse(account.name().isBlank());
                assertTrue(account.userId() >= 800_000_000L);
                assertTrue(account.userId() != attackerId, "ClientHome.Id must differ from attacker");
                assertTrue(account.trophies() >= 0 && account.trophies() < 20_000);

                Map<String, Object> root = Json.parseObject(base.villageJson());
                assertEquals(1, Json.getInt(root, "exp_ver", -1));
                assertTrue(root.containsKey("exp_ver"));
                assertTrue(root.containsKey("android_client"));
                assertEquals(0, Json.getInt(root, "active_layout", -1));
                assertEquals(999, Json.getInt(root, "last_news_seen", -1));
                assertTrue(root.containsKey("respawnVars"));
                assertTrue(root.containsKey("cooldowns"));

                boolean[][] occupied = new boolean[GRID][GRID];
                Map<Integer, Integer> buildingCounts = new HashMap<>();
                Map<Integer, Integer> trapCounts = new HashMap<>();

                List<Object> buildings = Json.getArray(root, "buildings");
                assertNotNull(buildings);
                assertFalse(buildings.isEmpty());
                int townHalls = 0;
                int minWallX = Integer.MAX_VALUE;
                int maxWallX = Integer.MIN_VALUE;
                int minWallY = Integer.MAX_VALUE;
                int maxWallY = Integer.MIN_VALUE;
                int townHallCenterX = -1;
                int townHallCenterY = -1;
                for (Object element : buildings) {
                    Map<String, Object> entry = Json.asObject(element);
                    int dataId = Json.getInt(entry, "data", 0);
                    int level = Json.getInt(entry, "lvl", -99);
                    int x = Json.getInt(entry, "x", -99);
                    int y = Json.getInt(entry, "y", -99);
                    int id = Json.getInt(entry, "id", -1);
                    BuildingData type = data.building(dataId);
                    assertNotNull(type, "unknown building dataId " + dataId);
                    assertTrue(id >= 500_000_000, "building id assigned");
                    assertTrue(type.width() > 0 && type.height() > 0);
                    assertTrue(x >= 2 && y >= 2 && x + type.width() - 1 <= 41
                                    && y + type.height() - 1 <= 41,
                            "TH" + displayedTH + " building " + dataId + " at " + x + "," + y
                                    + " is outside 2..41");
                    assertFalse(overlaps(occupied, x, y, type.width(), type.height()),
                            "overlap for building " + dataId + " at " + x + "," + y);
                    occupy(occupied, x, y, type.width(), type.height());
                    buildingCounts.merge(dataId, 1, Integer::sum);

                    if (dataId == 1_000_001) {
                        townHalls++;
                        assertEquals(internalTH, level, "Town Hall level matches target TH");
                        assertTrue(x <= 21 && x + type.width() - 1 >= 21
                                        && y <= 21 && y + type.height() - 1 >= 21,
                                "Town Hall is centered in the 44x44 grid");
                        townHallCenterX = x + (type.width() - 1) / 2;
                        townHallCenterY = y + (type.height() - 1) / 2;
                    } else {
                        assertTrue(level >= 0, "building level non-negative");
                        assertTrue(level <= type.maxLevelForTownHall(displayedTH),
                                "building " + type.name() + " level " + level
                                        + " exceeds TH" + displayedTH + " cap "
                                        + type.maxLevelForTownHall(displayedTH));
                    }
                    if (dataId == 1_000_010) {
                        minWallX = Math.min(minWallX, x);
                        maxWallX = Math.max(maxWallX, x);
                        minWallY = Math.min(minWallY, y);
                        maxWallY = Math.max(maxWallY, y);
                    }
                    if (type.hasUnitStorage() && !type.bunker()) {
                        assertTrue(entry.containsKey("units"));
                        assertTrue(entry.containsKey("storage_type"));
                    }
                    if (type.hasUnitProduction()) {
                        Map<String, Object> unitProd = Json.getObject(entry, "unit_prod");
                        assertNotNull(unitProd, "unit_prod required for " + type.name());
                        assertEquals(type.isSpellForge() ? 1 : 0,
                                Json.getInt(unitProd, "unit_type", -1));
                    }
                    if (type.combat()) {
                        assertTrue(entry.containsKey("ammo"), "ammo for combat building");
                        assertTrue(entry.containsKey("attack_mode"));
                        assertTrue(entry.containsKey("attack_mode_war"));
                    } else if (type.ammoCount() > 0) {
                        assertEquals(type.ammoCount(), Json.getInt(entry, "ammo", -1));
                    }
                }
                assertEquals(1, townHalls, "exactly one Town Hall");
                assertTrue(townHallCenterX >= 0);

                List<Object> traps = Json.getArray(root, "traps");
                assertNotNull(traps);
                for (Object element : traps) {
                    Map<String, Object> entry = Json.asObject(element);
                    int dataId = Json.getInt(entry, "data", 0);
                    int level = Json.getInt(entry, "lvl", -99);
                    int x = Json.getInt(entry, "x", -99);
                    int y = Json.getInt(entry, "y", -99);
                    TrapData type = data.trap(dataId);
                    assertNotNull(type, "unknown trap dataId " + dataId);
                    assertTrue(type.width() > 0 && type.height() > 0);
                    assertTrue(x >= 2 && y >= 2 && x + type.width() - 1 <= 41
                            && y + type.height() - 1 <= 41);
                    assertFalse(overlaps(occupied, x, y, type.width(), type.height()),
                            "trap overlap at " + x + "," + y);
                    occupy(occupied, x, y, type.width(), type.height());
                    assertTrue(level >= 0 && level <= type.maxLevelForTownHall(displayedTH));
                    trapCounts.merge(dataId, 1, Integer::sum);
                }

                // Every standard building/trap type is present up to its exact TH limit.
                for (BuildingData type : data.buildings()) {
                    if (type.isTownHall() || "Npc".equalsIgnoreCase(type.buildingClass())) {
                        continue;
                    }
                    int limit = data.buildingLimit(internalTH, type.name());
                    int expected;
                    if (type.globalId() == 1_000_015) {
                        expected = Math.min(limit, Math.max(1, (displayedTH + 1) / 2));
                    } else if (type.globalId() == 1_000_010) {
                        expected = type.maxLevelForTownHall(displayedTH) >= 0 ? limit : 0;
                    } else if (limit > 0 && type.maxLevelForTownHall(displayedTH) >= 0) {
                        expected = limit;
                    } else {
                        expected = 0;
                    }
                    assertEquals(expected, buildingCounts.getOrDefault(type.globalId(), 0),
                            "TH" + displayedTH + " count for " + type.name()
                                    + " (id " + type.globalId() + ")");
                }
                for (int trapId = 12_000_000; trapId < 12_000_000 + 32; trapId++) {
                    TrapData trap = data.trap(trapId);
                    if (trap == null) {
                        continue;
                    }
                    int limit = data.buildingLimit(internalTH, trap.name());
                    boolean excluded = trap.name().equals("Halloweenbomb")
                            || trap.name().equals("Slowbomb")
                            || trap.name().equals("SantaTrap");
                    int expected = !excluded && limit > 0
                            && trap.maxLevelForTownHall(displayedTH) >= 0 ? limit : 0;
                    assertEquals(expected, trapCounts.getOrDefault(trapId, 0),
                            "TH" + displayedTH + " trap count for " + trap.name());
                }

                // newShopBuildings/newShopTraps/newShopDecos carry per-CSV-row shop limits
                // (townhall_levels.csv cumulative limits and unlocked deco MaxCounts), not owned counts.
                List<Object> shopBuildings = Json.getArray(root, "newShopBuildings");
                assertEquals(33, shopBuildings.size());
                int[] expectedBuildings = data.shopBuildingLimits(internalTH, 33);
                for (int index = 0; index < 33; index++) {
                    assertEquals(expectedBuildings[index],
                            Json.intValue(shopBuildings.get(index), -1),
                            "newShopBuildings[" + index + "] TH" + displayedTH);
                }
                assertEquals(0, Json.intValue(shopBuildings.get(1), -1), "Town Hall slot is 0");
                assertEquals(5, Json.intValue(shopBuildings.get(15), -1),
                        "index 15 is the Builder's Hut shop limit");
                List<Object> shopTraps = Json.getArray(root, "newShopTraps");
                assertEquals(10, shopTraps.size());
                int[] expectedTraps = data.shopTrapLimits(internalTH, 10);
                for (int index = 0; index < 10; index++) {
                    assertEquals(expectedTraps[index],
                            Json.intValue(shopTraps.get(index), -1),
                            "newShopTraps[" + index + "] TH" + displayedTH);
                }
                List<Object> shopDecos = Json.getArray(root, "newShopDecos");
                assertEquals(38, shopDecos.size());
                int[] expectedDecos = data.shopDecoCounts(account.avatarLevel(), 38);
                for (int index = 0; index < 38; index++) {
                    assertEquals(expectedDecos[index],
                            Json.intValue(shopDecos.get(index), -1),
                            "newShopDecos[" + index + "] TH" + displayedTH);
                }

                // TH progression: required key buildings appear from their TH onward.
                if (displayedTH >= 2) {
                    assertTrue(buildingCounts.getOrDefault(1_000_010, 0) > 0, "walls from TH2");
                    assertTrue(minWallX < townHallCenterX && maxWallX > townHallCenterX
                                    && minWallY < townHallCenterY && maxWallY > townHallCenterY,
                            "wall rings enclose the Town Hall");
                }
                if (displayedTH >= 3) {
                    assertTrue(buildingCounts.getOrDefault(1_000_007, 0) >= 1, "Laboratory from TH3");
                    assertTrue(buildingCounts.getOrDefault(1_000_013, 0) >= 1, "Mortar from TH3");
                }
                if (displayedTH >= 4) {
                    assertTrue(buildingCounts.getOrDefault(1_000_012, 0) >= 1, "Air Defense from TH4");
                }
                if (displayedTH >= 5) {
                    assertTrue(buildingCounts.getOrDefault(1_000_011, 0) >= 1, "Wizard Tower from TH5");
                }
                if (displayedTH >= 7) {
                    assertTrue(buildingCounts.getOrDefault(1_000_019, 0) >= 1, "Tesla from TH7");
                    assertTrue(buildingCounts.getOrDefault(1_000_022, 0) >= 1, "Barbarian King altar");
                }
                if (displayedTH >= 9) {
                    assertTrue(buildingCounts.getOrDefault(1_000_021, 0) >= 1, "X-Bow from TH9");
                    assertTrue(buildingCounts.getOrDefault(1_000_025, 0) >= 1, "Archer Queen altar");
                }
                if (displayedTH >= 10) {
                    assertTrue(buildingCounts.getOrDefault(1_000_027, 0) >= 1, "Inferno from TH10");
                }
                if (displayedTH >= 11) {
                    assertTrue(buildingCounts.getOrDefault(1_000_031, 0) >= 1, "Eagle Artillery TH11");
                    assertTrue(buildingCounts.getOrDefault(1_000_030, 0) >= 1, "Grand Warden TH11");
                }

                // Realistic resources bounded by the generated village storage capacity.
                assertTrue(account.gold() > 0 && account.gold() <= base.goldCapacity(),
                        "gold within TH capacity");
                assertTrue(account.elixir() > 0 && account.elixir() <= base.elixirCapacity(),
                        "elixir within TH capacity");
                assertTrue(account.darkElixir() >= 0
                        && account.darkElixir() <= base.darkElixirCapacity());
                if (base.darkElixirCapacity() > 0) {
                    assertTrue(account.darkElixir() > 0);
                } else {
                    assertEquals(0, account.darkElixir());
                }
                assertTrue(base.goldCapacity() > 0 && base.elixirCapacity() > 0);
            }
        }
    }

    @Test
    void proceduralTargetTownHallStaysWithinOneLevelOfAttacker() {
        for (int attackerTH = 0; attackerTH <= 10; attackerTH++) {
            int low = Math.max(0, attackerTH - 1);
            int high = Math.min(10, attackerTH + 1);
            for (int i = 0; i < 20; i++) {
                ProceduralBaseGenerator.GeneratedBase base =
                        ProceduralBaseGenerator.generateForAttacker(attackerTH, 777_000L + i, 50,
                                new Random(attackerTH * 100L + i));
                assertTrue(base.townHallLevel() >= low && base.townHallLevel() <= high,
                        "target TH " + base.townHallLevel() + " not in [" + low + "," + high + "]");
                assertTrue(base.account().userId() != 777_000L + i);
                assertTrue(base.villageJson().contains("\"data\":1000001"));
            }
        }
    }

    @Test
    void matchmakingPicksRealPlayersAboutThirtyPercentAndProceduralBasesOtherwise() {
        AccountStore store = new AccountStore();
        long victimId = 313_131L;
        PlayerState victim = store.loginPlayer(victimId, 0L, "victim-token", "EN");
        long attackerId = 414_141L;
        PlayerState attacker = store.loginPlayer(attackerId, 0L, "attacker-token", "EN");
        attacker.replaceAccount(attacker.account().withResources(1_000_000, 1_000_000, 0));

        BattleSession session = new BattleSession(attacker, store, new Random(20_260_724L));
        int realPlayers = 0;
        int procedural = 0;
        for (int i = 0; i < 100; i++) {
            BattleSession.BattleTarget target = session.searchOpponent();
            assertTrue(target.userId() != attackerId, "target must not be the attacker");
            assertTrue(target.villageJson().contains("\"data\":1000001"));
            if (target.isRealPlayer()) {
                assertEquals(victimId, target.userId());
                realPlayers++;
            } else {
                procedural++;
                assertTrue(target.userId() >= 800_000_000L);
                assertTrue(Math.abs(target.townHallLevel() - attacker.account().townHallLevel()) <= 1);
            }
        }
        assertEquals(100, realPlayers + procedural);
        assertTrue(procedural > 0, "procedural bases must be generated too");
        assertTrue(realPlayers >= 10 && realPlayers <= 50,
                "real stored players picked with ~30% probability, got " + realPlayers + "/100");
        assertTrue(victimId != attackerId);
    }

    private static boolean overlaps(boolean[][] occupied, int x, int y, int width, int height) {
        if (x < 0 || y < 0 || x + width > GRID || y + height > GRID) {
            return true;
        }
        for (int dx = 0; dx < width; dx++) {
            for (int dy = 0; dy < height; dy++) {
                if (occupied[x + dx][y + dy]) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void occupy(boolean[][] occupied, int x, int y, int width, int height) {
        for (int dx = 0; dx < width; dx++) {
            for (int dy = 0; dy < height; dy++) {
                occupied[x + dx][y + dy] = true;
            }
        }
    }
}
