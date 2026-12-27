package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.BuildingData;
import com.ucs.server.data.GameData.DecoData;
import com.ucs.server.data.GameData.TrapData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies every row of buildings.csv / traps.csv / decos.csv:
 * <ul>
 *   <li>its slot in newShopBuildings / newShopTraps / newShopDecos is the logical CSV row
 *       ordinal and the value is the client's per-Town-Hall limit (townhall_levels.csv) or the
 *       unlocked decoration MaxCount (decos.csv);</li>
 *   <li>commands 500 / 510 / 512 buy that exact dataId, deduct the right resource, apply the
 *       builder rules and serialize all components; 504 finishes timed buildings for gems.</li>
 * </ul>
 */
class ShopCatalogPurchaseTest {

    private static final long START = 1_800_000_000L;
    private static final int START_GOLD = 9_500_000;
    private static final int START_ELIXIR = 9_500_000;
    private static final int START_DARK_ELIXIR = 200_000;
    private static final int START_GEMS = 10_000_000;
    private static final String STARTER_VILLAGE = new AccountStore().villageJson();
    private static final int[] TH1_BUILDING_SHOP = {
            1, 0, 1, 1, 1, 1, 1, 0, 2, 0, 0, 0, 0, 0, 1, 5,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0
    };
    private static final int[] TH1_DECO_SHOP = {
            1, 4, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
    };

    @TempDir
    Path playersDir;

    static Stream<Arguments> catalogEntries() {
        GameData data = GameData.getDefault();
        List<Arguments> entries = new ArrayList<>();
        for (BuildingData building : data.buildings()) {
            entries.add(Arguments.of("BUILDING", building.globalId(), building.csvRow(),
                    building.name()));
        }
        for (TrapData trap : data.traps()) {
            entries.add(Arguments.of("TRAP", trap.globalId(), trap.csvRow(), trap.name()));
        }
        for (DecoData deco : data.decos()) {
            entries.add(Arguments.of("DECO", deco.globalId(), deco.csvRow(), deco.name()));
        }
        return entries.stream();
    }

    @ParameterizedTest(name = "{0} {3} dataId={1} csvRow={2}")
    @MethodSource("catalogEntries")
    void everyCsvRowHasItsShopSlotAndCanBePurchased(String kind, int dataId, int csvRow,
                                                    String name) {
        GameData data = GameData.getDefault();
        switch (kind) {
            case "BUILDING" -> verifyBuildingPurchase(data, dataId, csvRow);
            case "TRAP" -> verifyTrapPurchase(data, dataId, csvRow);
            case "DECO" -> verifyDecoPurchase(data, dataId, csvRow);
            default -> throw new AssertionError("unknown kind " + kind);
        }
    }

