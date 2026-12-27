package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.BuildingData;
import com.ucs.server.data.GameData.TrapData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Builds realistic random enemy villages for multiplayer search (command 700 ->
 * 24107 EnemyHomeDataMessage).
 *
 * <p>The layout lives on the 44x44 village grid (usable coordinates 2..41). Buildings and traps
 * take their width/height from {@code buildings.csv}/{@code traps.csv}; every footprint is
 * checked against an occupancy grid so nothing overlaps. Composition and upgrade levels come
 * from the cumulative {@code townhall_levels.csv} limits and the {@code TownHallLevel}
 * requirement arrays in the CSVs, so a generated base never exceeds the limits of its Town
 * Hall. The Town Hall and highest-tier defenses are placed in the centre inside the wall rings;
 * resource producers, army camps and other support buildings are arranged towards the
 * perimeter.</p>
 */
public final class ProceduralBaseGenerator {

    public static final int GRID_SIZE = 44;
    public static final int MIN_COORD = 2;
    public static final int MAX_COORD = 41;
    private static final int CENTER_X = 21;
    private static final int CENTER_Y = 21;
    private static final double GRID_CENTER_X = 21.5;
    private static final double GRID_CENTER_Y = 21.5;

    private static final int TOWN_HALL_ID = 1_000_001;
    private static final int WALL_ID = 1_000_010;
    private static final int WORKER_BUILDING_ID = 1_000_015;
    private static final int TRAP_ID_BASE = 12_000_000;
    private static final int SHOP_BUILDING_SLOTS = GameData.SHOP_BUILDING_SLOTS;
    private static final int SHOP_TRAP_SLOTS = GameData.SHOP_TRAP_SLOTS;
    private static final int SHOP_DECO_SLOTS = GameData.SHOP_DECO_SLOTS;

    private static final Set<String> CORE_SUPPORT_BUILDINGS = com.ucs.server.util.Compat.setOf(
            "Alliance Castle",
            "Hero Altar Barbarian King",
            "Hero Altar Archer Queen",
            "Hero Altar Grand Warden");

    private static final Set<String> EXCLUDED_TRAPS = com.ucs.server.util.Compat.setOf(
            "Halloweenbomb", "Slowbomb", "SantaTrap");

    private static final String[] ENEMY_NAMES = {
            "Rival", "Clasher", "VillageRaider", "DarkBarbarian", "GoblinKing",
            "IronFist", "ShadowStorm", "RedDragon", "NightOwl", "WarChief",
            "GoldHunter", "ElixirMage", "Titanium", "LuckyStrike", "SteelWall",
            "FrostByte", "FireBall", "SilentArrow", "RagingHog", "ThunderGod",
            "SilverLion", "BlackKnight", "CrimsonBlade", "StormBreaker", "WildWolf"
    };

    private ProceduralBaseGenerator() {
    }

    /**
     * Result of a procedural generation. {@code townHallLevel} and the account's
     * {@code townHallLevel} are the internal zero-based level (0 = displayed TH1, 10 = TH11).
     */
    public record GeneratedBase(Account account,
                                String villageJson,
                                int townHallLevel,
                                int goldCapacity,
                                int elixirCapacity,
                                int darkElixirCapacity) {
        public int displayedTownHallLevel() {
            return townHallLevel + 1;
        }
    }

    /**
     * Picks a target Town Hall in {@code [attackerTH - 1, attackerTH + 1]} clamped to displayed
     * TH1..TH11 and generates a base for it.
     *
     * @param attackerTownHallLevel attacker internal zero-based Town Hall level (0 = TH1)
     */
    public static GeneratedBase generateForAttacker(int attackerTownHallLevel,
                                                    long attackerUserId,
                                                    int attackerTrophies,
                                                    Random random) {
        Random rng = random == null ? new Random() : random;
        int attackerDisplayed = clamp(attackerTownHallLevel + 1, 1, 11);
        int low = Math.max(1, attackerDisplayed - 1);
        int high = Math.min(11, attackerDisplayed + 1);
        int targetDisplayed = low + rng.nextInt(high - low + 1);
        return generateForTownHall(targetDisplayed, attackerUserId, attackerTrophies, rng);
    }

