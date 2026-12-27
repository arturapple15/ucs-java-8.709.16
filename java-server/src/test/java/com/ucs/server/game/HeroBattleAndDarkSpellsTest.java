package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerRepository;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ClientAvatarEncoder;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import com.ucs.server.testsupport.PacketTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration coverage for hero altars/avatar slots, hero battle deployment (600 + 14101),
 * dark spell brewing at the Mini Spell Factory (1000029, ForgesMiniSpells), and atomic
 * persistence of army/upgrades/heroes through PlayerRepository.
 */
class HeroBattleAndDarkSpellsTest {

    private static final long START = 1_800_000_000L;
    private static final int TH = 500_000_000;
    private static final int BARRACK = 500_000_010;
    private static final int LAB = 500_000_012;
    private static final int SPELL_FORGE = 500_000_109;

    private static final int ALTAR_BK_DATA = 1_000_022;
    private static final int ALTAR_AQ_DATA = 1_000_025;
    private static final int ALTAR_WARDEN_DATA = 1_000_030;
    private static final int MINI_SPELL_FACTORY_DATA = 1_000_029;
    private static final int DARK_SPELL_FACTORY_ALTAR = 1_000_033;

    private static final int HERO_BK = 28_000_000;
    private static final int HERO_AQ = 28_000_001;
    private static final int HERO_WARDEN = 28_000_002;