    private void verifyBuildingPurchase(GameData data, int dataId, int csvRow) {
        BuildingData bd = data.building(dataId);
        assertNotNull(bd);
        String name = bd.name();
        assertEquals(csvRow, bd.csvRow());
        assertEquals(dataId, 1_000_000 + bd.csvRow(),
                "buildings.csv row ordinal defines the GlobalID");

        PlayerState player = freshPlayer(1_000_000L + dataId, 1);
        Map<String, Object> beforeVillage = Json.parseObject(player.village().toJson());
        int[] expectedShop = data.shopBuildingLimits(0, GameData.SHOP_BUILDING_SLOTS);
        assertArrayEquals(expectedShop, intArray(Json.getArray(beforeVillage, "newShopBuildings")));
        assertEquals(data.buildingLimit(0, bd.name()), expectedShop[csvRow],
                "newShopBuildings slot " + csvRow + " (" + bd.name() + ")");
        if (dataId == 1_000_002) {
            assertEquals(1, expectedShop[csvRow], "Elixir Pump 1000002 is shop slot 2 with TH1 limit 1");
        }

        int goldBefore = player.account().gold();
        int elixirBefore = player.account().elixir();
        int darkBefore = player.account().darkElixir();
        int gemsBefore = player.account().gems();
        int expBefore = player.account().experience();
        int workersBefore = player.village().workerCount();
        int buildingsBefore = player.village().buildings().size();
        int maxIdBefore = player.village().buildings().stream()
                .mapToInt(Building::id).max().orElse(500_000_000 - 1);
        int cost = bd.buildCostAt(0);
        String buildResource = bd.buildResourceAt(0);

        CommandDispatcher.Result bought = execute(player, 1, new ByteWriter()
                .writeInt(500).writeInt(10).writeInt(10).writeInt(dataId).writeUInt(0)
                .toByteArray());
        assertEquals(1, bought.processed());
        assertTrue(bought.immediateSaveRequested(), "500 must be persisted immediately");
        assertEquals(buildingsBefore + 1, player.village().buildings().size());
        Building built = player.village().buildings().stream()
                .filter(building -> building.id() > maxIdBefore)
                .findFirst().orElseThrow(() -> new AssertionError("500 did not add " + name));
        assertEquals(dataId, built.dataId());
        assertEquals(10, built.x());
        assertEquals(10, built.y());

        if (bd.isWorkerBuilding()) {
            assertEquals(goldBefore, player.account().gold());
            assertEquals(elixirBefore, player.account().elixir());
            assertEquals(darkBefore, player.account().darkElixir());
            int expectedWorkerCost = 250 * (1 << Math.max(0, workersBefore - 1));
            assertEquals(gemsBefore - expectedWorkerCost, player.account().gems(),
                    "Builder's Hut costs 250 * 2^(workers-1) gems");
            assertEquals(workersBefore + 1, player.village().workerCount());
            assertEquals(workersBefore + 1, player.village().freeWorkers(),
                    "a new Builder's Hut finishes instantly without using a builder");
        } else {
            int expectedGold = goldBefore - ("Gold".equals(buildResource) ? cost : 0);
            int expectedElixir = elixirBefore - ("Elixir".equals(buildResource) ? cost : 0);
            int expectedDark = darkBefore - ("DarkElixir".equals(buildResource) ? cost : 0);
            int expectedGems = gemsBefore - ("Diamonds".equals(buildResource) ? cost : 0);
            assertEquals(expectedGold, player.account().gold(), name + " gold deduction");
            assertEquals(expectedElixir, player.account().elixir(), name + " elixir deduction");
            assertEquals(expectedDark, player.account().darkElixir(), name + " dark elixir deduction");
            assertEquals(expectedGems, player.account().gems(), name + " gem deduction");
            assertEquals(workersBefore, player.village().workerCount());
        }

        int constructionTime = bd.constructionTimeAt(0);
        if (bd.isWorkerBuilding() || constructionTime < 1) {
            assertFalse(built.isConstructing(), name + " has build time 0 and finishes at once");
            assertEquals(0, built.level());
            assertEquals(workersBefore + (bd.isWorkerBuilding() ? 1 : 0),
                    player.village().freeWorkers());
        } else {
            assertTrue(built.isConstructing(), name + " starts its construction timer");
            assertEquals(-1, built.level());
            assertEquals(workersBefore - 1, player.village().freeWorkers(),
                    name + " occupies one builder");
            Map<String, Object> constructing = buildingJson(
                    Json.parseObject(player.village().toJson()), built.id());
            assertEquals(-1, Json.getInt(constructing, "lvl", 999));
            assertEquals(constructionTime, Json.getInt(constructing, "const_t", -1));
        }

        int gemsBeforeSpeedUp = player.account().gems();
        CommandDispatcher.Result spedUp = execute(player, 1, new ByteWriter()
                .writeInt(504).writeInt(built.id()).writeInt(0).toByteArray());
        assertEquals(1, spedUp.processed());
        assertTrue(spedUp.immediateSaveRequested(), "504 must be persisted immediately");
        if (!bd.isWorkerBuilding() && constructionTime > 0) {
            assertEquals(gemsBeforeSpeedUp - data.speedUpCost(constructionTime),
                    player.account().gems(), name + " speed-up gem cost");
            assertTrue(player.account().avatarLevel() > 1
                            || player.account().experience() > expBefore,
                    name + " completion grants construction experience");
            assertFalse(built.isConstructing(), name + " is finished after 504");
            assertEquals(0, built.level());
            assertEquals(workersBefore, player.village().freeWorkers(),
                    name + " releases its builder after 504");
        } else {
            assertEquals(gemsBeforeSpeedUp, player.account().gems(),
                    "504 on an already finished building must not charge gems");
            assertEquals(expBefore, player.account().experience());
            assertEquals(1, player.account().avatarLevel());
            assertFalse(built.isConstructing());
            assertEquals(0, built.level());
        }

        Map<String, Object> afterVillage = Json.parseObject(player.village().toJson());
        Map<String, Object> saved = buildingJson(afterVillage, built.id());
        assertNotNull(saved, name + " must be serialized");
        assertEquals(dataId, Json.getInt(saved, "data", -1));
        assertEquals(built.id(), Json.getInt(saved, "id", -1));
        assertEquals(10, Json.getInt(saved, "x", -1));
        assertEquals(10, Json.getInt(saved, "y", -1));
        assertEquals(0, Json.getInt(saved, "lvl", -99), name + " is level 0 after completion");
        assertFalse(saved.containsKey("const_t"), name + " finished without const_t");
        if (bd.locked()) {
            assertEquals(true, saved.get("locked"), name + " keeps its locked flag");
        }

        if (bd.combat()) {
            assertTrue(saved.containsKey("ammo"), name + " CombatComponent.ammo");
            assertTrue(saved.containsKey("attack_mode"), name + " CombatComponent.attack_mode");
            assertTrue(saved.containsKey("attack_mode_war"), name + " CombatComponent.attack_mode_war");
            assertTrue(saved.containsKey("attack_mode_draft"),
                    name + " CombatComponent.attack_mode_draft");
            assertTrue(saved.containsKey("aim_angle"), name + " CombatComponent.aim_angle");
            assertTrue(saved.containsKey("aim_angle_war"), name + " CombatComponent.aim_angle_war");
        }
        if (bd.hasUnitStorage() && !bd.bunker()) {
            assertTrue(saved.get("units") instanceof List<?>, name + " UnitStorageComponent.units");
            assertEquals(bd.isSpellForge() ? 1 : 0,
                    Json.getInt(saved, "storage_type", -1),
                    name + " UnitStorageComponent.storage_type");
        }
        String produces = bd.producesResource();
        if (produces != null && !produces.isBlank()) {
            assertNotNull(Json.getObject(saved, "production"),
                    name + " ResourceProductionComponent.production");
            assertTrue(Json.getObject(saved, "production").containsKey("t_lastClick"),
                    name + " production timestamp");
            assertNotNull(saved.get("res_time"), name + " ResourceProductionComponent.res_time");
        }
        if (bd.hasUnitProduction()) {
            Map<String, Object> unitProd = Json.getObject(saved, "unit_prod");
            assertNotNull(unitProd, name + " UnitProductionComponent.unit_prod");
            assertEquals(bd.isSpellForge() ? 1 : 0,
                    Json.getInt(unitProd, "unit_type", -1),
                    name + " UnitProductionComponent.unit_type");
        }

        // Shop arrays stay aligned with the CSV row order; buying never turns them into
        // owned-object counters (the slot keeps the Town Hall limit).
        int[] afterShop = intArray(Json.getArray(afterVillage, "newShopBuildings"));
        assertArrayEquals(expectedShop, afterShop);
        assertEquals(expectedShop[csvRow], afterShop[csvRow], name + " shop slot after purchase");
    }