    /**
     * Generates a base for a concrete displayed Town Hall level (1..11).
     */
    public static GeneratedBase generateForTownHall(int displayedTownHallLevel,
                                                    long attackerUserId,
                                                    int attackerTrophies,
                                                    Random random) {
        Random rng = random == null ? new Random() : random;
        int displayedTH = clamp(displayedTownHallLevel, 1, 11);
        int internalTH = displayedTH - 1;
        GameData data = GameData.getDefault();
        Grid grid = new Grid();

        int innerRadius = Math.max(7, Math.min(12, 6 + (displayedTH + 1) / 2));
        int townHallX = 20;
        int townHallY = 20;
        BuildingData townHallData = data.building(TOWN_HALL_ID);
        if (townHallData == null) {
            throw new IllegalStateException("Town Hall data missing from buildings.csv");
        }
        grid.place(townHallX, townHallY, townHallData.width(), townHallData.height());

        // Reserve the concentric wall rings before placing anything else so the core stays
        // enclosed and outer buildings cannot land on wall cells.
        int wallLimit = data.buildingLimit(internalTH, "Wall");
        BuildingData wallData = data.building(WALL_ID);
        int wallLevel = wallLimit > 0 && wallData != null
                ? wallData.maxLevelForTownHall(displayedTH) : -1;
        List<PlacedWall> walls = new ArrayList<>();
        if (wallLimit > 0 && wallLevel >= 0) {
            collectWallCells(grid, walls, wallLimit, innerRadius, wallLevel);
        }

        // Build the required building list from CSV limits and Town Hall level caps.
        List<Spec> core = new ArrayList<>();
        List<Spec> outer = new ArrayList<>();
        for (BuildingData building : data.buildings()) {
            if (building.isTownHall() || "Npc".equalsIgnoreCase(building.buildingClass())
                    || building.globalId() == WALL_ID) {
                continue;
            }
            if (building.globalId() == WORKER_BUILDING_ID) {
                int limit = data.buildingLimit(internalTH, building.name());
                int huts = Math.min(Math.max(0, limit), Math.max(1, (displayedTH + 1) / 2));
                int level = Math.max(0, building.maxLevelForTownHall(displayedTH));
                for (int i = 0; i < huts; i++) {
                    outer.add(new Spec(building, level, false, 30));
                }
                continue;
            }
            int limit = data.buildingLimit(internalTH, building.name());
            if (limit <= 0) {
                continue;
            }
            int maxLevel = building.maxLevelForTownHall(displayedTH);
            if (maxLevel < 0) {
                continue;
            }
            boolean isCore = "Defense".equalsIgnoreCase(building.buildingClass())
                    || CORE_SUPPORT_BUILDINGS.contains(building.name());
            int priority = isCore ? corePriority(building.name()) : 0;
            for (int i = 0; i < limit; i++) {
                if (isCore) {
                    core.add(new Spec(building, maxLevel, true, priority));
                } else {
                    outer.add(new Spec(building, maxLevel, false, outerPriority(building)));
                }
            }
        }

        List<PlacedBuilding> placed = new ArrayList<>();
        placed.add(new PlacedBuilding(townHallData, internalTH, townHallX, townHallY));

        // Core: Town Hall and the most important defenses closest to the centre, strictly
        // inside the innermost wall ring when there is room.
        core.sort(Comparator.comparingInt((Spec s) -> s.priority)
                .thenComparingInt(s -> s.building.globalId()));
        int interiorMinX = CENTER_X - innerRadius + 1;
        int interiorMaxX = CENTER_X + innerRadius - 1;
        int interiorMinY = CENTER_Y - innerRadius + 1;
        int interiorMaxY = CENTER_Y + innerRadius - 1;
        for (Spec spec : core) {
            int[] pos = findPlacement(grid, spec.building.width(), spec.building.height(),
                    interiorMinX, interiorMinY, interiorMaxX, interiorMaxY,
                    false, false, innerRadius, rng, 4.0);
            if (pos == null) {
                pos = findPlacement(grid, spec.building.width(), spec.building.height(),
                        MIN_COORD, MIN_COORD, MAX_COORD, MAX_COORD,
                        false, false, innerRadius, rng, 4.0);
            }
            if (pos != null) {
                grid.place(pos[0], pos[1], spec.building.width(), spec.building.height());
                placed.add(new PlacedBuilding(spec.building, spec.level, pos[0], pos[1]));
            }
        }

        // Traps: mostly inside the wall ring, falling back to free cells anywhere on the map.
        List<TrapSpec> trapSpecs = new ArrayList<>();
        for (int id = TRAP_ID_BASE; id < TRAP_ID_BASE + 32; id++) {
            TrapData trap = data.trap(id);
            if (trap == null || EXCLUDED_TRAPS.contains(trap.name())) {
                continue;
            }
            int limit = data.buildingLimit(internalTH, trap.name());
            if (limit <= 0) {
                continue;
            }
            int maxLevel = trap.maxLevelForTownHall(displayedTH);
            if (maxLevel < 0) {
                continue;
            }
            for (int i = 0; i < limit; i++) {
                trapSpecs.add(new TrapSpec(trap, maxLevel));
            }
        }
        List<PlacedTrap> placedTraps = new ArrayList<>();
        for (TrapSpec spec : trapSpecs) {
            TrapData trap = spec.trap;
            int[] pos = findPlacement(grid, trap.width(), trap.height(),
                    interiorMinX, interiorMinY, interiorMaxX, interiorMaxY,
                    false, false, innerRadius, rng, 6.0);
            if (pos == null) {
                pos = findPlacement(grid, trap.width(), trap.height(),
                        MIN_COORD, MIN_COORD, MAX_COORD, MAX_COORD,
                        false, true, innerRadius, rng, 6.0);
            }
            if (pos == null) {
                pos = findPlacement(grid, trap.width(), trap.height(),
                        MIN_COORD, MIN_COORD, MAX_COORD, MAX_COORD,
                        false, false, innerRadius, rng, 6.0);
            }
            if (pos != null) {
                grid.place(pos[0], pos[1], trap.width(), trap.height());
                placedTraps.add(new PlacedTrap(trap, spec.level, pos[0], pos[1]));
            }
        }

        // Outer support buildings: resource collectors and army camps first so they end up
        // around the perimeter, away from the walled core.
        outer.sort(Comparator.comparingInt((Spec s) -> s.priority)
                .thenComparingInt(s -> s.building.globalId()));
        for (Spec spec : outer) {
            int[] pos = findPlacement(grid, spec.building.width(), spec.building.height(),
                    MIN_COORD, MIN_COORD, MAX_COORD, MAX_COORD,
                    true, true, innerRadius, rng, 6.0);
            if (pos == null) {
                pos = findPlacement(grid, spec.building.width(), spec.building.height(),
                        MIN_COORD, MIN_COORD, MAX_COORD, MAX_COORD,
                        true, false, innerRadius, rng, 6.0);
            }
            if (pos == null) {
                pos = findPlacement(grid, spec.building.width(), spec.building.height(),
                        MIN_COORD, MIN_COORD, MAX_COORD, MAX_COORD,
                        false, false, innerRadius, rng, 6.0);
            }
            if (pos != null) {
                grid.place(pos[0], pos[1], spec.building.width(), spec.building.height());
                placed.add(new PlacedBuilding(spec.building, spec.level, pos[0], pos[1]));
            }
        }

        // Append walls to the buildings list (they are building objects with dataId 1000010).
        for (PlacedWall wall : walls) {
            placed.add(new PlacedBuilding(wallData, wall.level, wall.x, wall.y));
        }

        int goldCapacity = 0;
        int elixirCapacity = 0;
        int darkCapacity = 0;
        for (PlacedBuilding building : placed) {
            goldCapacity += building.data.maxStoredGoldAt(building.level);
            elixirCapacity += building.data.maxStoredElixirAt(building.level);
            darkCapacity += building.data.maxStoredDarkElixirAt(building.level);
        }

        int gold = (int) Math.max(0, Math.round(goldCapacity * (0.35 + 0.55 * rng.nextDouble())));
        int elixir = (int) Math.max(0, Math.round(elixirCapacity * (0.35 + 0.55 * rng.nextDouble())));
        int darkElixir = darkCapacity > 0
                ? (int) Math.max(0, Math.round(darkCapacity * (0.25 + 0.55 * rng.nextDouble())))
                : 0;

        long userId = syntheticUserId(attackerUserId, rng);
        String name = ENEMY_NAMES[rng.nextInt(ENEMY_NAMES.length)];
        int avatarLevel = Math.max(1, displayedTH + rng.nextInt(Math.max(1, displayedTH * 2)));
        int experience = rng.nextInt(500);
        int gems = rng.nextInt(1500);
        int trophies = Math.max(0, attackerTrophies + rng.nextInt(121) - 60);
        Account account = new Account(
                userId,
                "bot-token-" + userId,
                name,
                "EN",
                internalTH,
                avatarLevel,
                experience,
                gems,
                gold,
                elixir,
                darkElixir,
                trophies,
                Account.TUTORIAL_STEPS_COMPLETED,
                true,
                false);

        String villageJson = encodeVillage(data, internalTH, avatarLevel, placed, placedTraps, rng);
        return new GeneratedBase(account, villageJson, internalTH,
                goldCapacity, elixirCapacity, darkCapacity);
    }

