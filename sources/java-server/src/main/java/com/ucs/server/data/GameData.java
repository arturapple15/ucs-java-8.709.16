package com.ucs.server.data;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Minimal game data lookup needed by the Phase-2 village commands.
 *
 * <p>Only the columns used by buildings, obstacles, decorations, resources, globals and
 * experience levels are loaded from the selected CSV files copied from
 * {@code Gamefiles/logic/}. Global IDs follow {@code GlobalID.CreateGlobalID}:
 * buildings {@code 1000000 + row}, resources {@code 3000000 + row}, obstacles
 * {@code 8000000 + row}, traps {@code 12000000 + row}, decos {@code 18000000 + row}.</p>
 */
public final class GameData {

    private static final String BASE = "/gamefiles/logic/";

    /** Sizes of the newShop* arrays serialized in the village JSON (C# GameObjectManager.Save). */
    public static final int SHOP_BUILDING_SLOTS = 33;
    public static final int SHOP_TRAP_SLOTS = 10;
    public static final int SHOP_DECO_SLOTS = 38;

    public record ResourceData(int globalId, String name, boolean premiumCurrency) {
    }

    public record BuildingData(
            int globalId,
            int csvRow,
            String name,
            String buildingClass,
            int width,
            int height,
            String producesResource,
            int[] resourcePerHour,
            int[] resourceMax,
            int[] buildCost,
            String[] buildResource,
            int[] buildTimeSeconds,
            int[] boostCost,
            int[] maxStoredGold,
            int[] maxStoredElixir,
            int[] maxStoredDarkElixir,
            int[] maxStoredWarGold,
            int[] maxStoredWarElixir,
            int[] maxStoredWarDarkElixir,
            int[] housingSpace,
            int[] unitProduction,
            boolean forgesSpells,
            boolean forgesMiniSpells,
            boolean bunker,
            boolean upgradesUnits,
            int ammoCount,
            String ammoResource,
            int ammoCost,
            boolean locked,
            boolean combat,
            int[] requiredTownHall) {

        public boolean isWorkerBuilding() {
            return "Worker".equals(buildingClass);
        }

        public boolean isTownHall() {
            return "Town Hall".equals(buildingClass);
        }

        public boolean isWall() {
            return "Wall".equals(buildingClass);
        }

        public boolean isSpellForge() {
            return forgesSpells || forgesMiniSpells;
        }

        public boolean hasUnitStorage() {
            return valueAt(housingSpace, 0) > 0;
        }

        public boolean hasUnitProduction() {
            return valueAt(unitProduction, 0) > 0;
        }

        /** Port of {@code BuildingData.UpgradesUnits}: true for the Laboratory. */
        public boolean upgradesUnits() {
            return upgradesUnits;
        }

        public int housingSpaceAt(int level) {
            return valueAt(housingSpace, level);
        }

        public int unitProductionAt(int level) {
            return valueAt(unitProduction, level);
        }

        public int levelCount() {
            return buildCost.length;
        }

        public int buildCostAt(int level) {
            return valueAt(buildCost, level);
        }

        public String buildResourceAt(int level) {
            return stringAt(buildResource, level);
        }

        public int constructionTimeAt(int level) {
            return valueAt(buildTimeSeconds, level);
        }

        /**
         * Highest zero-based upgrade level allowed at the given displayed Town Hall level
         * (1..11), using the CSV {@code TownHallLevel} requirement array. Returns -1 when the
         * building cannot be built yet at that Town Hall.
         */
        public int maxLevelForTownHall(int displayedTownHallLevel) {
            int best = -1;
            int count = Math.min(levelCount(), requiredTownHall == null ? 0 : requiredTownHall.length);
            for (int level = 0; level < count; level++) {
                int required = requiredTownHall[level];
                if (required > 0 && required <= displayedTownHallLevel) {
                    best = level;
                }
            }
            return best;
        }

        public int requiredTownHallAt(int level) {
            return valueAt(requiredTownHall, level);
        }

        /** Port of {@code BuildingData.BoostCost[UpgradeLevel]} used by command 526. */
        public int boostCostAt(int level) {
            return valueAt(boostCost, level);
        }

        public int resourcePerHourAt(int level) {
            return valueAt(resourcePerHour, level);
        }

        public int resourceMaxAt(int level) {
            return valueAt(resourceMax, level);
        }

        public int maxStoredGoldAt(int level) {
            return valueAt(maxStoredGold, level);
        }

        public int maxStoredElixirAt(int level) {
            return valueAt(maxStoredElixir, level);
        }

        public int maxStoredDarkElixirAt(int level) {
            return valueAt(maxStoredDarkElixir, level);
        }

        public int maxStoredWarGoldAt(int level) {
            return valueAt(maxStoredWarGold, level);
        }

        public int maxStoredWarElixirAt(int level) {
            return valueAt(maxStoredWarElixir, level);
        }

        public int maxStoredWarDarkElixirAt(int level) {
            return valueAt(maxStoredWarDarkElixir, level);
        }

        private static int valueAt(int[] values, int index) {
            if (values == null || index < 0 || index >= values.length) {
                return 0;
            }
            return values[index];
        }

        private static String stringAt(String[] values, int index) {
            if (values == null || index < 0 || index >= values.length) {
                return "";
            }
            return values[index] == null ? "" : values[index];
        }
    }