    private void verifyTrapPurchase(GameData data, int dataId, int csvRow) {
        TrapData trap = data.trap(dataId);
        assertNotNull(trap);
        String name = trap.name();
        assertEquals(csvRow, trap.csvRow());
        assertEquals(dataId, 12_000_000 + trap.csvRow());

        // Use TH10 shop limits so every row has a meaningful non-zero/zero limit to compare.
        PlayerState player = freshPlayer(2_000_000L + dataId, 1);
        player.village().setTownHallLevel(9);
        Map<String, Object> beforeVillage = Json.parseObject(player.village().toJson());
        int[] expectedShop = data.shopTrapLimits(9, GameData.SHOP_TRAP_SLOTS);
        assertArrayEquals(expectedShop, intArray(Json.getArray(beforeVillage, "newShopTraps")));
        assertEquals(data.buildingLimit(9, trap.name()), expectedShop[csvRow],
                "newShopTraps slot " + csvRow + " (" + trap.name() + ")");
        assertEquals(0, trap.constructionTimeAt(0), "all traps build instantly");

        // Occupy the only builder first: traps must not need a free worker.
        CommandDispatcher.Result mine = execute(player, 1, new ByteWriter()
                .writeInt(500).writeInt(20).writeInt(20).writeInt(1_000_004).writeUInt(0)
                .toByteArray());
        assertEquals(1, mine.processed());
        assertEquals(0, player.village().freeWorkers(), "builder occupied by the Gold Mine");

        int goldBefore = player.account().gold();
        int elixirBefore = player.account().elixir();
        int gemsBefore = player.account().gems();
        int trapsBefore = player.village().traps().size();
        int cost = trap.buildCostAt(0);
        String buildResource = trap.buildResourceAt(0);

        CommandDispatcher.Result bought = execute(player, 1, new ByteWriter()
                .writeInt(510).writeInt(12).writeInt(12).writeInt(dataId).writeUInt(0)
                .toByteArray());
        assertEquals(1, bought.processed());
        assertTrue(bought.immediateSaveRequested(), "510 must be persisted immediately");
        assertEquals(trapsBefore + 1, player.village().traps().size());
        int maxTrapId = player.village().traps().stream()
                .mapToInt(Trap::id).max().orElseThrow();
        Trap built = player.village().traps().stream()
                .filter(candidate -> candidate.id() == maxTrapId)
                .findFirst().orElseThrow();
        assertEquals(dataId, built.dataId());
        assertEquals(12, built.x());
        assertEquals(12, built.y());
        assertEquals(0, built.level(), "a new trap is level 0");
        assertFalse(built.isConstructing());
        assertEquals(0, player.village().freeWorkers(), "trap purchase did not allocate a builder");
        assertEquals(goldBefore - ("Gold".equals(buildResource) ? cost : 0),
                player.account().gold(), trap.name() + " gold deduction");
        assertEquals(elixirBefore - ("Elixir".equals(buildResource) ? cost : 0),
                player.account().elixir(), trap.name() + " elixir deduction");
        assertEquals(gemsBefore - ("Diamonds".equals(buildResource) ? cost : 0),
                player.account().gems(), trap.name() + " gem deduction");

        Map<String, Object> afterVillage = Json.parseObject(player.village().toJson());
        Map<String, Object> saved = trapJson(afterVillage, built.id());
        assertNotNull(saved, trap.name() + " must be serialized");
        assertEquals(dataId, Json.getInt(saved, "data", -1));
        assertEquals(12, Json.getInt(saved, "x", -1));
        assertEquals(12, Json.getInt(saved, "y", -1));
        assertEquals(0, Json.getInt(saved, "lvl", -1));
        assertFalse(saved.containsKey("const_t"));
        assertArrayEquals(expectedShop, intArray(Json.getArray(afterVillage, "newShopTraps")));
    }