    private static long syntheticUserId(long attackerUserId, Random rng) {
        long id;
        do {
            id = 800_000_000L + rng.nextInt(100_000_000);
        } while (id == attackerUserId);
        return id;
    }

    private static String encodeVillage(GameData data, int internalTownHall, int avatarLevel,
                                        List<PlacedBuilding> buildings,
                                        List<PlacedTrap> traps,
                                        Random rng) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("exp_ver", 1);
        root.put("android_client", true);
        root.put("active_layout", 0);
        root.put("war_layout", 0);
        root.put("layout_state", com.ucs.server.util.Compat.listOf(0, 0, 0, 0, 0, 0));

        List<Object> buildingArray = new ArrayList<>(buildings.size());
        for (int i = 0; i < buildings.size(); i++) {
            PlacedBuilding placed = buildings.get(i);
            BuildingData placedData = placed.data;
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("data", placedData.globalId());
            obj.put("id", 500_000_000 + i);
            obj.put("lvl", placed.level);
            obj.put("x", placed.x);
            obj.put("y", placed.y);
            String produces = placedData.producesResource();
            if (produces != null && !produces.trim().isEmpty() && placed.level >= 0) {
                int rate = placedData.resourcePerHourAt(placed.level);
                int max = placedData.resourceMaxAt(placed.level);
                if (rate > 0 && max > 0) {
                    double cycle = max * 3600.0 / rate;
                    int resTime = (int) Math.max(0, Math.round(cycle * (0.15 + 0.85 * rng.nextDouble())));
                    obj.put("res_time", resTime);
                }
            }
            if (placedData.hasUnitStorage()) {
                obj.put("units", new ArrayList<>());
                obj.put("storage_type", (placedData.isSpellForge() || placedData.bunker()) ? 1 : 0);
            }
            if (placedData.hasUnitProduction()) {
                Map<String, Object> unitProd = new LinkedHashMap<>();
                unitProd.put("unit_type", placedData.isSpellForge() ? 1 : 0);
                obj.put("unit_prod", unitProd);
            }
            if (placedData.combat()) {
                obj.put("ammo", placedData.ammoCount());
                obj.put("attack_mode", false);
                obj.put("attack_mode_war", false);
                obj.put("attack_mode_draft", false);
                obj.put("aim_angle", 0);
                obj.put("aim_angle_war", 0);
            } else if (placedData.ammoCount() > 0) {
                obj.put("ammo", placedData.ammoCount());
            }
            buildingArray.add(obj);
        }
        root.put("buildings", buildingArray);
        root.put("obstacles", new ArrayList<>());