    public record ObstacleData(
            int globalId,
            String name,
            int clearTimeSeconds,
            int width,
            int height,
            String clearResource,
            int clearCost,
            String lootResource,
            int lootCount,
            int respawnWeight,
            boolean tombstone) {
    }

    public record DecoData(
            int globalId,
            int csvRow,
            String name,
            String buildResource,
            int buildCost,
            int width,
            int height,
            int maxCount,
            int requiredExpLevel,
            boolean availableInShop) {

        /** Port of {@code DecoData.GetSellPrice()} from the C# reference. */
        public int sellPrice() {
            int calculation = (int) (((long) buildCost * 1_717_986_919L) >> 32);
            return (calculation >> 2) + (calculation >> 31);
        }
    }

    public record TrapData(
            int globalId,
            int csvRow,
            String name,
            int width,
            int height,
            String[] buildResources,
            int[] buildCost,
            int[] buildTimeSeconds,
            int[] requiredTownHall) {

        /** Number of build/upgrade levels in traps.csv. */
        public int levelCount() {
            return buildCost == null ? 0 : buildCost.length;
        }

        /** Highest zero-based level allowed at the given displayed Town Hall (or -1). */
        public int maxLevelForTownHall(int displayedTownHallLevel) {
            int best = -1;
            int count = Math.min(buildCost == null ? 0 : buildCost.length,
                    requiredTownHall == null ? 0 : requiredTownHall.length);
            for (int level = 0; level < count; level++) {
                int required = requiredTownHall[level];
                if (required > 0 && required <= displayedTownHallLevel) {
                    best = level;
                }
            }
            return best;
        }

        public String buildResourceAt(int level) {
            if (buildResources == null || buildResources.length == 0) {
                return "";
            }
            int index = Math.max(0, Math.min(level, buildResources.length - 1));
            String value = buildResources[index];
            return value == null ? "" : value;
        }

        public int buildCostAt(int level) {
            if (buildCost == null || buildCost.length == 0) {
                return 0;
            }
            int index = Math.max(0, Math.min(level, buildCost.length - 1));
            return buildCost[index];
        }

        /** Port of {@code TrapData.GetConstructionTime(level)} (D/H/M, no seconds column). */
        public int constructionTimeAt(int level) {
            if (buildTimeSeconds == null || buildTimeSeconds.length == 0) {
                return 0;
            }
            int index = Math.max(0, Math.min(level, buildTimeSeconds.length - 1));
            return buildTimeSeconds[index];
        }

        /** Port of {@code TrapData.GetSellPrice(level)} from the C# reference. */
        public int sellPriceAt(int level) {
            long cost = buildCostAt(level);
            int calculation = (int) ((cost * 2L * 1_717_986_919L) >> 32);
            return (calculation >> 2) + (calculation >> 31);
        }
    }

    /** An achievement row from {@code achievements.csv} (global ID {@code 23000000 + row}). */
    public record AchievementData(
            int globalId,
            String name,
            int level,
            String action,
            String actionData,
            int actionCount,
            int expReward,
            int diamondReward) {
    }