    private void verifyDecoPurchase(GameData data, int dataId, int csvRow) {
        DecoData deco = data.deco(dataId);
        assertNotNull(deco);
        String name = deco.name();
        assertEquals(csvRow, deco.csvRow());
        assertEquals(dataId, 18_000_000 + deco.csvRow());

        // A high-level avatar unlocks every decoration (RequiredExpLevel <= 75).
        PlayerState player = freshPlayer(3_000_000L + dataId, 100);
        Map<String, Object> beforeVillage = Json.parseObject(player.village().toJson());
        int[] expectedShop = data.shopDecoCounts(100, GameData.SHOP_DECO_SLOTS);
        assertArrayEquals(expectedShop, intArray(Json.getArray(beforeVillage, "newShopDecos")));
        assertEquals(deco.availableInShop() ? deco.maxCount() : 0, expectedShop[csvRow],
                "newShopDecos slot " + csvRow + " (" + deco.name() + ")");

        int goldBefore = player.account().gold();
        int elixirBefore = player.account().elixir();
        int gemsBefore = player.account().gems();
        int decosBefore = player.village().decos().size();
        int cost = deco.buildCost();
        String buildResource = deco.buildResource();

        CommandDispatcher.Result bought = execute(player, 1, new ByteWriter()
                .writeInt(512).writeInt(15).writeInt(15).writeInt(dataId).writeUInt(0)
                .toByteArray());
        assertEquals(1, bought.processed());
        assertTrue(bought.immediateSaveRequested(), "512 must be persisted immediately");
        assertEquals(decosBefore + 1, player.village().decos().size());
        int maxDecoId = player.village().decos().stream()
                .mapToInt(Deco::id).max().orElseThrow();
        Deco built = player.village().decos().stream()
                .filter(candidate -> candidate.id() == maxDecoId)
                .findFirst().orElseThrow();
        assertEquals(dataId, built.dataId());
        assertEquals(15, built.x());
        assertEquals(15, built.y());
        assertEquals(goldBefore - ("Gold".equals(buildResource) ? cost : 0),
                player.account().gold(), deco.name() + " gold deduction");
        assertEquals(elixirBefore - ("Elixir".equals(buildResource) ? cost : 0),
                player.account().elixir(), deco.name() + " elixir deduction");
        assertEquals(gemsBefore - ("Diamonds".equals(buildResource) ? cost : 0),
                player.account().gems(), deco.name() + " gem deduction");

        Map<String, Object> afterVillage = Json.parseObject(player.village().toJson());
        Map<String, Object> saved = decoJson(afterVillage, built.id());
        assertNotNull(saved, deco.name() + " must be serialized");
        assertEquals(dataId, Json.getInt(saved, "data", -1));
        assertEquals(15, Json.getInt(saved, "x", -1));
        assertEquals(15, Json.getInt(saved, "y", -1));
        assertFalse(saved.containsKey("lvl"), "decorations have no lvl field");
        assertFalse(saved.containsKey("const_t"));
        assertArrayEquals(expectedShop, intArray(Json.getArray(afterVillage, "newShopDecos")));
    }

