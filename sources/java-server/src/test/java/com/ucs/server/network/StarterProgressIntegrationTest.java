package com.ucs.server.network;

import com.ucs.server.game.BattleSession;
import com.ucs.server.game.Building;
import com.ucs.server.game.CommandDispatcher;
import com.ucs.server.json.Json;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.Slot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end persistence tests for the clean 1-TH starter profile, tutorial progress,
 * achievements and village layouts (store + command dispatcher + packet encoding + reload).
 */
class StarterProgressIntegrationTest {

    private static final long START = 1_800_000_000L;
    private static final long USER_ID = 501_001L;
    private static final int TOWN_HALL_ID = 500_000_000;
    private static final int GOLD_MINE_ID = 500_000_001;
    private static final int ARMY_CAMP_ID = 500_000_002;
    private static final int WIZARD_ID = 4_000_006;
    private static final String STARTER_RESOURCE = "/offlinedata/starting_home_with_obstacles.json";

    @TempDir
    Path playersDir;

    @Test
    void cleanStarterIsTownHall1AndTutorialProgressSurvivesSaveAndReconnect() throws IOException {
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(USER_ID, 0L, "token-starter", "EN");

        assertEquals(0, player.account().townHallLevel(),
                "C# starting_home_with_obstacles.json Town Hall lvl=0 is displayed Town Hall 1");
        assertEquals(0, player.account().tutorialSteps());
        assertEquals("NoNameYet", player.account().name());
        assertFalse(player.account().nameChosen());
        assertEquals(0, player.village().activeLayout());
        assertEquals(5, player.village().buildings().size(),
                "clean C# starter has TH, Gold Mine, Army Camp, Builder Hut, locked Clan Castle");
        assertEquals(49, player.village().obstacles().size(),
                "clean C# starter has 49 obstacles like starting_home_with_obstacles.json");
        Building townHall = buildingById(player, TOWN_HALL_ID);
        assertEquals(1_000_001, townHall.dataId(), "first starter building is the Town Hall");
        assertEquals(0, townHall.level(), "Town Hall lvl=0 (displayed TH1)");
        assertEquals(store.villageJson(), readResource(STARTER_RESOURCE));

        OwnHomeInfo before = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(player, START), player.account());
        assertEquals(0, before.avatar().townHallLevel());
        assertEquals(0, before.avatar().tutorialSteps());
        assertEquals("NoNameYet", before.avatar().name());
        assertFalse(before.villageJson().contains("\"tutorials\""));
        // C# GameObjectManager.Save fields required by the tutorial/shop/news UI after battle.
        // newShopBuildings carries TH1 per-row shop limits from townhall_levels.csv (CSV row
        // ordinal: 0 Troop Housing, 1 Town Hall, 2 Elixir Pump, ... 15 Worker Building). These
        // match the client's own townhall1.json template [1,0,1,1,1,1,1,0,2,...,1,5].
        assertEquals(33, shopArray(before.villageJson(), "newShopBuildings").size());
        assertEquals(1, shopCount(before.villageJson(), "newShopBuildings", 0), "Troop Housing limit");
        assertEquals(0, shopCount(before.villageJson(), "newShopBuildings", 1), "Town Hall slot (no limit)");
        assertEquals(1, shopCount(before.villageJson(), "newShopBuildings", 2), "Elixir Pump limit");
        assertEquals(1, shopCount(before.villageJson(), "newShopBuildings", 3), "Elixir Storage limit");
        assertEquals(1, shopCount(before.villageJson(), "newShopBuildings", 4), "Gold Mine limit");
        assertEquals(1, shopCount(before.villageJson(), "newShopBuildings", 5), "Gold Storage limit");
        assertEquals(1, shopCount(before.villageJson(), "newShopBuildings", 6), "Barrack limit");
        assertEquals(0, shopCount(before.villageJson(), "newShopBuildings", 7), "Laboratory limit at TH1");
        assertEquals(2, shopCount(before.villageJson(), "newShopBuildings", 8), "Cannon limit");
        assertEquals(1, shopCount(before.villageJson(), "newShopBuildings", 14), "Clan Castle limit");
        assertEquals(5, shopCount(before.villageJson(), "newShopBuildings", 15),
                "Builder's Hut 1000015 row 15 holds the TH1 Worker Building limit 5, not owned count 1");
        assertEquals(10, shopArray(before.villageJson(), "newShopTraps").size());
        for (int i = 0; i < 10; i++) {
            assertEquals(0, shopCount(before.villageJson(), "newShopTraps", i));
        }
        assertEquals(38, shopArray(before.villageJson(), "newShopDecos").size());
        assertEquals(1, shopCount(before.villageJson(), "newShopDecos", 0), "Barbarian Statue MaxCount");
        assertEquals(4, shopCount(before.villageJson(), "newShopDecos", 1), "Torch MaxCount (level 1)");
        assertEquals(0, shopCount(before.villageJson(), "newShopDecos", 2), "Goblin Pole MaxCount 0");
        assertEquals(0, shopCount(before.villageJson(), "newShopDecos", 3), "White Flag locked below level 5");
        assertEquals(1, shopCount(before.villageJson(), "newShopDecos", 4), "Skull Flag MaxCount");
        for (int i = 5; i < 38; i++) {
            assertEquals(0, shopCount(before.villageJson(), "newShopDecos", i),
                    "decorations with RequiredExpLevel > 1 stay locked at level 1, slot " + i);
        }
        assertTrue(before.villageJson().contains("\"cooldowns\":[]"));
        assertTrue(before.villageJson().contains("\"last_news_seen\":999"));
        assertTrue(before.villageJson().contains("\"edit_mode_shown\":true"));
        assertTrue(before.villageJson().contains("\"war_tutorials_seen\":1"));
        assertTrue(before.villageJson().contains("\"war_base\":true"));
        assertTrue(before.villageJson().contains("\"help_opened\":true"));
        assertTrue(before.villageJson().contains("\"last_season_seen\":1"));
        assertTrue(before.villageJson().contains("\"last_league_shuffle\":1"));
        assertTrue(before.villageJson().contains("\"bool_layout_edit_shown_erase\":false"));