    /**
     * A trainable character (global ID {@code 4000000 + row}) or spell
     * (global ID {@code 26000000 + row}), built from {@code characters.csv}/{@code spells.csv}.
     */
    public record UnitData(
            int globalId,
            String name,
            boolean spell,
            int housingSpace,
            int[] trainingTime,
            int[] trainingCost,
            String trainingResource,
            int productionHouseLevel,
            boolean enabledByCalendar,
            int[] upgradeTimeHours,
            int[] upgradeCost,
            String[] upgradeResource,
            int[] laboratoryLevel) {

        public int trainingTimeAt(int level) {
            if (trainingTime.length == 0) {
                return 0;
            }
            int index = Math.max(0, Math.min(level, trainingTime.length - 1));
            return trainingTime[index];
        }

        public int trainingCostAt(int level) {
            if (trainingCost.length == 0) {
                return 0;
            }
            int index = Math.max(0, Math.min(level, trainingCost.length - 1));
            return trainingCost[index];
        }

        /** C# {@code CombatItemData.GetUpgradeLevelCount()}: number of UpgradeCost entries. */
        public int upgradeLevelCount() {
            return upgradeCost.length;
        }

        public int upgradeCostAt(int level) {
            if (upgradeCost.length == 0) {
                return 0;
            }
            int index = Math.max(0, Math.min(level, upgradeCost.length - 1));
            return upgradeCost[index];
        }

        public String upgradeResourceAt(int level) {
            if (upgradeResource.length == 0) {
                return "";
            }
            int index = Math.max(0, Math.min(level, upgradeResource.length - 1));
            return upgradeResource[index] == null ? "" : upgradeResource[index];
        }

        public int upgradeTimeSecondsAt(int level) {
            if (upgradeTimeHours.length == 0) {
                return 0;
            }
            int index = Math.max(0, Math.min(level, upgradeTimeHours.length - 1));
            long seconds = (long) upgradeTimeHours[index] * 3600L;
            return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, seconds));
        }

        public int laboratoryLevelAt(int level) {
            if (laboratoryLevel.length == 0) {
                return 0;
            }
            int index = Math.max(0, Math.min(level, laboratoryLevel.length - 1));
            return laboratoryLevel[index];
        }
    }

    /**
     * A hero row from {@code heroes.csv} (global ID {@code 28000000 + row}: Barbarian King,
     * Archer Queen, Grand Warden). Upgrade arrays hold one entry per hero level.
     */
    public record HeroData(
            int globalId,
            String name,
            int[] upgradeTimeHours,
            int[] upgradeCost,
            String[] upgradeResource,
            int[] requiredTownHallLevel,
            int[] hitpoints) {

        public int upgradeLevelCount() {
            return upgradeCost.length;
        }

        public int upgradeCostAt(int level) {
            if (upgradeCost.length == 0) {
                return 0;
            }
            return upgradeCost[Math.max(0, Math.min(level, upgradeCost.length - 1))];
        }

        public String upgradeResourceAt(int level) {
            if (upgradeResource.length == 0) {
                return "";
            }
            String value = upgradeResource[Math.max(0, Math.min(level, upgradeResource.length - 1))];
            return value == null ? "" : value;
        }

        public int upgradeTimeSecondsAt(int level) {
            if (upgradeTimeHours.length == 0) {
                return 0;
            }
            int hours = upgradeTimeHours[Math.max(0, Math.min(level, upgradeTimeHours.length - 1))];
            return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, (long) hours * 3600L));
        }

        public int requiredTownHallAt(int level) {
            if (requiredTownHallLevel.length == 0) {
                return 1;
            }
            return requiredTownHallLevel[Math.max(0, Math.min(level, requiredTownHallLevel.length - 1))];
        }

        public int hitpointsAt(int level) {
            if (hitpoints == null || hitpoints.length == 0) {
                return 0;
            }
            return hitpoints[Math.max(0, Math.min(level, hitpoints.length - 1))];
        }
    }

    /** Maps a hero altar building data id to its hero global id (0 when not an altar). */
    public static int heroIdForAltarData(int buildingDataId) {
        return switch (buildingDataId) {
            case 1_000_022 -> 28_000_000; // Hero Altar Barbarian King
            case 1_000_025 -> 28_000_001; // Hero Altar Archer Queen
            case 1_000_030, 1_000_033 -> 28_000_002; // Hero Altar Grand Warden
            default -> 0;
        };
    }

    public static boolean isHeroGlobalId(int globalId) {
        return globalId >= 28_000_000 && globalId < 28_000_100;
    }

    /** A goblin campaign mission row from {@code npcs.csv} (table index = {@code levelId - 17000000}). */
    public record NpcData(
            int index,
            String name,
            String levelFile,
            int expLevel,
            int gold,
            int elixir,
            boolean alwaysUnlocked) {
    }

    /** A Town Hall row from {@code townhall_levels.csv} (index 0 = level 1). */
    public record TownHallData(
            int index,
            int attackCost,
            int resourceStorageLootPercentage,
            int darkElixirStorageLootPercentage,
            int resourceStorageLootCap,
            int darkElixirStorageLootCap) {
    }

    /** A shield/guard shop row from {@code shields.csv} (global ID {@code 20000000 + row}). */
    public record ShieldData(
            int globalId,
            String name,
            int timeH,
            int guardTimeH,
            int diamonds,
            int cooldownSeconds,
            int lockedAboveScore) {
    }

    private static final GameData DEFAULT = loadDefault();

    private final Map<Integer, BuildingData> buildingsById;
    private final List<BuildingData> buildings;
    private final Map<Integer, ObstacleData> obstaclesById;
    private final Map<Integer, DecoData> decosById;
    private final List<DecoData> decos;
    private final Map<Integer, TrapData> trapsById;
    private final List<TrapData> traps;
    private final Map<String, ResourceData> resourcesByName;
    private final Map<Integer, ResourceData> resourcesById;
    private final Map<Integer, UnitData> unitsById;
    private final Map<Integer, HeroData> heroesById;
    private final List<HeroData> heroes;
    private final Map<String, Long> globals;
    private final Map<Integer, Integer> experiencePoints;
    private final Map<Integer, NpcData> npcsByIndex;
    private final List<TownHallData> townHalls;
    private final List<Map<String, Integer>> townHallBuildingLimits;
    private final Map<Integer, AchievementData> achievementsById;
    private final List<AchievementData> achievements;
    private final Map<Integer, ShieldData> shieldsById;

    private GameData(Map<Integer, BuildingData> buildingsById,
                     List<BuildingData> buildings,
                     Map<Integer, ObstacleData> obstaclesById,
                     Map<Integer, DecoData> decosById,
                     List<DecoData> decos,
                     Map<Integer, TrapData> trapsById,
                     List<TrapData> traps,
                     Map<String, ResourceData> resourcesByName,
                     Map<Integer, ResourceData> resourcesById,
                     Map<Integer, UnitData> unitsById,
                     Map<Integer, HeroData> heroesById,
                     List<HeroData> heroes,
                     Map<String, Long> globals,
                     Map<Integer, Integer> experiencePoints,
                     Map<Integer, NpcData> npcsByIndex,
                     List<TownHallData> townHalls,
                     List<Map<String, Integer>> townHallBuildingLimits,
                     Map<Integer, AchievementData> achievementsById,
                     List<AchievementData> achievements,
                     Map<Integer, ShieldData> shieldsById) {
        this.buildingsById = buildingsById;
        this.buildings = buildings;
        this.obstaclesById = obstaclesById;
        this.decosById = decosById;
        this.decos = decos;
        this.trapsById = trapsById;
        this.traps = traps;
        this.resourcesByName = resourcesByName;
        this.resourcesById = resourcesById;
        this.unitsById = unitsById;
        this.heroesById = heroesById;
        this.heroes = heroes;
        this.globals = globals;
        this.experiencePoints = experiencePoints;
        this.npcsByIndex = npcsByIndex;
        this.townHalls = townHalls;
        this.townHallBuildingLimits = townHallBuildingLimits;
        this.achievementsById = achievementsById;
        this.achievements = achievements;
        this.shieldsById = shieldsById;
    }

    public static GameData getDefault() {
        return DEFAULT;
    }

    private static GameData loadDefault() {
        try {
            Map<String, ResourceData> resourcesByName = new HashMap<>();
            Map<Integer, ResourceData> resourcesById = new HashMap<>();
            CsvTable resources = loadTable("resources.csv");
            for (int i = 0; i < resources.rowCount(); i++) {
                CsvTable.Row row = resources.row(i);
                String name = row.scalar("Name");
                ResourceData data = new ResourceData(3_000_000 + i, name, row.booleanScalar("PremiumCurrency"));
                resourcesByName.put(name, data);
                resourcesById.put(data.globalId(), data);
            }

            Map<Integer, BuildingData> buildingsById = new HashMap<>();
            List<BuildingData> buildings = new ArrayList<>();
            CsvTable buildingTable = loadTable("buildings.csv");
            for (int i = 0; i < buildingTable.rowCount(); i++) {
                CsvTable.Row row = buildingTable.row(i);
                int[] d = row.arrayInts("BuildTimeD");
                int[] h = row.arrayInts("BuildTimeH");
                int[] m = row.arrayInts("BuildTimeM");
                int[] s = row.arrayInts("BuildTimeS");
                int[] buildTimes = new int[d.length];
                for (int level = 0; level < buildTimes.length; level++) {
                    long seconds = (long) valueAt(d, level) * 86_400L
                            + (long) valueAt(h, level) * 3_600L
                            + (long) valueAt(m, level) * 60L
                            + valueAt(s, level);
                    buildTimes[level] = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, seconds));
                }
                int globalId = 1_000_000 + i;
                BuildingData data = new BuildingData(
                        globalId,
                        i,
                        row.scalar("Name"),
                        row.scalar("BuildingClass"),
                        row.intScalar("Width", 0),
                        row.intScalar("Height", 0),
                        row.scalar("ProducesResource"),
                        row.arrayInts("ResourcePerHour"),
                        row.arrayInts("ResourceMax"),
                        row.arrayInts("BuildCost"),
                        row.arrayStringArray("BuildResource"),
                        buildTimes,
                        row.arrayInts("BoostCost"),
                        row.arrayInts("MaxStoredGold"),
                        row.arrayInts("MaxStoredElixir"),
                        row.arrayInts("MaxStoredDarkElixir"),
                        row.arrayInts("MaxStoredWarGold"),
                        row.arrayInts("MaxStoredWarElixir"),
                        row.arrayInts("MaxStoredWarDarkElixir"),
                        row.arrayInts("HousingSpace"),
                        row.arrayInts("UnitProduction"),
                        row.booleanScalar("ForgesSpells"),
                        row.booleanScalar("ForgesMiniSpells"),
                        row.booleanScalar("Bunker"),
                        row.booleanScalar("UpgradesUnits"),
                        row.intScalar("AmmoCount", 0),
                        row.scalar("AmmoResource"),
                        row.intScalar("AmmoCost", 0),
                        row.booleanScalar("Locked"),
                        "Defense".equals(row.scalar("BuildingClass"))
                                || valueAt(row.arrayInts("Damage"), 0) > 0,
                        row.arrayInts("TownHallLevel"));
                buildingsById.put(globalId, data);
                buildings.add(data);
            }

            Map<Integer, ObstacleData> obstaclesById = new HashMap<>();
            CsvTable obstacleTable = loadTable("obstacles.csv");
            for (int i = 0; i < obstacleTable.rowCount(); i++) {
                CsvTable.Row row = obstacleTable.row(i);
                int globalId = 8_000_000 + i;
                obstaclesById.put(globalId, new ObstacleData(
                        globalId,
                        row.scalar("Name"),
                        row.intScalar("ClearTimeSeconds", 0),
                        row.intScalar("Width", 1),
                        row.intScalar("Height", 1),
                        row.scalar("ClearResource"),
                        row.intScalar("ClearCost", 0),
                        row.scalar("LootResource"),
                        row.intScalar("LootCount", 0),
                        row.intScalar("RespawnWeight", 0),
                        row.booleanScalar("IsTombstone")));
            }

            Map<Integer, DecoData> decosById = new HashMap<>();
            List<DecoData> decos = new ArrayList<>();
            CsvTable decoTable = loadTable("decos.csv");
            for (int i = 0; i < decoTable.rowCount(); i++) {
                CsvTable.Row row = decoTable.row(i);
                int globalId = 18_000_000 + i;
                DecoData deco = new DecoData(
                        globalId,
                        i,
                        row.scalar("Name"),
                        row.scalar("BuildResource"),
                        row.intScalar("BuildCost", 0),
                        row.intScalar("Width", 1),
                        row.intScalar("Height", 1),
                        row.intScalar("MaxCount", 0),
                        row.intScalar("RequiredExpLevel", 0),
                        !row.booleanScalar("IsRed") && !row.booleanScalar("NotInShop"));
                decosById.put(globalId, deco);
                decos.add(deco);
            }

            Map<Integer, TrapData> trapsById = new HashMap<>();
            List<TrapData> traps = new ArrayList<>();
            CsvTable trapTable = loadTable("traps.csv");
            for (int i = 0; i < trapTable.rowCount(); i++) {
                CsvTable.Row row = trapTable.row(i);
                int globalId = 12_000_000 + i;
                int[] trapD = row.arrayInts("BuildTimeD");
                int[] trapH = row.arrayInts("BuildTimeH");
                int[] trapM = row.arrayInts("BuildTimeM");
                int[] trapS = row.arrayInts("BuildTimeS");
                int[] trapTimes = new int[trapD.length];
                for (int level = 0; level < trapTimes.length; level++) {
                    long seconds = (long) valueAt(trapD, level) * 86_400L
                            + (long) valueAt(trapH, level) * 3_600L
                            + (long) valueAt(trapM, level) * 60L
                            + valueAt(trapS, level);
                    trapTimes[level] = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, seconds));
                }
                TrapData trap = new TrapData(
                        globalId,
                        i,
                        row.scalar("Name"),
                        row.intScalar("Width", 1),
                        row.intScalar("Height", 1),
                        row.arrayStringArray("BuildResource"),
                        row.arrayInts("BuildCost"),
                        trapTimes,
                        row.arrayInts("TownHallLevel"));
                trapsById.put(globalId, trap);
                traps.add(trap);
            }

            Map<Integer, UnitData> unitsById = new HashMap<>();
            CsvTable characterTable = loadTable("characters.csv");
            for (int i = 0; i < characterTable.rowCount(); i++) {
                CsvTable.Row row = characterTable.row(i);
                int globalId = 4_000_000 + i;
                unitsById.put(globalId, new UnitData(
                        globalId,
                        row.scalar("Name"),
                        false,
                        row.intScalar("HousingSpace", 1),
                        row.arrayInts("TrainingTime"),
                        row.arrayInts("TrainingCost"),
                        row.scalar("TrainingResource"),
                        row.intScalar("BarrackLevel", 0),
                        row.booleanScalar("EnabledByCalendar"),
                        row.arrayInts("UpgradeTimeH"),
                        row.arrayInts("UpgradeCost"),
                        row.arrayStringArray("UpgradeResource"),
                        row.arrayInts("LaboratoryLevel")));
            }
            CsvTable spellTable = loadTable("spells.csv");
            for (int i = 0; i < spellTable.rowCount(); i++) {
                CsvTable.Row row = spellTable.row(i);
                int globalId = 26_000_000 + i;
                unitsById.put(globalId, new UnitData(
                        globalId,
                        row.scalar("Name"),
                        true,
                        row.intScalar("HousingSpace", 1),
                        row.arrayInts("TrainingTime"),
                        row.arrayInts("TrainingCost"),
                        row.scalar("TrainingResource"),
                        row.intScalar("SpellForgeLevel", 0),
                        row.booleanScalar("EnabledByCalendar"),
                        row.arrayInts("UpgradeTimeH"),
                        row.arrayInts("UpgradeCost"),
                        row.arrayStringArray("UpgradeResource"),
                        row.arrayInts("LaboratoryLevel")));
            }

            Map<Integer, HeroData> heroesById = new HashMap<>();
            List<HeroData> heroes = new ArrayList<>();
            CsvTable heroTable = loadTable("heroes.csv");
            for (int i = 0; i < heroTable.rowCount(); i++) {
                CsvTable.Row row = heroTable.row(i);
                int globalId = 28_000_000 + i;
                HeroData hero = new HeroData(
                        globalId,
                        row.scalar("Name"),
                        row.arrayInts("UpgradeTimeH"),
                        row.arrayInts("UpgradeCost"),
                        row.arrayStringArray("UpgradeResource"),
                        row.arrayInts("RequiredTownHallLevel"),
                        row.arrayInts("Hitpoints"));
                heroesById.put(globalId, hero);
                heroes.add(hero);
            }

            Map<String, Long> globals = new HashMap<>();
            CsvTable globalsTable = loadTable("globals.csv");
            for (CsvTable.Row row : globalsTable.rows()) {
                globals.put(row.scalar("Name"), row.longScalar("NumberValue", 0L));
            }

            Map<Integer, Integer> experience = new HashMap<>();
            CsvTable expTable = loadTable("experience_levels.csv");
            for (CsvTable.Row row : expTable.rows()) {
                String name = row.scalar("Name");
                try {
                    experience.put(Integer.parseInt(name), row.intScalar("ExpPoints", 0));
                } catch (NumberFormatException ignored) {
                    // Header-like entries are not expected, but skip malformed names defensively.
                }
            }

            Map<Integer, NpcData> npcsByIndex = new HashMap<>();
            CsvTable npcTable = loadTable("npcs.csv");
            for (int i = 0; i < npcTable.rowCount(); i++) {
                CsvTable.Row row = npcTable.row(i);
                npcsByIndex.put(i, new NpcData(
                        i,
                        row.scalar("Name"),
                        row.scalar("LevelFile"),
                        row.intScalar("ExpLevel", 0),
                        row.intScalar("Gold", 0),
                        row.intScalar("Elixir", 0),
                        row.booleanScalar("AlwaysUnlocked")));
            }

            List<TownHallData> townHalls = new ArrayList<>();
            List<Map<String, Integer>> townHallBuildingLimits = new ArrayList<>();
            Map<String, Integer> cumulativeLimits = new HashMap<>();
            CsvTable townHallTable = loadTable("townhall_levels.csv");
            List<String> townHallHeaders = townHallTable.headers();
            for (int i = 0; i < townHallTable.rowCount(); i++) {
                CsvTable.Row row = townHallTable.row(i);
                townHalls.add(new TownHallData(
                        i,
                        row.intScalar("AttackCost", 0),
                        row.intScalar("ResourceStorageLootPercentage", 0),
                        row.intScalar("DarkElixirStorageLootPercentage", 0),
                        row.intScalar("ResourceStorageLootCap", 0),
                        row.intScalar("DarkElixirStorageLootCap", 0)));
                // townhall_levels.csv only writes a cell when the limit changes at that Town
                // Hall; empty cells inherit the previous Town Hall's value.
                for (String header : townHallHeaders) {
                    if ("Name".equals(header)) {
                        continue;
                    }
                    int value = row.intScalar(header, Integer.MIN_VALUE);
                    if (value != Integer.MIN_VALUE) {
                        cumulativeLimits.put(header, value);
                    }
                }
                townHallBuildingLimits.add(com.ucs.server.util.Compat.copyMap(cumulativeLimits));
            }

            Map<Integer, AchievementData> achievementsById = new HashMap<>();
            List<AchievementData> achievements = new ArrayList<>();
            CsvTable achievementTable = loadTable("achievements.csv");
            for (int i = 0; i < achievementTable.rowCount(); i++) {
                CsvTable.Row row = achievementTable.row(i);
                int globalId = 23_000_000 + i;
                AchievementData achievement = new AchievementData(
                        globalId,
                        row.scalar("Name"),
                        row.intScalar("Level", 0),
                        row.scalar("Action"),
                        row.scalar("ActionData"),
                        row.intScalar("ActionCount", 0),
                        row.intScalar("ExpReward", 0),
                        row.intScalar("DiamondReward", 0));
                achievementsById.put(globalId, achievement);
                achievements.add(achievement);
            }

            Map<Integer, ShieldData> shieldsById = new HashMap<>();
            CsvTable shieldTable = loadTable("shields.csv");
            for (int i = 0; i < shieldTable.rowCount(); i++) {
                CsvTable.Row row = shieldTable.row(i);
                int globalId = 20_000_000 + i;
                shieldsById.put(globalId, new ShieldData(
                        globalId,
                        row.scalar("Name"),
                        row.intScalar("TimeH", 0),
                        row.intScalar("GuardTimeH", 0),
                        row.intScalar("Diamonds", 0),
                        row.intScalar("CooldownS", 0),
                        row.intScalar("LockedAboveScore", 0)));
            }

            return new GameData(
                    Collections.unmodifiableMap(buildingsById),
                    com.ucs.server.util.Compat.copyList(buildings),
                    Collections.unmodifiableMap(obstaclesById),
                    Collections.unmodifiableMap(decosById),
                    com.ucs.server.util.Compat.copyList(decos),
                    Collections.unmodifiableMap(trapsById),
                    com.ucs.server.util.Compat.copyList(traps),
                    Collections.unmodifiableMap(resourcesByName),
                    Collections.unmodifiableMap(resourcesById),
                    Collections.unmodifiableMap(unitsById),
                    Collections.unmodifiableMap(heroesById),
                    com.ucs.server.util.Compat.copyList(heroes),
                    Collections.unmodifiableMap(globals),
                    Collections.unmodifiableMap(experience),
                    Collections.unmodifiableMap(npcsByIndex),
                    com.ucs.server.util.Compat.copyList(townHalls),
                    com.ucs.server.util.Compat.copyList(townHallBuildingLimits),
                    Collections.unmodifiableMap(achievementsById),
                    com.ucs.server.util.Compat.copyList(achievements),
                    Collections.unmodifiableMap(shieldsById));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load game CSV files", e);
        }
    }

    private static CsvTable loadTable(String name) throws IOException {
        try (InputStream in = GameData.class.getResourceAsStream(BASE + name)) {
            if (in == null) {
                throw new IOException("Classpath resource not found: " + BASE + name);
            }
            return CsvTable.parse(in);
        }
    }

    private static int valueAt(int[] values, int index) {
        if (values == null || index < 0 || index >= values.length) {
            return 0;
        }
        return values[index];
    }

    public BuildingData building(int globalId) {
        if (globalId == 1_000_033) {
            // The 8.709.16 buildings.csv row for the Grand Warden altar is 1000030, while some
            // prompt/client maps refer to the Warden altar as 1000033; accept both.
            BuildingData warden = buildingsById.get(1_000_030);
            if (warden != null) {
                return warden;
            }
        }
        return buildingsById.get(globalId);
    }

    public List<BuildingData> buildings() {
        return buildings;
    }

    public List<DecoData> decos() {
        return decos;
    }

    public List<TrapData> traps() {
        return traps;
    }

    /**
     * Fills {@code newShopBuildings} the way the 8.709.16 client does: one slot per logical
     * {@code buildings.csv} row, placed at the CSV row ordinal ({@link BuildingData#csvRow()}),
     * containing the cumulative Town Hall limit from {@code townhall_levels.csv}. The Town Hall
     * slot has no limit column and stays 0. Only the first {@code slots} CSV rows fit.
     */
    public int[] shopBuildingLimits(int internalTownHallLevel, int slots) {
        int[] result = new int[Math.max(0, slots)];
        for (BuildingData building : buildings) {
            int index = building.csvRow();
            if (index < 0 || index >= result.length) {
                continue;
            }
            result[index] = building.isTownHall()
                    ? 0 : buildingLimit(internalTownHallLevel, building.name());
        }
        return result;
    }

    /**
     * Fills {@code newShopTraps}: one slot per logical {@code traps.csv} row (slot = CSV row
     * ordinal) with the cumulative Town Hall trap limit from {@code townhall_levels.csv}.
     */
    public int[] shopTrapLimits(int internalTownHallLevel, int slots) {
        int[] result = new int[Math.max(0, slots)];
        for (TrapData trap : traps) {
            int index = trap.csvRow();
            if (index < 0 || index >= result.length) {
                continue;
            }
            result[index] = buildingLimit(internalTownHallLevel, trap.name());
        }
        return result;
    }

    /**
     * Fills {@code newShopDecos}: one slot per logical {@code decos.csv} row (slot = CSV row
     * ordinal) with the decoration's {@code MaxCount} when the avatar has reached
     * {@code RequiredExpLevel}, otherwise 0 (matching the client's TH1 template, which only
     * exposes the decorations without an experience requirement).
     */
    public int[] shopDecoCounts(int avatarLevel, int slots) {
        int[] result = new int[Math.max(0, slots)];
        for (DecoData deco : decos) {
            int index = deco.csvRow();
            if (index < 0 || index >= result.length) {
                continue;
            }
            boolean unlocked = deco.availableInShop()
                    && deco.requiredExpLevel() <= avatarLevel;
            result[index] = unlocked ? Math.max(0, deco.maxCount()) : 0;
        }
        return result;
    }

    public ObstacleData obstacle(int globalId) {
        return obstaclesById.get(globalId);
    }

    public DecoData deco(int globalId) {
        return decosById.get(globalId);
    }

    public TrapData trap(int globalId) {
        return trapsById.get(globalId);
    }

    public ResourceData resourceByName(String name) {
        return name == null ? null : resourcesByName.get(name);
    }

    public ResourceData resourceById(int globalId) {
        return resourcesById.get(globalId);
    }

    public UnitData unit(int globalId) {
        return unitsById.get(globalId);
    }

    public HeroData hero(int globalId) {
        return heroesById.get(globalId);
    }

    public List<HeroData> heroes() {
        return heroes;
    }

    public HeroData heroByName(String name) {
        if (name == null) {
            return null;
        }
        for (HeroData hero : heroes) {
            if (name.equalsIgnoreCase(hero.name())) {
                return hero;
            }
        }
        return null;
    }

    public NpcData npc(int index) {
        return npcsByIndex.get(index);
    }

    public int npcCount() {
        return npcsByIndex.size();
    }

    public AchievementData achievement(int globalId) {
        return achievementsById.get(globalId);
    }

    public List<AchievementData> achievements() {
        return achievements;
    }

    public ShieldData shield(int globalId) {
        return shieldsById.get(globalId);
    }

    /** Returns the Town Hall row for the internal zero-based level (10 = TH11), or {@code null}. */
    public TownHallData townHall(int level) {
        if (level < 0 || level >= townHalls.size()) {
            return null;
        }
        return townHalls.get(level);
    }

    /**
     * Maximum allowed count of a building/trap type at the internal zero-based Town Hall level
     * (0 = TH1, 10 = TH11), read from the cumulative {@code townhall_levels.csv} columns.
     */
    public int buildingLimit(int internalTownHallLevel, String columnName) {
        if (internalTownHallLevel < 0 || internalTownHallLevel >= townHallBuildingLimits.size()
                || columnName == null) {
            return 0;
        }
        // CsvTable strips spaces from header names ("AirDefense"), while building/trap names
        // keep them ("Air Defense"); normalize before lookup.
        String key = columnName.replace(" ", "");
        return townHallBuildingLimits.get(internalTownHallLevel).getOrDefault(key, 0);
    }

    public List<Map<String, Integer>> townHallBuildingLimits() {
        return townHallBuildingLimits;
    }

    public long global(String name, long defaultValue) {
        Long value = globals.get(name);
        return value == null ? defaultValue : value;
    }

    public int experienceForLevel(int level) {
        Integer value = experiencePoints.get(level);
        return value == null ? Integer.MAX_VALUE : value;
    }

    public boolean hasExperienceLevel(int level) {
        return experiencePoints.containsKey(level);
    }

    public int maxExperienceLevel() {
        int max = 0;
        for (Integer level : experiencePoints.keySet()) {
            max = Math.max(max, level);
        }
        return max;
    }

    /**
     * Port of {@code GamePlayUtil.GetResourceDiamondCost} / {@code Globals.GetResourceDiamondCost}
     * (and {@code GetDarkElixirDiamondCost} for DarkElixir). Used by command 518
     * BuyResourcesCommand so the gems deducted match the client.
     */
    public int resourceDiamondCost(int resourceCount, ResourceData resourceData) {
        if (resourceData == null || resourceCount < 1) {
            return 0;
        }
        if ("DarkElixir".equals(resourceData.name())) {
            return darkElixirDiamondCost(resourceCount);
        }
        if (resourceCount >= 1_000_000) {
            return calculateResourceCost(10_000_000, 1_000_000,
                    global("RESOURCE_DIAMOND_COST_10000000", 3000),
                    global("RESOURCE_DIAMOND_COST_1000000", 600), resourceCount);
        }
        if (resourceCount >= 100_000) {
            return calculateResourceCost(1_000_000, 100_000,
                    global("RESOURCE_DIAMOND_COST_1000000", 600),
                    global("RESOURCE_DIAMOND_COST_100000", 125), resourceCount);
        }
        if (resourceCount >= 10_000) {
            return calculateResourceCost(100_000, 10_000,
                    global("RESOURCE_DIAMOND_COST_100000", 125),
                    global("RESOURCE_DIAMOND_COST_10000", 25), resourceCount);
        }
        if (resourceCount >= 1_000) {
            return calculateResourceCost(10_000, 1_000,
                    global("RESOURCE_DIAMOND_COST_10000", 25),
                    global("RESOURCE_DIAMOND_COST_1000", 5), resourceCount);
        }
        if (resourceCount >= 100) {
            return calculateResourceCost(1_000, 100,
                    global("RESOURCE_DIAMOND_COST_1000", 5),
                    global("RESOURCE_DIAMOND_COST_100", 1), resourceCount);
        }
        // C# returns RESOURCE_DIAMOND_COST_100 (flat 1 gem) for 1..99 resources.
        return (int) global("RESOURCE_DIAMOND_COST_100", 1);
    }

    private int darkElixirDiamondCost(int resourceCount) {
        if (resourceCount >= 10_000) {
            return calculateResourceCost(100_000, 10_000,
                    global("DARK_ELIXIR_DIAMOND_COST_100000", 3000),
                    global("DARK_ELIXIR_DIAMOND_COST_10000", 600), resourceCount);
        }
        if (resourceCount >= 1_000) {
            return calculateResourceCost(10_000, 1_000,
                    global("DARK_ELIXIR_DIAMOND_COST_10000", 600),
                    global("DARK_ELIXIR_DIAMOND_COST_1000", 125), resourceCount);
        }
        if (resourceCount >= 100) {
            return calculateResourceCost(1_000, 100,
                    global("DARK_ELIXIR_DIAMOND_COST_1000", 125),
                    global("DARK_ELIXIR_DIAMOND_COST_100", 25), resourceCount);
        }
        if (resourceCount >= 10) {
            return calculateResourceCost(100, 10,
                    global("DARK_ELIXIR_DIAMOND_COST_100", 25),
                    global("DARK_ELIXIR_DIAMOND_COST_10", 5), resourceCount);
        }
        return calculateResourceCost(10, 1,
                global("DARK_ELIXIR_DIAMOND_COST_10", 5),
                global("DARK_ELIXIR_DIAMOND_COST_1", 1), resourceCount);
    }

    /** Port of {@code GamePlayUtil.CalculateResourceCost} (banker's rounding via Math.rint). */
    private static int calculateResourceCost(int sup, int inf, long supCost, long infCost, int amount) {
        double value = (double) ((supCost - infCost) * (long) (amount - inf)) / (sup - inf * 1.0);
        return (int) Math.rint(value) + (int) infCost;
    }

    /** Port of {@code Globals.GetSpeedUpCost} + {@code GamePlayUtil.CalculateSpeedUpCost}. */
    public int speedUpCost(int seconds) {
        if (seconds < 1) {
            return 0;
        }
        if (seconds < 60) {
            return (int) global("SPEED_UP_DIAMOND_COST_1_MIN", 1);
        }
        if (seconds < 3600) {
            return calculateSpeedUpCost(3600, 60,
                    global("SPEED_UP_DIAMOND_COST_1_HOUR", 20),
                    global("SPEED_UP_DIAMOND_COST_1_MIN", 1),
                    seconds);
        }
        if (seconds < 86_400) {
            return calculateSpeedUpCost(86_400, 3600,
                    global("SPEED_UP_DIAMOND_COST_24_HOURS", 260),
                    global("SPEED_UP_DIAMOND_COST_1_HOUR", 20),
                    seconds);
        }
        return calculateSpeedUpCost(604_800, 86_400,
                global("SPEED_UP_DIAMOND_COST_1_WEEK", 1000),
                global("SPEED_UP_DIAMOND_COST_24_HOURS", 260),
                seconds);
    }

    private static int calculateSpeedUpCost(int sup, int inf, long supCost, long infCost, int amount) {
        double value = (double) ((supCost - infCost) * (long) (amount - inf)) / (sup - inf);
        // C# Math.Round uses banker's rounding (round half to even).
        return (int) Math.rint(value) + (int) infCost;
    }

    public boolean resourceNameEquals(String a, String b) {
        return a != null && b != null && a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT));
    }

    public static void requireNonNull(Object value, String message) {
        Objects.requireNonNull(value, message);
    }
}