    @Test
    void shopArraysUseCsvRowOrderAndMatchNativeClientTownHallOneTemplate() {
        GameData data = GameData.getDefault();
        for (int i = 0; i < data.buildings().size(); i++) {
            assertEquals(i, data.buildings().get(i).csvRow());
            assertEquals(1_000_000 + i, data.buildings().get(i).globalId());
        }
        for (int i = 0; i < data.traps().size(); i++) {
            assertEquals(i, data.traps().get(i).csvRow());
            assertEquals(12_000_000 + i, data.traps().get(i).globalId());
        }
        for (int i = 0; i < data.decos().size(); i++) {
            assertEquals(i, data.decos().get(i).csvRow());
            assertEquals(18_000_000 + i, data.decos().get(i).globalId());
        }
        // Concrete CSV row slots (not arithmetic on IDs).
        assertEquals(1, data.building(1_000_001).csvRow(), "Town Hall row 1 -> slot 1");
        assertEquals(2, data.building(1_000_002).csvRow(), "Elixir Pump row 2 -> slot 2");
        assertEquals(3, data.building(1_000_003).csvRow(), "Elixir Storage row 3");
        assertEquals(4, data.building(1_000_004).csvRow(), "Gold Mine row 4");
        assertEquals(5, data.building(1_000_005).csvRow(), "Gold Storage row 5");
        assertEquals(6, data.building(1_000_006).csvRow(), "Barrack row 6");
        assertEquals(7, data.building(1_000_007).csvRow(), "Laboratory row 7");
        assertEquals(8, data.building(1_000_008).csvRow(), "Cannon row 8");
        assertEquals(14, data.building(1_000_014).csvRow(), "Alliance Castle row 14");
        assertEquals(15, data.building(1_000_015).csvRow(), "Worker Building row 15");
        assertEquals(19, data.building(1_000_019).csvRow(), "Tesla row 19");
        assertEquals(22, data.building(1_000_022).csvRow(), "Barbarian King altar row 22");
        assertEquals(25, data.building(1_000_025).csvRow(), "Archer Queen altar row 25");
        assertEquals(30, data.building(1_000_030).csvRow(), "Grand Warden altar row 30");
        assertEquals(31, data.building(1_000_031).csvRow(), "Ancient Artillery row 31");
        assertEquals(32, data.building(1_000_032).csvRow(), "Bomb Tower row 32");

        PlayerState starter = freshPlayer(4_000_000L, 1);
        Map<String, Object> root = Json.parseObject(starter.village().toJson());
        assertArrayEquals(TH1_BUILDING_SHOP,
                intArray(Json.getArray(root, "newShopBuildings")),
                "TH1 newShopBuildings matches buildings.csv row count (33 slots, like building_levels.json)");
        assertArrayEquals(new int[10], intArray(Json.getArray(root, "newShopTraps")),
                "TH1 has no trap limits yet");
        assertArrayEquals(TH1_DECO_SHOP, intArray(Json.getArray(root, "newShopDecos")),
                "TH1 level-1 newShopDecos matches townhall1.json (only unlocked decorations)");

        // High avatar level unlocks every deco MaxCount at its own CSV row.
        PlayerState highLevel = freshPlayer(4_000_001L, 100);
        int[] decos = intArray(Json.getArray(
                Json.parseObject(highLevel.village().toJson()), "newShopDecos"));
        for (DecoData deco : data.decos()) {
            assertEquals(deco.availableInShop() ? deco.maxCount() : 0,
                    decos[deco.csvRow()],
                    "deco " + deco.name() + " slot " + deco.csvRow());
        }
        assertEquals(0, decos[37], "BK Statue (IsRed=true) is not offered by the shop");
        // TH10 shop limits (internal level 9) from townhall_levels.csv / traps.csv rows.
        highLevel.village().setTownHallLevel(9);
        Map<String, Object> th10 = Json.parseObject(highLevel.village().toJson());
        assertArrayEquals(new int[] {6, 6, 5, 0, 0, 5, 5, 0, 3, 1},
                intArray(Json.getArray(th10, "newShopTraps")),
                "TH10 trap limits follow traps.csv row order (row 9 = FreezeBomb limit 1)");
    }

