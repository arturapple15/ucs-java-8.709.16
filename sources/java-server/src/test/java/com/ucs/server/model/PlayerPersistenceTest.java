package com.ucs.server.model;

import com.ucs.server.data.GameData;
import com.ucs.server.game.Building;
import com.ucs.server.json.Json;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerPersistenceTest {

    private static final long START = 1_800_000_000L;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000015,"id":500000001,"lvl":0,"x":1,"y":1},
                {"data":1000004,"id":500000010,"lvl":0,"x":5,"y":5,"res_time":3600}
              ],
              "obstacles": [],
              "traps": [],
              "decos": [{"data":18000033,"id":506000000,"x":35,"y":45}],
              "respawnVars": {"respawnSeed": 1, "obstacleClearCounter": 0}
            }
            """;

    private static final String TRAINING_VILLAGE_JSON = """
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

    @TempDir
    Path tempDir;

    @Test
    void trainingQueueAndCompletedArmySurviveSaveAndReload() {
        MutableClock clock = new MutableClock(START);
        AccountStore store = AccountStore.openWithTemplate(
                tempDir, TRAINING_VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState player = store.loginPlayer(777_000L, 0L, "tok", "EN");
        player.replaceAccount(player.account().withResources(10_000, 10_000, 2_000));
        assertTrue(player.village().trainUnit(500_000010, 4_000_000, 2));
        store.savePlayerNow(player);

        Path file = tempDir.resolve("777000.json");
        Map<String, Object> persisted = Json.parseObject(readString(file));
        Map<String, Object> armyMap = Json.getObject(persisted, "army");
        assertNotNull(armyMap, "army section must be stored in players/<userId>.json");
        assertTrue(Json.getArray(armyMap, "units").isEmpty());
        Map<String, Object> trackMap = Json.getObject(persisted, "village");
        Map<String, Object> barrack = findBuilding(trackMap, 500_000_010);
        assertNotNull(Json.getArray(Json.getObject(barrack, "unit_prod"), "slots"));

        AccountStore reopened = AccountStore.openWithTemplate(
                tempDir, TRAINING_VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState loaded = reopened.loginPlayer(777_000L, 0L, null, "EN");
        assertEquals(0, loaded.unitCount(4_000_000));
        Building loadedBarrack = loaded.village().buildings().stream()
                .filter(building -> building.id() == 500_000_010)
                .findFirst().orElseThrow();
        assertEquals(1, loadedBarrack.productionQueue().slots().size());
        assertEquals(2, loadedBarrack.productionQueue().slots().get(0).count());
        assertTrue(loadedBarrack.productionQueue().hasTimer());

        clock.advance(19);
        loaded.village().tick();
        assertEquals(1, loaded.unitCount(4_000_000));
        assertEquals(1, loadedBarrack.productionQueue().slots().get(0).count());
        reopened.savePlayerNow(loaded);

        AccountStore reopenedAgain = AccountStore.openWithTemplate(
                tempDir, TRAINING_VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState loadedAgain = reopenedAgain.loginPlayer(777_000L, 0L, null, "EN");
        assertEquals(1, loadedAgain.unitCount(4_000_000), "completed units persist in army section");
        Building barrackAgain = loadedAgain.village().buildings().stream()
                .filter(building -> building.id() == 500_000_010)
                .findFirst().orElseThrow();
        assertEquals(1, barrackAgain.productionQueue().slots().get(0).count());
        assertTrue(barrackAgain.productionQueue().hasTimer());

        clock.advance(20);
        loadedAgain.village().tick();
        assertEquals(2, loadedAgain.unitCount(4_000_000));
        assertTrue(barrackAgain.productionQueue().isEmpty());
    }

    @Test
    void goblinMissionProgressSurvivesSaveAndReload() {
        MutableClock clock = new MutableClock(START);
        AccountStore store = AccountStore.openWithTemplate(
                tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState player = store.loginPlayer(888_000L, 0L, "tok", "EN");
        player.recordNpcVictory(2, 1000, 1500);
        player.recordNpcVictory(5, 6000, 2000);
        store.savePlayerNow(player);

        Path file = tempDir.resolve("888000.json");
        Map<String, Object> persisted = Json.parseObject(readString(file));
        Map<String, Object> npcSection = Json.getObject(persisted, "npc");
        assertNotNull(npcSection, "npc mission progress section must be stored");
        assertEquals(2, Json.getArray(npcSection, "levels").size());

        AccountStore reopened = AccountStore.openWithTemplate(
                tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState loaded = reopened.loginPlayer(888_000L, 0L, null, "EN");
        assertEquals(3, loaded.npcProgress(2).stars());
        assertEquals(1000, loaded.npcProgress(2).lootedGold());
        assertEquals(1500, loaded.npcProgress(2).lootedElixir());
        assertEquals(3, loaded.npcProgress(5).stars());
        assertEquals(6000, loaded.npcProgress(5).lootedGold());
        assertEquals(2000, loaded.npcProgress(5).lootedElixir());
        assertEquals(Map.of(2, 3, 5, 3), loaded.npcStars());
        assertEquals(0, loaded.npcProgress(0).stars());
    }

    @Test
    void tutorialProgressBelow13SurvivesSaveAndReloadWithoutBeingForcedToCompleted() throws IOException {
        MutableClock clock = new MutableClock(START);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        Map<String, Object> account = new LinkedHashMap<>();
        account.put("userId", 777_111L);
        account.put("userToken", "tutorial-token");
        account.put("name", "NoNameYet");
        account.put("region", "EN");
        account.put("townHallLevel", 10);
        account.put("avatarLevel", 1);
        account.put("experience", 0);
        account.put("gems", 15_000);
        account.put("gold", 2_000);
        account.put("elixir", 2_000);
        account.put("darkElixir", 2_000);
        account.put("trophies", 0);
        account.put("tutorialSteps", 3);
        account.put("nameChosen", false);
        account.put("banned", false);
        account.put("nameChangesLeft", 2);
        root.put("account", account);
        root.put("village", Json.parseObject(VILLAGE_JSON));
        Files.writeString(tempDir.resolve("777111.json"), Json.stringify(root), StandardCharsets.UTF_8);

        AccountStore store = AccountStore.openWithTemplate(
                tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState loaded = store.loginPlayer(777_111L, 0L, null, "EN");

        assertEquals(3, loaded.account().tutorialSteps(),
                "in-progress tutorial steps must not be rewritten to 13");
        assertFalse(loaded.dirty(), "clean tutorial save must not be marked for normalization");
        assertFalse(loaded.village().toJson().contains("\"tutorials\""),
                "village JSON matches C# SaveToJSONforPlayer (tutorial steps live in ClientAvatar)");
        store.savePlayerNow(loaded);

        Map<String, Object> saved = Json.parseObject(readString(tempDir.resolve("777111.json")));
        assertEquals(3, Json.getInt(Json.getObject(saved, "account"), "tutorialSteps", -1));
        assertFalse(Json.getObject(saved, "village").containsKey("tutorials"));
    }

    @Test
    void addExperienceLevelsUpMultipleTimesAndNormalizesLegacyInvalidExperience() {
        AccountStore store = AccountStore.openWithTemplate(
                tempDir, VILLAGE_JSON, GameData.getDefault(), new MutableClock(START));
        PlayerState player = store.loginPlayer(890_000L, 0L, "tok", "EN");
        player.addExperience(1000, GameData.getDefault());
        assertEquals(7, player.account().avatarLevel(),
                "1000 XP from level 1 crosses multiple level caps");
        assertEquals(220, player.account().experience());

        // Old single-level AddExperience left the live save at level 11 with 2160 XP (cap 500).
        Account broken = player.account().withAvatarProgress(11, 2160);
        PlayerState normalized = PlayerState.starter(
                broken, VILLAGE_JSON, GameData.getDefault(), () -> START);
        assertEquals(14, normalized.account().avatarLevel());
        assertEquals(510, normalized.account().experience());
        assertTrue(normalized.dirty(), "normalized experience must be written back to disk");
    }

    @Test
    void legacyInvalidExperienceFileIsNormalizedOnLoad() throws IOException {
        MutableClock clock = new MutableClock(START);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        Map<String, Object> account = new LinkedHashMap<>();
        account.put("userId", 891_000L);
        account.put("userToken", "legacy-exp");
        account.put("name", "Chief");
        account.put("region", "EN");
        account.put("townHallLevel", 10);
        account.put("avatarLevel", 11);
        account.put("experience", 2160);
        account.put("gems", 15_000);
        account.put("gold", 2_000);
        account.put("elixir", 2_000);
        account.put("darkElixir", 2_000);
        account.put("trophies", 0);
        account.put("tutorialSteps", 13);
        account.put("nameChosen", true);
        account.put("banned", false);
        account.put("nameChangesLeft", 2);
        root.put("account", account);
        root.put("village", Json.parseObject(VILLAGE_JSON));
        Files.writeString(tempDir.resolve("891000.json"), Json.stringify(root),
                StandardCharsets.UTF_8);

        AccountStore store = AccountStore.openWithTemplate(
                tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState loaded = store.loginPlayer(891_000L, 0L, null, "EN");
        assertEquals(14, loaded.account().avatarLevel());
        assertEquals(510, loaded.account().experience());
        assertTrue(loaded.dirty());
        store.savePlayerNow(loaded);
        Map<String, Object> saved = Json.parseObject(readString(tempDir.resolve("891000.json")));
        Map<String, Object> savedAccount = Json.getObject(saved, "account");
        assertEquals(14, Json.getInt(savedAccount, "avatarLevel", -1));
        assertEquals(510, Json.getInt(savedAccount, "experience", -1));
    }

    @Test
    void claimedAchievementsSurviveSaveAndReload() {
        MutableClock clock = new MutableClock(START);
        AccountStore store = AccountStore.openWithTemplate(
                tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState player = store.loginPlayer(889_000L, 0L, "tok", "EN");
        assertTrue(player.claimAchievement(23_000_000, 2, 10, GameData.getDefault()));
        store.savePlayerNow(player);

        AccountStore reopened = AccountStore.openWithTemplate(
                tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState loaded = reopened.loginPlayer(889_000L, 0L, null, "EN");
        assertTrue(loaded.isAchievementClaimed(23_000_000));
        assertFalse(loaded.claimAchievement(23_000_000, 2, 10, GameData.getDefault()),
                "already claimed achievement cannot grant rewards again after reload");
    }

    private static Map<String, Object> findBuilding(Map<String, Object> village, int id) {
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return null;
    }

    @Test
    void savesProfileAndVillageAtomicallyAndLoadsInNewStore() throws IOException {
        MutableClock clock = new MutableClock(START);
        AccountStore store = AccountStore.openWithTemplate(tempDir, VILLAGE_JSON, GameData.getDefault(), clock);

        PlayerState player = store.loginPlayer(424_242L, 0L, "token-1", "ru-RU");
        player.rename("Persisted");
        player.addDiamonds(77);
        assertTrue(player.village().buyBuilding(10, 11, 1000004));

        store.savePlayerNow(player);

        Path file = tempDir.resolve("424242.json");
        assertTrue(Files.isRegularFile(file), "players/<userId>.json must be created");
        assertFalse(player.dirty(), "save must clear the dirty flag");
        try (Stream<Path> files = Files.list(tempDir)) {
            assertEquals(List.of("424242.json"),
                    files.map(path -> path.getFileName().toString()).sorted().toList(),
                    "only the final file must remain (no temp files)");
        }

        Map<String, Object> persisted = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(1, Json.getInt(persisted, "version", -1));
        Map<String, Object> accountMap = Json.getObject(persisted, "account");
        assertNotNull(accountMap);
        assertEquals(424_242L, Json.getLong(accountMap, "userId", -1));
        assertEquals("Persisted", accountMap.get("name"));
        assertEquals(1_077, Json.getInt(accountMap, "gems", -1));
        assertEquals(9_850, Json.getInt(accountMap, "elixir", -1));
        assertEquals(1, Json.getInt(accountMap, "nameChangesLeft", -1));
        assertEquals(13, Json.getInt(accountMap, "tutorialSteps", -1));
        Map<String, Object> villageMap = Json.getObject(persisted, "village");
        assertNotNull(villageMap);
        assertEquals(4, Json.getArray(villageMap, "buildings").size());
        assertTrue(villageMap.containsKey("newShopBuildings"));
        assertTrue(villageMap.containsKey("last_news_seen"));
        assertFalse(villageMap.containsKey("tutorials"));

        AccountStore reopened = AccountStore.openWithTemplate(tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState loaded = reopened.loginPlayer(424_242L, 0L, null, "en-US");

        assertEquals(424_242L, loaded.account().userId());
        assertEquals("token-1", loaded.account().userToken(), "stored token survives login without token");
        assertEquals("EN", loaded.account().region());
        assertEquals("Persisted", loaded.account().name());
        assertEquals(13, loaded.account().tutorialSteps());
        assertTrue(loaded.village().toJson().contains("\"newShopDecos\":[1,4,0,0,1,0,"),
                "C# village save fields are restored after reload");
        assertEquals(1_077, loaded.account().gems());
        assertEquals(9_850, loaded.account().elixir());
        assertEquals(1, loaded.nameChangesLeft());
        assertEquals(4, loaded.village().buildings().size());

        Building mine = loaded.village().buildings().stream()
                .filter(building -> building.id() == 500000011)
                .findFirst().orElseThrow();
        assertEquals(1000004, mine.dataId());
        assertEquals(10, mine.x());
        assertEquals(11, mine.y());
        assertEquals(-1, mine.level());
        assertTrue(mine.isConstructing());
        assertEquals(0, loaded.village().freeWorkers(),
                "fixture has 1 builder; the persisted constructing mine occupies it");

        clock.advance(10);
        loaded.village().tick();
        assertFalse(mine.isConstructing());
        assertEquals(0, mine.level());
        assertEquals(1, loaded.village().freeWorkers());
    }

    @Test
    void periodicDirtySaveWritesOnlyChangedPlayers() {
        MutableClock clock = new MutableClock(START);
        AccountStore store = AccountStore.openWithTemplate(tempDir, VILLAGE_JSON, GameData.getDefault(), clock);

        PlayerState player = store.loginPlayer(100L, 0L, "tok", "EN");
        Path file = tempDir.resolve("100.json");
        assertFalse(player.dirty());
        store.saveDirtyPlayers();
        assertFalse(Files.exists(file), "clean player is not rewritten");

        player.rename("Dirty");
        assertTrue(player.dirty());
        store.saveDirtyPlayers();

        assertTrue(Files.isRegularFile(file));
        assertFalse(player.dirty());
        Map<String, Object> persisted = Json.parseObject(readString(file));
        assertEquals("Dirty", Json.getObject(persisted, "account").get("name"));
    }

    @Test
    void allocatesNextAutoIdAbovePersistedPlayerFiles() {
        MutableClock clock = new MutableClock(START);
        AccountStore store = AccountStore.openWithTemplate(tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState first = store.loginPlayer(555L, 0L, "tok", "EN");
        store.savePlayerNow(first);

        AccountStore reopened = AccountStore.openWithTemplate(tempDir, VILLAGE_JSON, GameData.getDefault(), clock);
        PlayerState fresh = reopened.loginPlayer(0L, 0L, null, "EN");
        assertEquals(556L, fresh.account().userId());
        assertEquals("EN", fresh.account().region());
    }

    private static String readString(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