        // 519 MissionProgressCommand for the tutorial mission: 5 Wizards + tutorial step 3.
        CommandDispatcher.Result result = execute(player, 1,
                new ByteWriter().writeInt(519).writeUInt(21_000_001L).writeUInt(0).toByteArray());
        assertEquals(1, result.processed());
        assertTrue(result.immediateSaveRequested());
        assertEquals(3, player.account().tutorialSteps());
        assertEquals(5, player.unitCount(WIZARD_ID));
        store.savePlayerNow(player);

        Map<String, Object> saved = Json.parseObject(Files.readString(playersDir.resolve(USER_ID + ".json"),
                StandardCharsets.UTF_8));
        Map<String, Object> savedAccount = Json.getObject(saved, "account");
        assertEquals(3, Json.getInt(savedAccount, "tutorialSteps", -1));
        assertEquals(0, Json.getInt(savedAccount, "townHallLevel", -1));
        assertEquals("NoNameYet", savedAccount.get("name"));
        assertEquals(false, savedAccount.get("nameChosen"));
        Map<String, Object> savedVillage = Json.getObject(saved, "village");
        assertFalse(savedVillage.containsKey("tutorials"));
        assertTrue(savedVillage.containsKey("newShopBuildings"));

        // Simulate a full server restart and a fresh client login.
        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState loaded = reopened.loginPlayer(USER_ID, 0L, null, "EN");
        assertEquals(3, loaded.account().tutorialSteps(), "tutorial progress must survive reload");
        assertEquals(0, loaded.account().townHallLevel());
        assertEquals("NoNameYet", loaded.account().name());
        assertFalse(loaded.account().nameChosen());
        assertEquals(5, loaded.unitCount(WIZARD_ID), "tutorial Wizards must survive reload");