    @Test
    void elixirPump1000002AtStarterTownHallOneIsPurchasableSpedUpAndPersisted() throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(5_000_001L, 0L, "token-pump", "EN");
        assertEquals(0, player.account().townHallLevel(), "fresh profile is displayed TH1");
        assertEquals(1, player.village().freeWorkers());

        Map<String, Object> before = Json.parseObject(player.village().toJson());
        assertArrayEquals(TH1_BUILDING_SHOP,
                intArray(Json.getArray(before, "newShopBuildings")));
        assertEquals(1, Json.intValue(
                Json.getArray(before, "newShopBuildings").get(2), -1),
                "Elixir Pump 1000002 lives in slot 2 with TH1 limit 1");

        int goldBefore = player.account().gold();
        int gemsBefore = player.account().gems();
        CommandDispatcher.Result bought = execute(player, 1, new ByteWriter()
                .writeInt(500).writeInt(15).writeInt(15).writeInt(1_000_002).writeUInt(0)
                .toByteArray());
        assertEquals(1, bought.processed());
        assertTrue(bought.immediateSaveRequested());
        assertEquals(goldBefore - 150, player.account().gold(), "Elixir Pump costs 150 gold");
        Building pump = player.village().buildings().stream()
                .filter(building -> building.dataId() == 1_000_002)
                .findFirst().orElseThrow();
        assertEquals(500_000_005, pump.id());
        assertEquals(-1, pump.level());
        assertTrue(pump.isConstructing());
        assertEquals(0, player.village().freeWorkers());