    private static final int BARBARIAN = 4_000_000;
    private static final int LIGHTNING = 26_000_000;
    private static final int POISON = 26_000_009;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000015,"id":500000001,"lvl":0,"x":2,"y":2},
                {"data":1000015,"id":500000002,"lvl":0,"x":3,"y":2},
                {"data":1000015,"id":500000003,"lvl":0,"x":4,"y":2},
                {"data":1000015,"id":500000004,"lvl":0,"x":5,"y":2},
                {"data":1000015,"id":500000005,"lvl":0,"x":6,"y":2},
                {"data":1000006,"id":500000010,"lvl":2,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                {"data":1000007,"id":500000012,"lvl":2,"x":8,"y":8},
                {"data":1000020,"id":500000109,"lvl":2,"x":15,"y":15,"units":[],"unit_prod":{"unit_type":1}}
              ],
              "obstacles": [],
              "traps": [],
              "decos": []
            }
            """;

    @TempDir
    Path tempDir;

    private MutableClock clock;
    private PlayerRepository repository;

    private PlayerState newPlayer() {
        clock = new MutableClock(START);
        GameData data = GameData.getDefault();
        repository = new PlayerRepository(tempDir, data, clock);
        Account account = Account.starter(777_001L, "token", "EN")
                .withResources(10_000_000, 10_000_000, 200_000)
                .withGems(1_000_000);
        return PlayerState.starter(account, VILLAGE_JSON, data, clock);
    }

    private static byte[] frame(int count, byte[] commands) {
        return new ByteWriter().writeInt(100).writeInt(0).writeInt(count).writeBytes(commands).toByteArray();
    }

    private static CommandDispatcher.Result process(PlayerState player, int count, byte[] commands) {
        return CommandDispatcher.process(ExecuteCommandsMessage.decode(frame(count, commands)), player);
    }

    private static CommandDispatcher.Result process(PlayerState player, BattleSession battle,
                                                    int count, byte[] commands) {
        return CommandDispatcher.process(ExecuteCommandsMessage.decode(frame(count, commands)),
                player, battle);
    }

    private static ByteWriter buyBuilding(int x, int y, int dataId) {
        return new ByteWriter().writeInt(500).writeInt(x).writeInt(y).writeInt(dataId).writeUInt(0);
    }

    private static Building buildingByData(PlayerState player, int dataId) {
        for (Building building : player.village().buildings()) {
            if (building.data().globalId() == dataId) {
                return building;
            }
        }
        return null;
    }

    private static Building buildingById(PlayerState player, int id) {
        for (Building building : player.village().buildings()) {
            if (building.id() == id) {
                return building;
            }
        }
        return null;
    }

    private static Map<String, Object> buildingJson(PlayerState player, int id) {
        Map<String, Object> village = Json.parseObject(player.village().toJson());
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return Map.of();
    }

    private static List<Map<String, Object>> altarBuildingMaps(Map<String, Object> savedRoot) {
        List<Map<String, Object>> altars = new ArrayList<>();
        Map<String, Object> village = Json.getObject(savedRoot, "village");
        List<Object> buildings = village == null ? null : Json.getArray(village, "buildings");
        if (buildings == null) {
            return altars;
        }
        for (Object element : buildings) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null) {
                int dataId = Json.getInt(map, "data", 0);
                if (dataId == ALTAR_BK_DATA || dataId == ALTAR_AQ_DATA || dataId == ALTAR_WARDEN_DATA) {
                    altars.add(map);
                }
            }
        }
        return altars;
    }

    /** Reads the three hero DataSlot lists from an encoded ClientAvatar (no-clan test account). */
    private static Map<Integer, Integer>[] avatarHeroSlots(byte[] body) {
        ByteReader reader = new ByteReader(body);
        reader.readLong();
        reader.readLong();
        int allianceFlag = reader.readByte();
        if (allianceFlag == 1) {
            reader.readLong();
            reader.readString();
            reader.readInt();
            reader.readInt();
            reader.readInt();
            reader.readByte();
        }
        for (int i = 0; i < 11; i++) {
            reader.readInt();
        }
        for (int i = 0; i < 6; i++) {
            reader.readInt(); // league, castle level/total/used, 0, -1
        }
        reader.readInt(); // town hall
        reader.readString(); // name
        reader.readString(); // facebook
        for (int i = 0; i < 8; i++) {
            reader.readInt(); // avatar level, exp, gems, gems, 1200, 60, trophies, attacksWon
        }
        for (int i = 0; i < 7; i++) {
            reader.readInt(); // donated, 0, received, 4 alliance resources
        }
        reader.readByte(); // 1
        reader.readLong();
        reader.readByte(); // nameChosen
        for (int i = 0; i < 6; i++) {
            reader.readInt();
        }
        reader.readByte(); // trailing zero
        PacketTestSupport.readDataSlots(reader); // caps
        PacketTestSupport.readDataSlots(reader); // resources
        PacketTestSupport.readDataSlots(reader); // units
        PacketTestSupport.readDataSlots(reader); // spells
        PacketTestSupport.readDataSlots(reader); // unit upgrades
        PacketTestSupport.readDataSlots(reader); // spell upgrades
        Map<Integer, Integer> heroUpgrades = toMap(PacketTestSupport.readDataSlots(reader));
        Map<Integer, Integer> heroHealth = toMap(PacketTestSupport.readDataSlots(reader));
        Map<Integer, Integer> heroStates = toMap(PacketTestSupport.readDataSlots(reader));
        @SuppressWarnings("unchecked")
        Map<Integer, Integer>[] result = new Map[] {heroUpgrades, heroHealth, heroStates};
        return result;
    }

    private static Map<Integer, Integer> toMap(List<PacketTestSupport.Slot> slots) {
        Map<Integer, Integer> map = new LinkedHashMap<>();
        for (PacketTestSupport.Slot slot : slots) {
            map.put(slot.id(), slot.value());
        }
        return map;
    }

    @Test
    void heroAltarsHeroBattleDarkSpellsAndAtomicPersistence() throws Exception {
        GameData data = GameData.getDefault();
        PlayerState player = newPlayer();
        assertEquals(HERO_WARDEN, GameData.heroIdForAltarData(ALTAR_WARDEN_DATA));
        assertEquals(0, GameData.heroIdForAltarData(MINI_SPELL_FACTORY_DATA));
        assertTrue(data.building(MINI_SPELL_FACTORY_DATA).forgesMiniSpells(),
                "1000029 Mini Spell Factory is the ForgesMiniSpells (dark spell) factory");

        // 1) Buy all three hero altars (500): ready lvl 0 without const_t, hero slots initialized.
        assertEquals(1, process(player, 1, buyBuilding(10, 10, ALTAR_BK_DATA).toByteArray()).processed());
        Building altarBk = buildingByData(player, ALTAR_BK_DATA);
        assertNotNull(altarBk);
        assertEquals(0, altarBk.level());
        assertFalse(altarBk.isConstructing());
        Map<String, Object> altarJson = buildingJson(player, altarBk.id());
        assertEquals(0, Json.getInt(altarJson, "lvl", -1));
        assertFalse(altarJson.containsKey("const_t"), "hero altar must not serialize const_t");
        assertFalse(altarJson.containsKey("hero_upg"));
        assertTrue(player.heroUpgrades().containsKey(HERO_BK));
        assertEquals(0, player.heroUpgradeLevel(HERO_BK));
        assertTrue(player.heroStates().containsKey(HERO_BK));
        assertTrue(player.heroHealth().containsKey(HERO_BK));
        assertEquals(PlayerState.HERO_HEALTH_READY, player.heroHealthValue(HERO_BK),
                "hero health slot must be 0 (full/ready, like C# SetHeroHealth(hd, 0))");

        assertEquals(1, process(player, 1, buyBuilding(14, 10, ALTAR_AQ_DATA).toByteArray()).processed());
        assertEquals(1, process(player, 1, buyBuilding(18, 10, ALTAR_WARDEN_DATA).toByteArray()).processed());
        assertEquals(3, player.heroUpgrades().size());
        assertTrue(player.heroUpgrades().containsKey(HERO_AQ));
        assertTrue(player.heroUpgrades().containsKey(HERO_WARDEN));

        Map<Integer, Integer>[] slots = avatarHeroSlots(ClientAvatarEncoder.encode(player));
        assertEquals(Map.of(HERO_BK, 0, HERO_AQ, 0, HERO_WARDEN, 0), slots[0],
                "hero upgrade slots are encoded in ClientAvatar");
        assertEquals(Map.of(
                        HERO_BK, PlayerState.HERO_HEALTH_READY,
                        HERO_AQ, PlayerState.HERO_HEALTH_READY,
                        HERO_WARDEN, PlayerState.HERO_HEALTH_READY), slots[1],
                "hero health slots are 0/full in ClientAvatar");
        assertEquals(3, slots[2].size(), "hero state slots are encoded in ClientAvatar");

        // 2) Hero upgrade 527 + speed-up 528 persists level/state/health.
        int darkBefore = player.account().darkElixir();
        byte[] heroUpgrade527 = new ByteWriter().writeInt(527).writeInt(altarBk.id()).writeInt(100).toByteArray();
        CommandDispatcher.Result upgradeResult = process(player, 1, heroUpgrade527);
        assertTrue(upgradeResult.immediateSaveRequested());
        assertEquals(1, upgradeResult.processed());
        assertTrue(altarBk.isUpgradingHero());
        assertEquals(darkBefore - data.hero(HERO_BK).upgradeCostAt(0), player.account().darkElixir());
        assertEquals(3, player.heroState(HERO_BK), "ready hero state must be 3 for battle panel");
        assertNotNull(Json.getObject(buildingJson(player, altarBk.id()), "hero_upg"));

        // 3) Buy Dark Spell Factory (1000029) and finish its construction, then brew dark spells.
        int elixirBeforeFactory = player.account().elixir();
        assertEquals(1, process(player, 1, buyBuilding(24, 10, MINI_SPELL_FACTORY_DATA).toByteArray()).processed());
        Building darkFactory = buildingByData(player, MINI_SPELL_FACTORY_DATA);
        assertNotNull(darkFactory);
        assertEquals(elixirBeforeFactory - data.building(MINI_SPELL_FACTORY_DATA).buildCostAt(0),
                player.account().elixir());
        clock.advance(data.building(MINI_SPELL_FACTORY_DATA).constructionTimeAt(0));
        player.village().tick();
        assertFalse(darkFactory.isConstructing());
        assertEquals(0, darkFactory.level());

        int darkElixirBeforeBrew = player.account().darkElixir();
        byte[] brewPoison508 = new ByteWriter()
                .writeInt(508).writeInt(darkFactory.id()).writeUInt(0).writeInt(POISON)
                .writeInt(1).writeUInt(0).writeInt(200).toByteArray();
        CommandDispatcher.Result brewResult = process(player, 1, brewPoison508);
        assertEquals(1, brewResult.processed());
        assertTrue(brewResult.immediateSaveRequested());
        UnitDataView poison = unit(data, POISON);
        assertEquals(darkElixirBeforeBrew - poison.trainingCost, player.account().darkElixir(),
                "dark spell 508 consumes DarkElixir from spells.csv");
        assertTrue(darkFactory.productionQueue().isSpellForge());
        assertEquals(1, darkFactory.productionQueue().slots().size());

        // 513 SpeedUpTraining for spells completes the dark spell immediately.
        byte[] speedSpells513 = new ByteWriter()
                .writeInt(513).writeInt(darkFactory.id()).writeByte(1).writeInt(201).toByteArray();
        CommandDispatcher.Result speedSpells = process(player, 1, speedSpells513);
        assertEquals(1, speedSpells.processed());
        assertTrue(speedSpells.immediateSaveRequested());
        assertEquals(1, player.spellCount(POISON), "Poison stored at spell id 26000009");

        // Also brew a regular spell at the Spell Forge to verify all 26000000+ ids persist.
        byte[] brewLightning508 = new ByteWriter()
                .writeInt(508).writeInt(SPELL_FORGE).writeUInt(0).writeInt(LIGHTNING)
                .writeInt(1).writeUInt(0).writeInt(202).toByteArray();
        assertEquals(1, process(player, 1, brewLightning508).processed());
        byte[] speedLightning513 = new ByteWriter()
                .writeInt(513).writeInt(SPELL_FORGE).writeByte(1).writeInt(203).toByteArray();
        assertEquals(1, process(player, 1, speedLightning513).processed());
        assertEquals(1, player.spellCount(LIGHTNING));

        // 4) Laboratory 516 + 517 for both a troop and a spell, with persistence checks.
        byte[] labBarbarian516 = new ByteWriter()
                .writeInt(516).writeInt(LAB).writeInt(0).writeInt(BARBARIAN).writeInt(204).toByteArray();
        CommandDispatcher.Result labUnitStart = process(player, 1, labBarbarian516);
        assertEquals(1, labUnitStart.processed());
        assertTrue(labUnitStart.immediateSaveRequested());
        byte[] labBarbarian517 = new ByteWriter()
                .writeInt(517).writeInt(LAB).writeInt(205).toByteArray();
        CommandDispatcher.Result labUnitSpeed = process(player, 1, labBarbarian517);
        assertEquals(1, labUnitSpeed.processed());
        assertTrue(labUnitSpeed.immediateSaveRequested());
        assertEquals(1, player.unitUpgradeLevel(BARBARIAN));

        byte[] labLightning516 = new ByteWriter()
                .writeInt(516).writeInt(LAB).writeInt(0).writeInt(LIGHTNING).writeInt(206).toByteArray();
        assertEquals(1, process(player, 1, labLightning516).processed());
        byte[] labLightning517 = new ByteWriter()
                .writeInt(517).writeInt(LAB).writeInt(207).toByteArray();
        CommandDispatcher.Result labSpellSpeed = process(player, 1, labLightning517);
        assertEquals(1, labSpellSpeed.processed());
        assertTrue(labSpellSpeed.immediateSaveRequested());
        assertEquals(1, player.spellUpgradeLevel(LIGHTNING));

        // 528 SpeedUpHeroUpgrade finishes the BK upgrade and advances hero_upgrades.
        byte[] speedHero528 = new ByteWriter()
                .writeInt(528).writeInt(altarBk.id()).writeInt(208).toByteArray();
        CommandDispatcher.Result speedHero = process(player, 1, speedHero528);
        assertEquals(1, speedHero.processed());
        assertTrue(speedHero.immediateSaveRequested());
        assertEquals(1, player.heroUpgradeLevel(HERO_BK));
        assertEquals(3, player.heroState(HERO_BK));

        // Save through the same atomic repository path used by immediate saves and verify JSON.
        repository.save(player);
        byte[] savedBytes = Files.readAllBytes(repository.fileFor(player.account().userId()));
        String savedText = new String(savedBytes, StandardCharsets.UTF_8);
        Map<String, Object> savedRoot = Json.parseObject(savedText);
        assertEquals(1, Json.getInt(Json.asObject(savedRoot.get("unit_upgrades")), String.valueOf(BARBARIAN), -1));
        assertEquals(1, Json.getInt(Json.asObject(savedRoot.get("spell_upgrades")), String.valueOf(LIGHTNING), -1));
        Map<String, Object> heroUpgradesJson = Json.asObject(savedRoot.get("hero_upgrades"));
        assertNotNull(heroUpgradesJson);
        assertEquals(1, Json.getInt(heroUpgradesJson, String.valueOf(HERO_BK), -1));
        assertEquals(0, Json.getInt(heroUpgradesJson, String.valueOf(HERO_AQ), -1));
        Map<String, Object> heroStatesJson = Json.asObject(savedRoot.get("hero_states"));
        Map<String, Object> heroHealthJson = Json.asObject(savedRoot.get("hero_health"));
        assertNotNull(heroStatesJson);
        assertNotNull(heroHealthJson);
        assertEquals(3, Json.getInt(heroStatesJson, String.valueOf(HERO_BK), -1));
        assertEquals(0, Json.getInt(heroHealthJson, String.valueOf(HERO_BK), -1));
        for (Map<String, Object> altarMap : altarBuildingMaps(savedRoot)) {
            assertEquals(0, Json.getInt(altarMap, "hero_health", -1));
            assertFalse(Json.getBoolean(altarMap, "sleeping", true));
        }
        Map<String, Object> armyJson = Json.asObject(savedRoot.get("army"));
        assertNotNull(armyJson);
        String spellsJson = Json.stringify(armyJson.get("spells"));
        assertTrue(spellsJson.contains("26000009"), "dark spell id persisted in army.spells");
        assertTrue(spellsJson.contains("26000000"), "regular spell id persisted in army.spells");

        // 5) Hero battle: start multiplayer, 600 deploy hero + ability via 604, then 14101 GoHome.
        player.addTroop(BARBARIAN, 5);
        BattleSession battle = new BattleSession(player);
        assertNotNull(battle.searchOpponent());
        assertTrue(battle.isActive());

        byte[] deployHero600 = new ByteWriter()
                .writeInt(600).writeInt(10).writeInt(12).writeInt(HERO_BK).writeUInt(300).toByteArray();
        byte[] deployTroop600 = new ByteWriter()
                .writeInt(600).writeInt(11).writeInt(12).writeInt(BARBARIAN).writeUInt(301).toByteArray();
        byte[] heroAbility604 = new ByteWriter()
                .writeInt(604).writeInt(10).writeInt(12).writeInt(HERO_BK)
                .writeByte(0).writeInt(0).writeInt(302).toByteArray();
        CommandDispatcher.Result battleCommands = process(player, battle, 3,
                new ByteWriter().writeBytes(deployHero600).writeBytes(deployTroop600)
                        .writeBytes(heroAbility604).toByteArray());
        assertEquals(3, battleCommands.processed());
        assertFalse(player.units().containsKey(HERO_BK),
                "hero deployment must not be stored/consumed as a regular troop");
        assertEquals(4, player.unitCount(BARBARIAN), "only the regular troop is consumed");
        assertEquals(1, battle.deployedHeroes().getOrDefault(HERO_BK, 0));
        assertEquals(1, battle.heroAbilities().getOrDefault(HERO_BK, 0));
        assertEquals(1, player.spellCount(POISON), "hero ability must not consume trained spells");

        // 14101 GoHomeMessage state=0 path: finish battle, save, return home.
        BattleSession.Outcome outcome = battle.finishAndReset();
        assertTrue(outcome.hadBattle());
        assertFalse(battle.isActive());
        assertTrue(battle.deployedHeroes().isEmpty());
        assertEquals(3, player.heroState(HERO_BK), "hero stays active after battle");
        assertEquals(0, player.heroHealthValue(HERO_BK), "hero health stays 0/full after battle");
        repository.save(player);

        // Reload after "relogin" and verify all hero/army/upgrade state was restored.
        PlayerState loaded = repository.load(player.account().userId()).orElseThrow();
        assertEquals(1, loaded.heroUpgradeLevel(HERO_BK));
        assertEquals(0, loaded.heroUpgradeLevel(HERO_AQ));
        assertEquals(0, loaded.heroUpgradeLevel(HERO_WARDEN));
        assertTrue(loaded.heroStates().containsKey(HERO_BK));
        assertEquals(3, loaded.heroState(HERO_BK));
        assertEquals(PlayerState.HERO_HEALTH_READY, loaded.heroHealthValue(HERO_BK),
                "hero health stays 0/full after reload");
        assertEquals(1, loaded.spellCount(POISON));
        assertEquals(1, loaded.spellCount(LIGHTNING));
        assertEquals(1, loaded.unitUpgradeLevel(BARBARIAN));
        assertEquals(1, loaded.spellUpgradeLevel(LIGHTNING));
        assertEquals(4, loaded.unitCount(BARBARIAN));
        Building loadedAltar = buildingByData(loaded, ALTAR_BK_DATA);
        assertNotNull(loadedAltar);
        assertEquals(0, loadedAltar.level());
        assertFalse(loadedAltar.isConstructing());
        assertFalse(loadedAltar.isUpgradingHero());
        assertNotNull(buildingByData(loaded, MINI_SPELL_FACTORY_DATA));

        // Legacy saves with hero state 0/1 are normalized to ready state 3 on load.
        Path saveFile = repository.fileFor(player.account().userId());
        Map<String, Object> root = Json.parseObject(Files.readString(saveFile, StandardCharsets.UTF_8));
        Json.asObject(root.get("hero_states")).put(String.valueOf(HERO_BK), 0);
        Json.asObject(root.get("hero_states")).put(String.valueOf(HERO_AQ), 1);
        Json.asObject(root.get("hero_states")).put(String.valueOf(HERO_WARDEN), 2);
        // Legacy bug: altar building id saved into unit_upgrades instead of hero id.
        Json.asObject(root.get("unit_upgrades")).put("1000022", 2);
        Json.asObject(root.get("unit_upgrades")).put("9999999", 5);
        Json.asObject(root.get("hero_health")).put(String.valueOf(HERO_BK), 100);
        Files.writeString(saveFile, Json.stringify(root), StandardCharsets.UTF_8);
        PlayerState migrated = repository.load(player.account().userId()).orElseThrow();
        assertEquals(3, migrated.heroState(HERO_BK));
        assertEquals(3, migrated.heroState(HERO_AQ));
        assertEquals(3, migrated.heroState(HERO_WARDEN), "legacy sleeping state 2 wakes up on load");
        assertEquals(2, migrated.heroUpgradeLevel(HERO_BK), "legacy altar unit_upgrade migrates to hero_upgrades");
        assertEquals(PlayerState.HERO_HEALTH_READY, migrated.heroHealthValue(HERO_BK),
                "legacy HP/placeholder health normalizes to 0/full (C# SetHeroHealth(hd, 0))");
        assertFalse(migrated.unitUpgrades().containsKey(1_000_022),
                "building id must not remain in unit_upgrades");
        assertFalse(migrated.unitUpgrades().containsKey(9_999_999),
                "invalid unit upgrade id must be removed");
        Map<Integer, Integer> migratedSlots = avatarHeroSlots(ClientAvatarEncoder.encode(migrated))[2];
        assertEquals(3, migratedSlots.get(HERO_BK));
        assertEquals(3, migratedSlots.get(HERO_AQ));
        assertEquals(2, avatarHeroSlots(ClientAvatarEncoder.encode(migrated))[0].get(HERO_BK));
    }

    @Test
    void speedUpHeroHealth530IsNoOpLikeCSharp() {
        PlayerState player = newPlayer();
        assertEquals(1, process(player, 1, buyBuilding(10, 10, ALTAR_BK_DATA).toByteArray()).processed());
        Building altar = buildingByData(player, ALTAR_BK_DATA);
        assertNotNull(altar);
        player.setHeroHealth(HERO_BK, 321);
        altar.setHeroHealthValue(321);
        int gemsBefore = player.account().gems();

        byte[] speedUp530 = new ByteWriter()
                .writeInt(530).writeInt(altar.id()).writeInt(999).toByteArray();
        CommandDispatcher.Result result = process(player, 1, speedUp530);

        assertEquals(1, result.processed(), "530 is parsed but has no Process() in C#");
        assertEquals(321, player.heroHealthValue(HERO_BK), "530 must not heal the hero");
        assertEquals(321, altar.heroHealth(), "530 must not change altar hero_health");
        assertEquals(gemsBefore, player.account().gems(), "530 must not spend gems");
    }

    private record UnitDataView(int trainingCost) {
    }

    private static UnitDataView unit(GameData data, int id) {
        GameData.UnitData unit = data.unit(id);
        assertNotNull(unit);
        return new UnitDataView(unit.trainingCostAt(0));
    }
}