        OwnHomeInfo after = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(loaded, START), loaded.account(),
                List.of(new Slot(WIZARD_ID, 5)), List.of());
        assertEquals(3, after.avatar().tutorialSteps());
        assertEquals(0, after.avatar().townHallLevel());
        assertEquals("NoNameYet", after.avatar().name());
        assertEquals(38, shopArray(after.villageJson(), "newShopDecos").size(),
                "C# village save fields survive reload");
        assertEquals(5, shopCount(after.villageJson(), "newShopBuildings", 15),
                "TH1 shop limit for Builder's Hut survives reload");
        assertFalse(after.villageJson().contains("\"tutorials\""));
    }

    @Test
    void claimAchievement523GrantsRewardOnceAndSurvivesReconnect() throws IOException {
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(USER_ID, 0L, "token-achievements", "EN");
        player.replaceAccount(player.account().withResources(10_000, 10_000, 0));
        int gemsBefore = player.account().gems();
        int expBefore = player.account().experience();

        // Key action: start a Town Hall upgrade (TH lvl0 -> lvl1). Achievement 23000006
        // (Town Hall lvl 0) progress is the current Town Hall level (1).
        CommandDispatcher.Result upgrade = execute(player, 1,
                new ByteWriter().writeInt(502).writeInt(TOWN_HALL_ID).writeByte(0).writeUInt(0)
                        .toByteArray());
        assertEquals(1, upgrade.processed());
        assertTrue(buildingById(player, TOWN_HALL_ID).isConstructing());
        assertEquals(1, player.achievementProgress(23_000_006),
                "Town Hall upgrade must update achievement progress");

        // 523 ClaimAchievementReward: 5 gems + 10 XP for 23000006 (Town Hall lvl 0).
        CommandDispatcher.Result claim = execute(player, 1,
                new ByteWriter().writeInt(523).writeInt(23_000_006).writeUInt(0).toByteArray());
        assertEquals(1, claim.processed());
        assertTrue(claim.immediateSaveRequested());
        assertTrue(player.isAchievementClaimed(23_000_006));
        assertEquals(gemsBefore + 5, player.account().gems());
        assertEquals(expBefore + 10, player.account().experience());
        store.savePlayerNow(player);

        Map<String, Object> saved = Json.parseObject(Files.readString(playersDir.resolve(USER_ID + ".json"),
                StandardCharsets.UTF_8));
        Map<String, Object> achievements = Json.getObject(saved, "achievements");
        assertNotNull(achievements);
        assertTrue(Json.getArray(achievements, "claimed").stream()
                .anyMatch(value -> Json.intValue(value, -1) == 23_000_006));
        assertEquals(3, Json.getInt(Json.getObject(achievements, "progress"), "23000006", -1));

        // Fresh store/player: claimed reward is persisted and cannot be claimed a second time.
        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState loaded = reopened.loginPlayer(USER_ID, 0L, null, "EN");
        assertTrue(loaded.isAchievementClaimed(23_000_006));
        assertEquals(gemsBefore + 5, loaded.account().gems());
        assertEquals(expBefore + 10, loaded.account().experience());
        assertEquals(3, loaded.achievementProgress(23_000_006));

        CommandDispatcher.Result duplicate = execute(loaded, 1,
                new ByteWriter().writeInt(523).writeInt(23_000_006).writeUInt(0).toByteArray());
        assertEquals(1, duplicate.processed());
        assertEquals(gemsBefore + 5, loaded.account().gems(),
                "duplicate 523 after reconnect must not grant gems again");
        assertEquals(expBefore + 10, loaded.account().experience(),
                "duplicate 523 after reconnect must not grant XP again");

        OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(loaded, START), loaded.account(),
                List.of(), List.of(), Map.of(), Map.of(), Map.of(),
                List.of(23_000_006), Map.of(23_000_006, 3));
        assertEquals(0, home.avatar().townHallLevel());
    }

    @Test
    void tutorialBattle17000000Accepted539NewsBatchAndOwnHomeDataStayInSync() throws IOException {
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(USER_ID, 0L, "token-tutorial", "EN");

        // Tutorial step 1 cannon -> 519 MissionProgress 21000001: 5 Wizards + step 3.
        CommandDispatcher.Result mission = execute(player, 1,
                new ByteWriter().writeInt(519).writeUInt(21_000_001L).writeUInt(0).toByteArray());
        assertEquals(1, mission.processed());
        assertEquals(3, player.account().tutorialSteps());
        assertEquals(5, player.unitCount(WIZARD_ID));

        // Tutorial battle against TutorialNPC (17000000), C# GoHomeMessage.ResourcesNpc path.
        BattleSession battle = new BattleSession(player, store);
        BattleSession.NpcEncounter encounter = battle.startNpc(17_000_000);
        assertNotNull(encounter);
        battle.placeAttacker(WIZARD_ID);
        assertEquals(4, player.unitCount(WIZARD_ID), "one Wizard deployed");
        BattleSession.Outcome outcome = battle.finishAndReset();
        assertTrue(outcome.hadBattle());
        assertTrue(outcome.npc());
        assertTrue(outcome.win());
        assertEquals(0, outcome.npcIndex());
        assertEquals(3, outcome.npcStars());
        assertEquals(500, outcome.gold());
        assertEquals(500, outcome.elixir());
        assertEquals(3, player.npcProgress(0).stars());

        // C# AttackNpcMessage only forces TutorialStepsCount = 10 for 17000001 (TutorialNPC2);
        // the first battle (17000000) keeps the step count from 519 (3).
        OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(player, START), player.account(),
                List.of(new Slot(WIZARD_ID, 4)), List.of(),
                Map.of(0, 3), Map.of(), Map.of());
        assertEquals(3, home.avatar().tutorialSteps());
        assertEquals(0, home.avatar().townHallLevel());
        assertEquals("NoNameYet", home.avatar().name());
        assertEquals(5, shopCount(home.villageJson(), "newShopBuildings", 15),
                "TH1 Builder's Hut limit stays 5 after the tutorial battle");
        assertTrue(home.villageJson().contains("\"last_news_seen\":999"));
        assertTrue(home.villageJson().contains("\"edit_mode_shown\":true"));
        assertFalse(home.villageJson().contains("\"tutorials\""));

        // Real 14102 dump seen after GoHome: 18 NewsSeenCommand (539) entries, each 12 bytes:
        // 00 00 02 1b | 00 00 00 14 (20) | 00 00 00 00..11 (0..17).
        ByteWriter batch = new ByteWriter();
        for (int i = 0; i < 18; i++) {
            batch.writeInt(539).writeInt(0x14).writeInt(i);
        }
        byte[] dump = batch.toByteArray();
        assertEquals(18 * 12, dump.length);
        assertEquals(0x00, dump[0] & 0xFF);
        assertEquals(0x00, dump[1] & 0xFF);
        assertEquals(0x02, dump[2] & 0xFF);
        assertEquals(0x1b, dump[3] & 0xFF);
        assertEquals(0x14, dump[7] & 0xFF);
        assertEquals(0x00, dump[11] & 0xFF);

        CommandDispatcher.Result news = execute(player, 18, dump);
        assertEquals(18, news.requested());
        assertEquals(18, news.processed(), "all 18 NewsSeen commands must be decoded");
        assertEquals(3, player.account().tutorialSteps(),
                "539 NewsSeen is not a tutorial command and must not rewrite TutorialStepsCount");
        assertEquals(4, player.unitCount(WIZARD_ID));
        assertFalse(news.immediateSaveRequested(), "ignored NewsSeen does not modify the profile");

        store.savePlayerNow(player);
        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState loaded = reopened.loginPlayer(USER_ID, 0L, null, "EN");
        assertEquals(3, loaded.account().tutorialSteps());
        assertEquals(3, loaded.npcProgress(0).stars());
        assertEquals(4, loaded.unitCount(WIZARD_ID));

        OwnHomeInfo afterReload = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(loaded, START), loaded.account(),
                List.of(new Slot(WIZARD_ID, 4)), List.of(),
                Map.of(0, 3), Map.of(), Map.of());
        assertEquals(3, afterReload.avatar().tutorialSteps());
        assertEquals(0, afterReload.avatar().townHallLevel());
        assertEquals(5, shopCount(afterReload.villageJson(), "newShopBuildings", 15),
                "Builder's Hut TH1 limit survives reload after the tutorial battle");
    }

    @Test
    void secondBuilderHut1000015HasReferenceSerializationAndIsPlaceableByCommand500() throws IOException {
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(USER_ID, 0L, "token-builder", "EN");

        OwnHomeInfo before = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(player, START), player.account());
        Map<String, Object> beforeVillage = Json.parseObject(before.villageJson());
        Map<String, Object> firstHut = buildingJsonByData(beforeVillage, 1_000_015);
        assertEquals(1_000_015, Json.getInt(firstHut, "data", -1));
        assertTrue(Json.getInt(firstHut, "id", -1) > 0, "builder hut has a stable object id");
        assertEquals(21, Json.getInt(firstHut, "x", -1));
        assertEquals(23, Json.getInt(firstHut, "y", -1));
        assertEquals(0, Json.getInt(firstHut, "lvl", -1),
                "Worker Building is serialized with lvl=0 like the C# ConstructionItem.Save");
        assertFalse(firstHut.containsKey("const_t"), "idle builder hut has no construction timer");
        assertEquals(5, shopCount(before.villageJson(), "newShopBuildings", 15),
                "newShopBuildings[15] is the TH1 Worker Building limit (row 15), independent of owned count");

        int gemsBefore = player.account().gems();
        byte[] commands = new ByteWriter()
                .writeInt(500).writeInt(17).writeInt(25).writeInt(1_000_015).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = execute(player, 1, commands);
        assertEquals(1, result.processed());
        assertTrue(result.immediateSaveRequested());
        assertEquals(gemsBefore - 250, player.account().gems(),
                "second Builder's Hut costs 250 gems (not 250 + 200 from Diamonds BuildCost)");
        assertEquals(2, player.village().workerCount());
        assertEquals(2, player.village().freeWorkers(), "the new builder hut finishes instantly");
        List<Building> huts = player.village().buildings().stream()
                .filter(building -> building.dataId() == 1_000_015)
                .toList();
        assertEquals(2, huts.size());
        Building secondHut = huts.stream().filter(building -> building.id() != 500_000_003)
                .findFirst().orElseThrow();
        assertEquals(0, secondHut.level());
        assertFalse(secondHut.isConstructing());
        assertEquals(17, secondHut.x());
        assertEquals(25, secondHut.y());

        OwnHomeInfo after = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(player, START), player.account());
        assertEquals(5, shopCount(after.villageJson(), "newShopBuildings", 15),
                "shop limit array is unchanged by owning two Builder's Huts");
        Map<String, Object> secondJson = buildingJsonById(
                Json.parseObject(after.villageJson()), secondHut.id());
        assertEquals(1_000_015, Json.getInt(secondJson, "data", -1));
        assertEquals(17, Json.getInt(secondJson, "x", -1));
        assertEquals(25, Json.getInt(secondJson, "y", -1));
        assertEquals(0, Json.getInt(secondJson, "lvl", -1));
        assertFalse(secondJson.containsKey("const_t"));

        store.savePlayerNow(player);
        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState loaded = reopened.loginPlayer(USER_ID, 0L, null, "EN");
        assertEquals(2, loaded.village().buildings().stream()
                .filter(building -> building.dataId() == 1_000_015).count());
        assertEquals(2, loaded.village().workerCount());
        OwnHomeInfo reloaded = PacketTestSupport.parseOwnHomeData(
                OwnHomeDataMessage.encode(loaded, START), loaded.account());
        assertEquals(5, shopCount(reloaded.villageJson(), "newShopBuildings", 15));
        assertEquals(gemsBefore - 250, loaded.account().gems());
    }

    @Test
    void layoutEditSwitchAndAllLayoutCommandsSurviveRestarts() throws IOException {
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(USER_ID, 0L, "token-layout", "EN");

        assertEquals(24, buildingById(player, TOWN_HALL_ID).x());
        assertEquals(23, buildingById(player, TOWN_HALL_ID).y());

        // Editor commands: 546 stores layout-2 coordinates, 567 switches to layout 2,
        // 501 then moves the Town Hall inside layout 2, 577 swaps two buildings, 552 saves.
        byte[] editor = new ByteWriter()
                .writeInt(546).writeInt(30).writeInt(31).writeInt(TOWN_HALL_ID).writeInt(2).writeInt(0)
                .writeInt(546).writeInt(32).writeInt(33).writeInt(ARMY_CAMP_ID).writeInt(2).writeInt(0)
                .writeInt(567).writeInt(2)
                .writeInt(501).writeInt(35).writeInt(36).writeInt(TOWN_HALL_ID).writeUInt(0)
                .writeInt(577).writeInt(GOLD_MINE_ID).writeInt(ARMY_CAMP_ID).writeInt(0)
                .writeInt(552).writeInt(2).writeInt(0).writeInt(10_000).writeByte(0)
                .toByteArray();
        CommandDispatcher.Result edits = execute(player, 6, editor);
        assertEquals(6, edits.processed());
        assertEquals(2, player.village().activeLayout());
        assertEquals(35, buildingById(player, TOWN_HALL_ID).x());
        assertEquals(36, buildingById(player, TOWN_HALL_ID).y());
        // 546 placed the Army Camp at (32,33) in layout 2 before 577 swapped it with the
        // Gold Mine (23,19 inherited from layout 0).
        assertEquals(32, buildingById(player, GOLD_MINE_ID).x());
        assertEquals(33, buildingById(player, GOLD_MINE_ID).y());
        assertEquals(23, buildingById(player, ARMY_CAMP_ID).x());
        assertEquals(19, buildingById(player, ARMY_CAMP_ID).y());

        // 568 copies layout 2 to layout 3, 556 shifts layout 3 by (+1,+2), 567 switches to it.
        byte[] copyMoveSwitch = new ByteWriter()
                .writeInt(568).writeInt(0).writeInt(2).writeInt(3)
                .writeInt(556).writeInt(1).writeInt(2).writeInt(3).writeInt(0)
                .writeInt(567).writeInt(3)
                .toByteArray();
        CommandDispatcher.Result copied = execute(player, 3, copyMoveSwitch);
        assertEquals(3, copied.processed());
        assertEquals(3, player.village().activeLayout());
        assertEquals(36, buildingById(player, TOWN_HALL_ID).x(), "copied layout shifted by +1");
        assertEquals(38, buildingById(player, TOWN_HALL_ID).y(), "copied layout shifted by +2");

        // 569 (ReadData-only in C#) must keep the stream aligned; 567 switches back to layout 2
        // (unshifted) and then layout 0 (original coordinates).
        byte[] removeAndSwitch = new ByteWriter()
                .writeInt(567).writeInt(2)
                .writeInt(569).writeInt(0).writeInt(0)
                .writeInt(567).writeInt(0)
                .toByteArray();
        CommandDispatcher.Result removed = execute(player, 3, removeAndSwitch);
        assertEquals(3, removed.processed());
        assertEquals(0, player.village().activeLayout());
        assertEquals(24, buildingById(player, TOWN_HALL_ID).x(), "layout 0 keeps original coordinates");
        assertEquals(23, buildingById(player, TOWN_HALL_ID).y());
        assertEquals(23, buildingById(player, GOLD_MINE_ID).x());
        assertEquals(19, buildingById(player, GOLD_MINE_ID).y());
        assertEquals(29, buildingById(player, ARMY_CAMP_ID).x());
        assertEquals(22, buildingById(player, ARMY_CAMP_ID).y());

        // Return to layout 2 before persisting so the active layout is non-zero on disk.
        CommandDispatcher.Result back = execute(player, 1,
                new ByteWriter().writeInt(567).writeInt(2).toByteArray());
        assertEquals(1, back.processed());
        assertEquals(35, buildingById(player, TOWN_HALL_ID).x());
        assertEquals(36, buildingById(player, TOWN_HALL_ID).y());
        store.savePlayerNow(player);

        Map<String, Object> saved = Json.parseObject(Files.readString(playersDir.resolve(USER_ID + ".json"),
                StandardCharsets.UTF_8));
        Map<String, Object> villageJson = Json.getObject(saved, "village");
        assertEquals(2, Json.getInt(villageJson, "active_layout", -1));
        Map<String, Object> townHallJson = buildingJsonById(villageJson, TOWN_HALL_ID);
        assertEquals(35, Json.getInt(townHallJson, "x", -1));
        assertEquals(36, Json.getInt(townHallJson, "y", -1));
        assertEquals(35, Json.getInt(townHallJson, "l2x", -1));
        assertEquals(36, Json.getInt(townHallJson, "l2y", -1));
        assertEquals(24, Json.getInt(townHallJson, "l0x", -1));
        assertEquals(23, Json.getInt(townHallJson, "l0y", -1));
        Map<String, Object> goldMineJson = buildingJsonById(villageJson, GOLD_MINE_ID);
        assertEquals(32, Json.getInt(goldMineJson, "x", -1));
        assertEquals(33, Json.getInt(goldMineJson, "y", -1));

        // Restart #1: active layout and every stored layout slot survive profile reload.
        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState loaded = reopened.loginPlayer(USER_ID, 0L, null, "EN");
        assertEquals(2, loaded.village().activeLayout());
        assertEquals(35, buildingById(loaded, TOWN_HALL_ID).x());
        assertEquals(36, buildingById(loaded, TOWN_HALL_ID).y());
        assertEquals(32, buildingById(loaded, GOLD_MINE_ID).x());
        assertEquals(33, buildingById(loaded, GOLD_MINE_ID).y());

        CommandDispatcher.Result switchToMain = execute(loaded, 1,
                new ByteWriter().writeInt(567).writeInt(0).toByteArray());
        assertEquals(1, switchToMain.processed());
        assertEquals(0, loaded.village().activeLayout());
        assertEquals(24, buildingById(loaded, TOWN_HALL_ID).x());
        assertEquals(23, buildingById(loaded, TOWN_HALL_ID).y());
        assertEquals(23, buildingById(loaded, GOLD_MINE_ID).x());
        assertEquals(19, buildingById(loaded, GOLD_MINE_ID).y());

        CommandDispatcher.Result switchBack = execute(loaded, 1,
                new ByteWriter().writeInt(567).writeInt(2).toByteArray());
        assertEquals(1, switchBack.processed());
        assertEquals(35, buildingById(loaded, TOWN_HALL_ID).x());
        assertEquals(36, buildingById(loaded, TOWN_HALL_ID).y());
        store.savePlayerNow(loaded);

        // Restart #2: layout slots still work after another save/load cycle.
        AccountStore reopenedAgain = AccountStore.open(playersDir);
        PlayerState loadedAgain = reopenedAgain.loginPlayer(USER_ID, 0L, null, "EN");
        assertEquals(2, loadedAgain.village().activeLayout());
        assertEquals(35, buildingById(loadedAgain, TOWN_HALL_ID).x());
        assertEquals(36, buildingById(loadedAgain, TOWN_HALL_ID).y());
        execute(loadedAgain, 1, new ByteWriter().writeInt(567).writeInt(0).toByteArray());
        assertEquals(24, buildingById(loadedAgain, TOWN_HALL_ID).x());
        assertEquals(23, buildingById(loadedAgain, TOWN_HALL_ID).y());
    }

    private static CommandDispatcher.Result execute(PlayerState player, int count, byte[] commands) {
        byte[] frame = new ByteWriter()
                .writeInt(100)
                .writeInt(0)
                .writeInt(count)
                .writeBytes(commands)
                .toByteArray();
        return CommandDispatcher.process(ExecuteCommandsMessage.decode(frame), player);
    }

    private static List<Object> shopArray(String villageJson, String key) {
        Map<String, Object> village = Json.parseObject(villageJson);
        List<Object> array = Json.getArray(village, key);
        assertNotNull(array, "village JSON must contain " + key);
        return array;
    }

    private static int shopCount(String villageJson, String key, int index) {
        List<Object> array = shopArray(villageJson, key);
        assertTrue(index >= 0 && index < array.size(), key + " index " + index);
        return Json.intValue(array.get(index), -1);
    }

    private static Building buildingById(PlayerState player, int buildingId) {
        return player.village().buildings().stream()
                .filter(building -> building.id() == buildingId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Building not found: " + buildingId));
    }

    private static Map<String, Object> buildingJsonByData(Map<String, Object> village, int dataId) {
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> building = Json.asObject(element);
            if (building != null && Json.getInt(building, "data", -1) == dataId) {
                return building;
            }
        }
        throw new AssertionError("Building not found in JSON by dataId: " + dataId);
    }

    private static Map<String, Object> buildingJsonById(Map<String, Object> village, int buildingId) {
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> building = Json.asObject(element);
            if (building != null && Json.getInt(building, "id", -1) == buildingId) {
                return building;
            }
        }
        throw new AssertionError("Building not found in JSON: " + buildingId);
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = StarterProgressIntegrationTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "classpath resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