        Map<String, Object> constructing = Json.parseObject(player.village().toJson());
        Map<String, Object> pumpJson = buildingJson(constructing, pump.id());
        assertEquals(-1, Json.getInt(pumpJson, "lvl", 999));
        assertEquals(10, Json.getInt(pumpJson, "const_t", -1));
        assertEquals(1, Json.intValue(
                Json.getArray(constructing, "newShopBuildings").get(2), -1),
                "buying the pump keeps the TH1 shop limit slot at 1");

        CommandDispatcher.Result spedUp = execute(player, 1, new ByteWriter()
                .writeInt(504).writeInt(pump.id()).writeInt(0).toByteArray());
        assertEquals(1, spedUp.processed());
        assertTrue(spedUp.immediateSaveRequested());
        assertEquals(gemsBefore - 1, player.account().gems(),
                "10-second construction speed-up costs SPEED_UP_DIAMOND_COST_1_MIN = 1 gem");
        assertFalse(pump.isConstructing());
        assertEquals(0, pump.level());
        assertEquals(1, player.village().freeWorkers());

        Map<String, Object> finished = Json.parseObject(player.village().toJson());
        Map<String, Object> finishedPump = buildingJson(finished, pump.id());
        assertEquals(0, Json.getInt(finishedPump, "lvl", 999));
        assertFalse(finishedPump.containsKey("const_t"));
        assertNotNull(Json.getObject(finishedPump, "production"));
        assertNotNull(finishedPump.get("res_time"));
        assertArrayEquals(TH1_BUILDING_SHOP,
                intArray(Json.getArray(finished, "newShopBuildings")));