        List<Object> trapArray = new ArrayList<>(traps.size());
        for (int i = 0; i < traps.size(); i++) {
            PlacedTrap placed = traps.get(i);
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("data", placed.trap.globalId());
            obj.put("id", 504_000_000 + i);
            obj.put("lvl", placed.level);
            obj.put("x", placed.x);
            obj.put("y", placed.y);
            trapArray.add(obj);
        }
        root.put("traps", trapArray);
        root.put("decos", new ArrayList<>());

        Map<String, Object> respawnVars = new LinkedHashMap<>();
        respawnVars.put("secondsFromLastRespawn", 120 + rng.nextInt(240));
        respawnVars.put("respawnSeed", rng.nextInt());
        respawnVars.put("obstacleClearCounter", 0);
        respawnVars.put("time_to_gembox_drop", 150_000 + rng.nextInt(300_000));
        respawnVars.put("time_in_gembox_period", 180_000 + rng.nextInt(100_000));
        respawnVars.put("time_to_special_drop", 150_000 + rng.nextInt(300_000));
        respawnVars.put("time_to_special_period", 90_000 + rng.nextInt(60_000));
        root.put("respawnVars", respawnVars);

        root.put("cooldowns", new ArrayList<>());
        // Same semantics as the native client and Village.toJson: CSV row indexed shop limits
        // (Town Hall building limits, trap limits and unlocked decoration MaxCounts).
        root.put("newShopBuildings", intsToList(data.shopBuildingLimits(
                internalTownHall, SHOP_BUILDING_SLOTS)));
        root.put("newShopTraps", intsToList(data.shopTrapLimits(
                internalTownHall, SHOP_TRAP_SLOTS)));
        root.put("newShopDecos", intsToList(data.shopDecoCounts(
                avatarLevel, SHOP_DECO_SLOTS)));
        root.put("troop_req_msg", null);
        root.put("last_league_rank", 0);
        root.put("last_league_shuffle", 1);
        root.put("last_season_seen", 1);
        root.put("last_news_seen", 999);
        root.put("edit_mode_shown", true);
        root.put("war_tutorials_seen", 1);
        root.put("war_base", true);
        root.put("help_opened", true);
        root.put("bool_layout_edit_shown_erase", false);
        return Json.stringify(root);
    }

    private static List<Object> intsToList(int[] values) {
        List<Object> list = new ArrayList<>(values.length);
        for (int value : values) {
            list.add(value);
        }
        return list;
    }

    private static void collectWallCells(Grid grid, List<PlacedWall> walls, int wallLimit,
                                         int innerRadius, int level) {
        int remaining = wallLimit;
        // Additional wall layers use adjacent rings (radius + 1): this forms a compact wall
        // band around the core and leaves the outer perimeter (at least 5 cells wide) free
        // for 5x5 Army Camps, collectors and storages.
        for (int radius = innerRadius; radius <= 18 && remaining > 0; radius++) {
            List<int[]> ring = ringCells(radius);
            if (ring.isEmpty()) {
                break;
            }
            if (remaining >= ring.size()) {
                for (int[] cell : ring) {
                    if (grid.isFree(cell[0], cell[1], 1, 1)) {
                        grid.place(cell[0], cell[1], 1, 1);
                        walls.add(new PlacedWall(cell[0], cell[1], level));
                        remaining--;
                    }
                }
            } else {
                int take = remaining;
                for (int k = 0; k < take; k++) {
                    int index = (int) ((long) k * ring.size() / take);
                    int[] cell = ring.get(index);
                    if (grid.isFree(cell[0], cell[1], 1, 1)) {
                        grid.place(cell[0], cell[1], 1, 1);
                        walls.add(new PlacedWall(cell[0], cell[1], level));
                        remaining--;
                    }
                }
            }
        }
    }

    private static List<int[]> ringCells(int radius) {
        List<int[]> cells = new ArrayList<>();
        int left = CENTER_X - radius;
        int right = CENTER_X + radius;
        int top = CENTER_Y - radius;
        int bottom = CENTER_Y + radius;
        for (int x = left; x <= right; x++) {
            addIfValid(cells, x, top);
        }
        for (int y = top + 1; y <= bottom; y++) {
            addIfValid(cells, right, y);
        }
        for (int x = right - 1; x >= left; x--) {
            addIfValid(cells, x, bottom);
        }
        for (int y = bottom - 1; y > top; y--) {
            addIfValid(cells, left, y);
        }
        return cells;
    }

    private static void addIfValid(List<int[]> cells, int x, int y) {
        if (x >= MIN_COORD && x <= MAX_COORD && y >= MIN_COORD && y <= MAX_COORD) {
            cells.add(new int[] {x, y});
        }
    }

    private static int[] findPlacement(Grid grid, int width, int height,
                                       int minX, int minY, int maxX, int maxY,
                                       boolean farthest, boolean outsideInnerRing,
                                       int innerRadius, Random rng, double jitter) {
        int lastX = maxX - width + 1;
        int lastY = maxY - height + 1;
        if (lastX < minX || lastY < minY) {
            return null;
        }
        int bestX = -1;
        int bestY = -1;
        double bestScore = farthest ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        for (int x = minX; x <= lastX; x++) {
            for (int y = minY; y <= lastY; y++) {
                if (!grid.isFree(x, y, width, height)) {
                    continue;
                }
                if (outsideInnerRing && touchesInnerRing(x, y, width, height, innerRadius)) {
                    continue;
                }
                double cx = x + (width - 1) / 2.0;
                double cy = y + (height - 1) / 2.0;
                double dx = cx - GRID_CENTER_X;
                double dy = cy - GRID_CENTER_Y;
                double score = dx * dx + dy * dy + rng.nextDouble() * jitter;
                if (farthest ? score > bestScore : score < bestScore) {
                    bestScore = score;
                    bestX = x;
                    bestY = y;
                }
            }
        }
        return bestX < 0 ? null : new int[] {bestX, bestY};
    }

    private static boolean touchesInnerRing(int x, int y, int width, int height, int innerRadius) {
        for (int dx = 0; dx < width; dx++) {
            for (int dy = 0; dy < height; dy++) {
                int cellX = x + dx;
                int cellY = y + dy;
                int distance = Math.max(Math.abs(cellX - CENTER_X), Math.abs(cellY - CENTER_Y));
                if (distance <= innerRadius) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int corePriority(String name) {
        return switch (name) {
            case "Ancient Artillery" -> 0;
            case "Dark Tower" -> 1;
            case "Bow" -> 2;
            case "Wizard Tower" -> 3;
            case "Air Defense" -> 4;
            case "Mortar" -> 5;
            case "Bomb Tower" -> 6;
            case "Tesla Tower" -> 7;
            case "Air Blaster" -> 8;
            case "Cannon" -> 9;
            case "Archer Tower" -> 10;
            case "Hero Altar Grand Warden" -> 11;
            case "Alliance Castle" -> 12;
            case "Hero Altar Barbarian King" -> 13;
            case "Hero Altar Archer Queen" -> 14;
            default -> 15;
        };
    }

    private static int outerPriority(BuildingData building) {
        String name = building.name();
        String produces = building.producesResource();
        if ((produces != null && !produces.trim().isEmpty()) || "Troop Housing".equals(name)) {
            return 0; // collectors and army camps go around the perimeter
        }
        if (name.contains("Storage")) {
            return 1;
        }
        if (name.contains("Barrack") || name.contains("Laboratory")
                || name.contains("Spell")) {
            return 2;
        }
        return 3;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private record Spec(BuildingData building, int level, boolean core, int priority) {
    }

    private record TrapSpec(TrapData trap, int level) {
    }

    private record PlacedBuilding(BuildingData data, int level, int x, int y) {
    }

    private record PlacedTrap(TrapData trap, int level, int x, int y) {
    }

    private record PlacedWall(int x, int y, int level) {
    }

    private static final class Grid {
        private final boolean[][] occupied = new boolean[GRID_SIZE][GRID_SIZE];

        boolean isFree(int x, int y, int width, int height) {
            if (x < MIN_COORD || y < MIN_COORD || width <= 0 || height <= 0
                    || x + width - 1 > MAX_COORD || y + height - 1 > MAX_COORD) {
                return false;
            }
            for (int dx = 0; dx < width; dx++) {
                for (int dy = 0; dy < height; dy++) {
                    if (occupied[x + dx][y + dy]) {
                        return false;
                    }
                }
            }
            return true;
        }

        void place(int x, int y, int width, int height) {
            for (int dx = 0; dx < width; dx++) {
                for (int dy = 0; dy < height; dy++) {
                    occupied[x + dx][y + dy] = true;
                }
            }
        }
    }
}