        store.savePlayerNow(player);
        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState loaded = reopened.loginPlayer(5_000_001L, 0L, null, "EN");
        Building loadedPump = loaded.village().buildings().stream()
                .filter(building -> building.id() == pump.id())
                .findFirst().orElseThrow();
        assertEquals(1_000_002, loadedPump.dataId());
        assertEquals(0, loadedPump.level());
        assertFalse(loadedPump.isConstructing());
        assertEquals(15, loadedPump.x());
        assertEquals(15, loadedPump.y());
        Map<String, Object> reloaded = Json.parseObject(loaded.village().toJson());
        assertNotNull(Json.getObject(buildingJson(reloaded, pump.id()), "production"));
        assertArrayEquals(TH1_BUILDING_SHOP,
                intArray(Json.getArray(reloaded, "newShopBuildings")));
        assertEquals(goldBefore - 150, loaded.account().gold());
        assertEquals(gemsBefore - 1, loaded.account().gems());
    }

    @Test
    void wallsTrapsAndDecorationsDoNotNeedAFreeBuilderWhileBuildingsDo() {
        GameData data = GameData.getDefault();
        PlayerState player = freshPlayer(6_000_000L, 1);
        int goldBeforeMine = player.account().gold();
        int elixirBeforeMine = player.account().elixir();

        // Occupy the only builder with a 10-second Gold Mine (150 elixir).
        execute(player, 1, new ByteWriter()
                .writeInt(500).writeInt(20).writeInt(20).writeInt(1_000_004).writeUInt(0)
                .toByteArray());
        assertEquals(0, player.village().freeWorkers());
        assertEquals(elixirBeforeMine - 150, player.account().elixir());
        int buildingCount = player.village().buildings().size();

        // A regular building is rejected without a free builder and no resource is deducted.
        execute(player, 1, new ByteWriter()
                .writeInt(500).writeInt(25).writeInt(25).writeInt(1_000_008).writeUInt(0)
                .toByteArray());
        assertEquals(buildingCount, player.village().buildings().size(),
                "Cannon needs a free builder");
        assertEquals(goldBeforeMine, player.account().gold());

        // A wall builds instantly without a builder (50 gold).
        execute(player, 1, new ByteWriter()
                .writeInt(500).writeInt(22).writeInt(22).writeInt(1_000_010).writeUInt(0)
                .toByteArray());
        assertEquals(buildingCount + 1, player.village().buildings().size());
        assertEquals(goldBeforeMine - 50, player.account().gold());
        Building wall = player.village().buildings().stream()
                .filter(building -> building.dataId() == 1_000_010)
                .findFirst().orElseThrow();
        assertEquals(0, wall.level());
        assertFalse(wall.isConstructing());
        assertEquals(0, player.village().freeWorkers(), "wall did not occupy or need a builder");

        // Trap (Mine, 400 gold) and decoration (Torch, 500 elixir) also build immediately.
        int goldBeforeTrap = player.account().gold();
        int elixirBeforeDeco = player.account().elixir();
        execute(player, 2, new ByteWriter()
                .writeInt(510).writeInt(23).writeInt(23).writeInt(12_000_000).writeUInt(0)
                .writeInt(512).writeInt(24).writeInt(24).writeInt(18_000_001).writeUInt(0)
                .toByteArray());
        assertEquals(1, player.village().traps().size());
        assertEquals(0, player.village().traps().get(0).level());
        assertFalse(player.village().traps().get(0).isConstructing());
        assertEquals(1, player.village().decos().size());
        assertEquals(18_000_001, player.village().decos().get(0).dataId());
        assertEquals(goldBeforeTrap - 400, player.account().gold());
        assertEquals(elixirBeforeDeco - 500, player.account().elixir());
        assertEquals(0, player.village().freeWorkers());
        assertArrayEquals(data.shopTrapLimits(0, 10),
                intArray(Json.getArray(Json.parseObject(player.village().toJson()), "newShopTraps")));
    }

    private static PlayerState freshPlayer(long userId, int avatarLevel) {
        MutableClock clock = new MutableClock(START);
        Account account = Account.starter(userId, "token", "EN")
                .withAvatarProgress(avatarLevel, 0)
                .withResources(START_GOLD, START_ELIXIR, START_DARK_ELIXIR)
                .withGems(START_GEMS);
        return PlayerState.starter(account, STARTER_VILLAGE, GameData.getDefault(), clock);
    }

    private static CommandDispatcher.Result execute(PlayerState player, int count,
                                                    byte[] commands) {
        byte[] frame = new ByteWriter()
                .writeInt(100)
                .writeInt(0)
                .writeInt(count)
                .writeBytes(commands)
                .toByteArray();
        return CommandDispatcher.process(ExecuteCommandsMessage.decode(frame), player);
    }

    private static int[] intArray(List<Object> array) {
        assertNotNull(array);
        int[] values = new int[array.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = Json.intValue(array.get(i), Integer.MIN_VALUE);
        }
        return values;
    }

    private static Map<String, Object> buildingJson(Map<String, Object> village, int id) {
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return null;
    }

    private static Map<String, Object> trapJson(Map<String, Object> village, int id) {
        for (Object element : Json.getArray(village, "traps")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return null;
    }

    private static Map<String, Object> decoJson(Map<String, Object> village, int id) {
        for (Object element : Json.getArray(village, "decos")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return null;
    }
}
