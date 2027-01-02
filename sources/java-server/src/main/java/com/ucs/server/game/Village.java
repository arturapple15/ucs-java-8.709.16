package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.BuildingData;
import com.ucs.server.data.GameData.DecoData;
import com.ucs.server.data.GameData.HeroData;
import com.ucs.server.data.GameData.ObstacleData;
import com.ucs.server.data.GameData.ResourceData;
import com.ucs.server.data.GameData.TrapData;
import com.ucs.server.data.GameData.UnitData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Mutable village model built from (and serialized back to) the JSON stored in
 * {@code ClientHome.Village}. It ports the Phase-2 commands and their supporting ObjectManager
 * logic from {@code Logic/Manager/GameObjectManager.cs}, {@code Building.cs},
 * {@code ConstructionItem.cs}, {@code Obstacle.cs} and {@code Manager/WorkerManager.cs}.
 */
public final class Village {

    private static final Logger LOG = LoggerFactory.getLogger(Village.class);

    public record Move(int x, int y, int objectId) {
    }

    private final Map<String, Object> root;
    private final GameData data;
    private final PlayerState player;
    private final LongSupplier clock;
    private final WorkerManager workers = new WorkerManager();

    private final List<Building> buildings = new ArrayList<>();
    private final List<Obstacle> obstacles = new ArrayList<>();
    private final List<Trap> traps = new ArrayList<>();
    private final List<Deco> decos = new ArrayList<>();

    private long lastTickSaved;
    private int obstacleClearCount;
    private int activeLayout;

    private Village(Map<String, Object> root, GameData data, PlayerState player, LongSupplier clock,
                    long savedLastTickSeconds) {
        this.root = Objects.requireNonNull(root, "root");
        this.data = Objects.requireNonNull(data, "data");
        this.player = Objects.requireNonNull(player, "player");
        this.clock = Objects.requireNonNull(clock, "clock");
        long nowSeconds = clock.getAsLong();
        // Saved relative timers (const_t, unit_prod.t, hero_upg.t, clear_t, boost_t, res_time)
        // were written relative to the previous save timestamp. Anchor them to that timestamp
        // (fallback = now when missing/corrupt/future) so the next tick() advances by the full
        // offline duration instead of resetting timers to the current time.
        this.lastTickSaved = savedLastTickSeconds > 0L && savedLastTickSeconds <= nowSeconds
                ? savedLastTickSeconds : nowSeconds;
        this.activeLayout = Math.max(0, Math.min(5, Json.getInt(root, "active_layout", 0)));

        loadBuildings();
        loadObstacles();
        loadTraps();
        loadDecos();
        syncHeroesFromAltars();
        for (Building building : buildings) {
            building.ensureActiveLayout(activeLayout);
        }
        for (Obstacle obstacle : obstacles) {
            obstacle.ensureActiveLayout(activeLayout);
        }
        for (Trap trap : traps) {
            trap.ensureActiveLayout(activeLayout);
        }
        for (Deco deco : decos) {
            deco.ensureActiveLayout(activeLayout);
        }

        Map<String, Object> respawnVars = Json.getObject(root, "respawnVars");
        this.obstacleClearCount = Json.getInt(respawnVars, "obstacleClearCounter", 0);

        // As in ConstructionItem.Load -> SetUpgradeLevel, the Town Hall building defines the
        // avatar's stored townHallLevel (zero-based upgrade level: TH11 is lvl 10).
        for (Building building : buildings) {
            if (building.data().isTownHall() && building.level() >= 0) {
                player.setTownHallLevel(building.level());
                break;
            }
        }
        player.clearDirty();
    }

    public static Village fromJson(Map<String, Object> root, GameData data, PlayerState player,
                                   LongSupplier clock) {
        return new Village(root, data, player, clock, clock.getAsLong());
    }

    public static Village fromJson(Map<String, Object> root, GameData data, PlayerState player,
                                   LongSupplier clock, long savedLastTickSeconds) {
        return new Village(root, data, player, clock, savedLastTickSeconds);
    }

    public static Village fromJson(String json, GameData data, PlayerState player, LongSupplier clock) {
        return new Village(Json.parseObject(json), data, player, clock, clock.getAsLong());
    }

    private void loadBuildings() {
        List<Object> array = Json.getArray(root, "buildings");
        if (array == null) {
            return;
        }
        int index = 0;
        for (Object element : array) {
            Map<String, Object> map = Json.asObject(element);
            int defaultId = 500_000_000 + index++;
            if (map == null) {
                continue;
            }
            BuildingData buildingData = data.building(Json.getInt(map, "data", 0));
            if (buildingData == null) {
                continue;
            }
            ResourceData production = null;
            String produces = buildingData.producesResource();
            if (produces != null && !produces.trim().isEmpty()) {
                production = data.resourceByName(produces.trim());
            }
            Building building = new Building(buildingData, map, defaultId, production, lastTickSaved);
            buildings.add(building);
            if (building.productionQueue() != null && building.productionQueue().hasTimer()
                    && building.isBoostActiveAt(lastTickSaved)) {
                building.productionQueue().setTimerBoostMultiplier(building.boostMultiplier(data));
            }
            if (buildingData.isWorkerBuilding()) {
                workers.increaseWorkerCount();
            }
        }
        for (Building building : buildings) {
            building.allocateOnLoad(workers);
        }
    }

    /** Ensures every completed hero altar has avatar hero slots (fallback for older saves). */
    private void syncHeroesFromAltars() {
        for (Building building : buildings) {
            if (!building.isHeroAltar() || building.level() < 0 || building.isConstructing()) {
                continue;
            }
            int heroId = building.heroId();
            if (heroId <= 0) {
                continue;
            }
            boolean hadHero = player.hasHero(heroId);
            player.ensureHero(heroId);
            if (!hadHero) {
                player.restoreHeroFullHealth(heroId);
            }
            // C# has no persisted sleeping flag on the altar and ToggleHeroSleep is a no-op:
            // always deliver the hero active (state 3) with full/ready health (0).
            player.setHeroState(heroId, PlayerState.HERO_STATE_READY);
            player.restoreHeroFullHealth(heroId);
            building.setHeroSleeping(false);
            building.setHeroHealthValue(player.heroHealthValue(heroId));
        }
    }

    private void loadObstacles() {
        List<Object> array = Json.getArray(root, "obstacles");
        if (array == null) {
            return;
        }
        int index = 0;
        for (Object element : array) {
            Map<String, Object> map = Json.asObject(element);
            int defaultId = 503_000_000 + index++;
            if (map == null) {
                continue;
            }
            ObstacleData obstacleData = data.obstacle(Json.getInt(map, "data", 0));
            if (obstacleData == null) {
                continue;
            }
            Obstacle obstacle = new Obstacle(obstacleData, map, defaultId, lastTickSaved);
            obstacles.add(obstacle);
            obstacle.allocateOnLoad(workers);
        }
    }

    private void loadTraps() {
        List<Object> array = Json.getArray(root, "traps");
        if (array == null) {
            return;
        }
        int index = 0;
        for (Object element : array) {
            Map<String, Object> map = Json.asObject(element);
            int defaultId = 504_000_000 + index++;
            if (map == null) {
                continue;
            }
            TrapData trapData = data.trap(Json.getInt(map, "data", 0));
            if (trapData == null) {
                continue;
            }
            Trap trap = new Trap(trapData, map, defaultId, lastTickSaved);
            traps.add(trap);
            trap.allocateOnLoad(workers);
        }
    }

    private void loadDecos() {
        List<Object> array = Json.getArray(root, "decos");
        if (array == null) {
            return;
        }
        int index = 0;
        for (Object element : array) {
            Map<String, Object> map = Json.asObject(element);
            int defaultId = 506_000_000 + index++;
            if (map == null) {
                continue;
            }
            DecoData decoData = data.deco(Json.getInt(map, "data", 0));
            if (decoData == null) {
                continue;
            }
            decos.add(new Deco(decoData, map, defaultId));
        }
    }

    public PlayerState player() {
        return player;
    }

    public long lastTickSaved() {
        return lastTickSaved;
    }

    public List<Building> buildings() {
        return buildings;
    }

    public List<Obstacle> obstacles() {
        return obstacles;
    }

    public List<Trap> traps() {
        return traps;
    }

    public List<Deco> decos() {
        return decos;
    }

    public int activeLayout() {
        return activeLayout;
    }

    public record ResourceCaps(int gold, int elixir, int darkElixir,
                               int warGold, int warElixir, int warDarkElixir,
                               int castleLevel, int castleCapacity, int castleUsed) {
    }

    /** Resource capacities derived from completed storage buildings, Town Hall and Clan Castle. */
    public ResourceCaps resourceCaps() {
        int gold = 0;
        int elixir = 0;
        int dark = 0;
        int warGold = 0;
        int warElixir = 0;
        int warDark = 0;
        int castleLevel = 0;
        int castleCapacity = 0;
        for (Building building : buildings) {
            if (building.level() < 0) {
                continue;
            }
            BuildingData buildingData = building.data();
            gold += buildingData.maxStoredGoldAt(building.level());
            elixir += buildingData.maxStoredElixirAt(building.level());
            dark += buildingData.maxStoredDarkElixirAt(building.level());
            warGold += buildingData.maxStoredWarGoldAt(building.level());
            warElixir += buildingData.maxStoredWarElixirAt(building.level());
            warDark += buildingData.maxStoredWarDarkElixirAt(building.level());
            if (buildingData.globalId() == 1_000_014) {
                castleLevel = building.level();
                castleCapacity = buildingData.housingSpaceAt(building.level());
            }
        }
        int castleUsed = player.allianceHousingUsed(data);
        return new ResourceCaps(gold, elixir, dark, warGold, warElixir, warDark,
                castleLevel, castleCapacity, castleUsed);
    }

    public boolean hasFreeWorkers() {
        return workers.freeWorkers() > 0;
    }

    public int freeWorkers() {
        return workers.freeWorkers();
    }

    public int workerCount() {
        return workers.workerCount();
    }

    public int allocatedWorkers() {
        return workers.allocatedCount();
    }

    public int obstacleClearCount() {
        return obstacleClearCount;
    }

    /**
     * Port of {@code Level.Tick()}: updates {@code LastTickSaved} and advances all timers.
     */
    public boolean tick() {
        long now = clock.getAsLong();
        lastTickSaved = now;
        boolean changed = false;
        for (Building building : buildings) {
            if (building.tick(now, player, workers, data)) {
                changed = true;
            }
        }
        List<Obstacle> finishedObstacles = new ArrayList<>();
        for (Obstacle obstacle : obstacles) {
            if (obstacle.tick(now)) {
                finishedObstacles.add(obstacle);
            }
        }
        for (Obstacle obstacle : finishedObstacles) {
            completeObstacle(obstacle);
            changed = true;
        }
        for (Trap trap : traps) {
            if (trap.tick(now, player, workers, data)) {
                changed = true;
            }
        }
        if (tickProduction(now)) {
            changed = true;
        }
        return changed;
    }

    // ---------------------------------------------------------------------
    // Barracks / Spell Factory production
    // ---------------------------------------------------------------------

    public int maxTroopHousing() {
        int total = 0;
        for (Building building : buildings) {
            BuildingData buildingData = building.data();
            if (building.level() < 0 || buildingData.isSpellForge() || buildingData.bunker()
                    || !buildingData.hasUnitStorage()) {
                continue;
            }
            total += Math.max(0, buildingData.housingSpaceAt(building.level()));
        }
        return total;
    }

    public int maxSpellHousing() {
        int total = 0;
        for (Building building : buildings) {
            BuildingData buildingData = building.data();
            if (building.level() < 0 || !buildingData.isSpellForge()
                    || !buildingData.hasUnitStorage()) {
                continue;
            }
            total += Math.max(0, buildingData.housingSpaceAt(building.level()));
        }
        return total;
    }

    public int usedTroopHousing() {
        int used = 0;
        for (Map.Entry<Integer, Integer> entry : player.units().entrySet()) {
            UnitData unit = data.unit(entry.getKey());
            if (unit != null) {
                used += entry.getValue() * unit.housingSpace();
            }
        }
        for (Building building : buildings) {
            ProductionQueue queue = building.productionQueue();
            if (queue == null || queue.isSpellForge()) {
                continue;
            }
            for (ProductionQueue.Slot slot : queue.slots()) {
                UnitData unit = data.unit(slot.unitId());
                if (unit != null) {
                    used += slot.count() * unit.housingSpace();
                }
            }
        }
        return used;
    }

    public int usedSpellHousing() {
        int used = 0;
        for (Map.Entry<Integer, Integer> entry : player.spells().entrySet()) {
            UnitData unit = data.unit(entry.getKey());
            if (unit != null) {
                used += entry.getValue() * unit.housingSpace();
            }
        }
        for (Building building : buildings) {
            ProductionQueue queue = building.productionQueue();
            if (queue == null || !queue.isSpellForge()) {
                continue;
            }
            for (ProductionQueue.Slot slot : queue.slots()) {
                UnitData unit = data.unit(slot.unitId());
                if (unit != null) {
                    used += slot.count() * unit.housingSpace();
                }
            }
        }
        return used;
    }

    /** Command 508: queue troops or spells in any of the 4 production building types. */
    public boolean trainUnit(int buildingId, int unitType, int count) {
        if (count <= 0) {
            return false;
        }
        UnitData unit = data.unit(unitType);
        if (unit == null) {
            return false;
        }
        if (isSeasonalUnitDisabled(unit, lastTickSaved)) {
            return false;
        }
        Building building = findProductionBuilding(buildingId, unit);
        if (building == null) {
            return false;
        }
        // C# TrainUnitCommand (minorversion >= 551) calls AddUnitToProductionQueue(cd, true),
        // which bypasses the per-building/army capacity check and queues every requested unit.
        // ProductionCompleted still waits for army housing space when finishing them.
        int unitLevel = unit.spell() ? player.spellUpgradeLevel(unitType)
                : player.unitUpgradeLevel(unitType);
        long totalCost = (long) unit.trainingCostAt(unitLevel) * count;
        ResourceData resource = data.resourceByName(unit.trainingResource());
        if (totalCost > Integer.MAX_VALUE || (resource == null && totalCost != 0)) {
            return false;
        }
        if (resource != null && !player.hasEnoughResources(resource, (int) totalCost)) {
            return false;
        }
        if (resource != null) {
            player.setResourceCount(resource, player.resourceCount(resource) - (int) totalCost);
        }
        ProductionQueue queue = building.productionQueue();
        boolean wasEmpty = queue.isEmpty();
        queue.addUnits(unitType, count);
        if (wasEmpty || !queue.hasTimer()) {
            startProductionTimer(building, queue, lastTickSaved, true);
        }
        player.markDirty();
        LOG.info("508 TrainUnit applied: userId={}, requestedBuildingId={}, buildingId={}, buildingData={}, "
                        + "unitType={}, count={}, cost={}, resource={}, slots={}, timerEnd={}",
                player.account().userId(), buildingId, building.id(), building.data().globalId(),
                unitType, count, totalCost, resource == null ? "none" : resource.name(),
                queueSlots(queue), queue.hasTimer() ? queue.trainingEnd() : -1);
        return true;
    }

    private static String queueSlots(ProductionQueue queue) {
        StringBuilder result = new StringBuilder("[");
        for (ProductionQueue.Slot slot : queue.slots()) {
            if (result.length() > 1) {
                result.append(", ");
            }
            result.append(slot.unitId()).append('x').append(slot.count());
        }
        return result.append(']').toString();
    }

    /**
     * Command 509: cancel queued units/spells and refund their training cost.
     *
     * <p>C# {@code CancelUnitProductionCommand} refunds {@code TrainingCost(unitLevel) * Count}
     * for the cancelled units (full cost even for a partially trained first unit). We remove
     * only actual units from the selected building/queue and clip the refund to storage capacity
     * so a full storage can never make the server exceed what the client holds.</p>
     */
    public boolean cancelUnitProduction(int buildingId, int unitType, int count, int preferredSlot) {
        if (count <= 0) {
            return false;
        }
        UnitData unit = data.unit(unitType);
        if (unit == null) {
            return false;
        }
        int expectedBuildingDataId = productionBuildingDataId(unit);
        List<Building> candidates = new ArrayList<>();
        if (buildingId != 0) {
            Building building = findBuilding(buildingId);
            if (building != null && building.productionQueue() != null
                    && building.productionQueue().isSpellForge() == unit.spell()) {
                candidates.add(building);
            }
        } else {
            for (Building building : buildings) {
                ProductionQueue queue = building.productionQueue();
                if (queue != null && queue.isSpellForge() == unit.spell()
                        && building.data().globalId() == expectedBuildingDataId) {
                    candidates.add(building);
                }
            }
        }

        int remaining = count;
        int removedTotal = 0;
        long refund = 0;
        for (Building building : candidates) {
            if (remaining <= 0) {
                break;
            }
            ProductionQueue queue = building.productionQueue();
            if (queue == null || queue.isEmpty()) {
                continue;
            }
            ProductionQueue.Slot firstBefore = queue.slots().get(0);
            int removed = queue.removeUnits(unitType, remaining, preferredSlot);
            if (removed <= 0) {
                continue;
            }
            removedTotal += removed;
            remaining -= removed;
            int unitLevel = unit.spell() ? player.spellUpgradeLevel(unitType)
                    : player.unitUpgradeLevel(unitType);
            refund += (long) removed * unit.trainingCostAt(unitLevel);
            if (queue.isEmpty()) {
                queue.clearTimer();
            } else if (queue.slots().get(0) != firstBefore) {
                // The unit currently in training was cancelled; start the next one now.
                startProductionTimer(building, queue, lastTickSaved, false);
            } else if (!queue.hasTimer()) {
                startProductionTimer(building, queue, lastTickSaved, false);
            }
        }
        if (removedTotal == 0) {
            return false;
        }
        ResourceData resource = data.resourceByName(unit.trainingResource());
        if (resource != null && refund > 0) {
            int refundAmount = (int) Math.min(Integer.MAX_VALUE, refund);
            int added = player.addResourceClipped(resource, refundAmount);
            if (added < refundAmount) {
                LOG.warn("509 CancelUnitProduction refund clipped: userId={}, unitType={}, "
                                + "removed={}, requestedRefund={}, credited={}, {} at cap={}",
                        player.account().userId(), unitType, removedTotal, refundAmount, added,
                        resource.name(), player.resourceCap(resource));
            }
        }
        LOG.info("509 CancelUnitProduction: userId={}, buildingId={}, unitType={}, count={}, "
                        + "slotId={}, removed={}, refund={}",
                player.account().userId(), buildingId, unitType, count, preferredSlot,
                removedTotal, refund);
        player.markDirty();
        return true;
    }

    private boolean isSeasonalUnitDisabled(UnitData unit, long nowSeconds) {
        if (unit.globalId() != 4_000_030 && unit.globalId() != 26_000_004) {
            return false;
        }
        int month = java.time.Instant.ofEpochSecond(nowSeconds)
                .atZone(java.time.ZoneOffset.UTC).getMonthValue();
        return month != 12 && month != 1;
    }

    private static int productionBuildingDataId(UnitData unit) {
        boolean dark = "DarkElixir".equalsIgnoreCase(unit.trainingResource());
        if (unit.spell()) {
            return dark ? 1_000_029 : 1_000_020; // Mini Spell Factory / Spell Forge
        }
        return dark ? 1_000_026 : 1_000_006; // Dark Elixir Barrack / Barrack
    }

    private Building findProductionBuilding(int buildingId, UnitData unit) {
        int targetDataId = productionBuildingDataId(unit);
        if (buildingId != 0) {
            Building building = findBuilding(buildingId);
            if (building == null || building.productionQueue() == null) {
                return null;
            }
            if (building.productionQueue().isSpellForge() != unit.spell()) {
                return null;
            }
            return building;
        }

        Building preferred = null;
        for (Building building : buildings) {
            ProductionQueue queue = building.productionQueue();
            if (queue == null || queue.isSpellForge() != unit.spell()
                    || building.data().globalId() != targetDataId) {
                continue;
            }
            if (queue.hasTimer() || !queue.isEmpty()) {
                return building;
            }
            if (building.isConstructing()) {
                continue;
            }
            if (preferred == null) {
                preferred = building;
            }
        }
        return preferred;
    }

    /** Training time of one unit in the queue of {@code building} at {@code atTime}. */
    private int effectiveTrainingSeconds(UnitData unit, Building building, long atTime) {
        int unitLevel = unit.spell() ? player.spellUpgradeLevel(unit.globalId())
                : player.unitUpgradeLevel(unit.globalId());
        int seconds = unit.trainingTimeAt(unitLevel);
        if (unit.spell()) {
            int factories = countMatchingFactories(unit);
            seconds = seconds / Math.max(1, factories);
        } else {
            int barracks = countMatchingBarracks(unit);
            seconds = seconds / Math.max(1, barracks);
        }
        if (building != null && building.isBoostActiveAt(atTime)) {
            int multiplier = building.boostMultiplier(data);
            if (multiplier > 1) {
                seconds = seconds / multiplier;
            }
        }
        return Math.max(0, seconds);
    }

    private int countMatchingBarracks(UnitData unit) {
        int targetDataId = productionBuildingDataId(unit);
        int count = 0;
        for (Building building : buildings) {
            if (building.data().globalId() != targetDataId || building.isConstructing()) {
                continue;
            }
            if (building.level() + 1 >= unit.productionHouseLevel()) {
                count++;
            }
        }
        return Math.max(1, count);
    }

    private int countMatchingFactories(UnitData unit) {
        int targetDataId = productionBuildingDataId(unit);
        int count = 0;
        for (Building building : buildings) {
            if (building.data().globalId() != targetDataId || building.isConstructing()) {
                continue;
            }
            if (building.level() + 1 >= unit.productionHouseLevel()) {
                count++;
            }
        }
        return Math.max(1, count);
    }

    private void startProductionTimer(Building building, ProductionQueue queue, long nowSeconds, boolean firstUnit) {
        if (queue.isEmpty()) {
            queue.clearTimer();
            return;
        }
        UnitData unit = data.unit(queue.slots().get(0).unitId());
        if (unit == null) {
            queue.clearTimer();
            return;
        }
        int seconds = effectiveTrainingSeconds(unit, building, nowSeconds);
        if (firstUnit) {
            // C# AddUnitToProductionQueue starts the first timer with trainingTime - 1.
            seconds = Math.max(0, seconds - 1);
        }
        int boostMultiplier = building.isBoostActiveAt(nowSeconds)
                ? building.boostMultiplier(data) : 1;
        queue.startTimer(Building.saturatingAdd(nowSeconds, seconds), boostMultiplier);
    }

    /**
     * Converts an active boosted production timer when the boost expires (or when a loaded
     * building has a boost active but an unadjusted timer). Work already done at boosted speed
     * stays done; the remaining real time switches to normal (or boosted) speed.
     */
    private void settleProductionBoost(Building building, long nowSeconds) {
        ProductionQueue queue = building.productionQueue();
        if (queue == null || !queue.hasTimer()) {
            return;
        }
        int timerMultiplier = queue.timerBoostMultiplier();
        int activeMultiplier = building.isBoostActiveAt(nowSeconds)
                ? building.boostMultiplier(data) : 1;
        if (timerMultiplier > 1 && nowSeconds > building.boostEndSeconds()) {
            long end = queue.trainingEnd();
            long boostEnd = building.boostEndSeconds();
            if (end > boostEnd) {
                long remainingAtExpiry = end - boostEnd;
                long work = remainingAtExpiry * timerMultiplier;
                queue.startTimer(Building.saturatingAdd(boostEnd, work), 1);
            } else {
                queue.setTimerBoostMultiplier(1);
            }
        } else if (timerMultiplier > 1 && activeMultiplier != timerMultiplier) {
            long remaining = Math.max(0L, queue.trainingEnd() - nowSeconds);
            long work = remaining * timerMultiplier;
            long newRemaining = activeMultiplier > 1
                    ? (work + activeMultiplier - 1) / activeMultiplier : work;
            queue.startTimer(Building.saturatingAdd(nowSeconds, newRemaining), activeMultiplier);
        } else if (timerMultiplier == 1 && activeMultiplier > 1) {
            long remaining = Math.max(0L, queue.trainingEnd() - nowSeconds);
            long accelerated = (remaining + activeMultiplier - 1) / activeMultiplier;
            queue.startTimer(Building.saturatingAdd(nowSeconds, accelerated), activeMultiplier);
        }
    }

    private boolean tickProduction(long nowSeconds) {
        boolean changed = false;
        for (Building building : buildings) {
            ProductionQueue queue = building.productionQueue();
            if (queue == null || queue.isEmpty()) {
                continue;
            }
            settleProductionBoost(building, nowSeconds);
            if (!queue.hasTimer()) {
                startProductionTimer(building, queue, nowSeconds, false);
            }
            while (!queue.isEmpty() && queue.hasTimer() && queue.trainingEnd() <= nowSeconds) {
                ProductionQueue.Slot first = queue.slots().get(0);
                UnitData unit = data.unit(first.unitId());
                if (unit == null) {
                    queue.clearTimer();
                    break;
                }
                int existingUsed;
                int capacity;
                if (unit.spell()) {
                    existingUsed = existingSpellHousingOnly();
                    capacity = maxSpellHousing();
                } else {
                    existingUsed = existingTroopHousingOnly();
                    capacity = maxTroopHousing();
                }
                if (existingUsed + unit.housingSpace() > capacity) {
                    // Waiting for space: keep the expired timer so the next tick retries.
                    break;
                }
                if (unit.spell()) {
                    player.addSpell(unit.globalId(), 1);
                } else {
                    player.addTroop(unit.globalId(), 1);
                }
                long previousEnd = queue.trainingEnd();
                if (first.count() <= 1) {
                    queue.slots().remove(0);
                } else {
                    first.setCount(first.count() - 1);
                }
                if (queue.isEmpty()) {
                    queue.clearTimer();
                } else {
                    UnitData next = data.unit(queue.slots().get(0).unitId());
                    if (next == null) {
                        queue.clearTimer();
                    } else {
                        int duration = effectiveTrainingSeconds(next, building, previousEnd);
                        int boostMultiplier = building.isBoostActiveAt(previousEnd)
                                ? building.boostMultiplier(data) : 1;
                        queue.startTimer(Building.saturatingAdd(previousEnd, duration), boostMultiplier);
                        settleProductionBoost(building, nowSeconds);
                    }
                }
                player.markDirty();
                changed = true;
            }
        }
        return changed;
    }

    private int existingTroopHousingOnly() {
        int used = 0;
        for (Map.Entry<Integer, Integer> entry : player.units().entrySet()) {
            UnitData unit = data.unit(entry.getKey());
            if (unit != null) {
                used += entry.getValue() * unit.housingSpace();
            }
        }
        return used;
    }

    private int existingSpellHousingOnly() {
        int used = 0;
        for (Map.Entry<Integer, Integer> entry : player.spells().entrySet()) {
            UnitData unit = data.unit(entry.getKey());
            if (unit != null) {
                used += entry.getValue() * unit.housingSpace();
            }
        }
        return used;
    }

    private static List<Object> repeatedInts(int count, int value) {
        List<Object> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(value);
        }
        return list;
    }

    public String toJson() {
        return serializeLayout(activeLayout);
    }

    /** Serializes the village as seen in a specific layout slot (friendly challenge layout). */
    public String toJsonForLayout(int layout) {
        int requested = Math.max(0, Math.min(5, layout));
        if (requested == activeLayout) {
            return serializeLayout(activeLayout);
        }
        String json = serializeLayout(requested);
        for (Building building : buildings) {
            building.applyLayoutForSave(activeLayout);
        }
        for (Obstacle obstacle : obstacles) {
            obstacle.applyLayoutForSave(activeLayout);
        }
        for (Trap trap : traps) {
            trap.applyLayoutForSave(activeLayout);
        }
        for (Deco deco : decos) {
            deco.applyLayoutForSave(activeLayout);
        }
        return json;
    }

    private String serializeLayout(int layout) {
        // Field set mirrors C# GameObjectManager.Save (SaveToJSONforPlayer): the native client
        // reads these shop/news/tutorial flags when the tutorial advances after a battle, so
        // omitting them (as the raw starting_home template does) breaks the tutorial UI.
        root.put("exp_ver", 1);
        root.put("android_client", player.androidClient());
        root.put("active_layout", layout);
        root.put("war_layout", layout);
        root.put("layout_state", new ArrayList<>(com.ucs.server.util.Compat.listOf(0, 0, 0, 0, 0, 0)));
        List<Object> buildingArray = new ArrayList<>(buildings.size());
        for (Building building : buildings) {
            if (building.isConstructing() && lastTickSaved >= building.constructionEnd()) {
                building.finishConstruction(lastTickSaved, player, workers, data);
            }
            building.applyLayoutForSave(layout);
            buildingArray.add(building.toJsonMap(lastTickSaved, data));
        }
        root.put("buildings", buildingArray);

        List<Object> obstacleArray = new ArrayList<>(obstacles.size());
        for (Obstacle obstacle : obstacles) {
            obstacle.applyLayoutForSave(layout);
            obstacleArray.add(obstacle.toJsonMap(lastTickSaved));
        }
        root.put("obstacles", obstacleArray);

        List<Object> trapArray = new ArrayList<>(traps.size());
        for (Trap trap : traps) {
            trap.applyLayoutForSave(layout);
            trapArray.add(trap.toJsonMap(lastTickSaved));
        }
        root.put("traps", trapArray);

        List<Object> decoArray = new ArrayList<>(decos.size());
        for (Deco deco : decos) {
            deco.applyLayoutForSave(layout);
            decoArray.add(deco.toJsonMap(lastTickSaved));
        }
        root.put("decos", decoArray);

        Map<String, Object> respawnVars = Json.getObject(root, "respawnVars");
        if (respawnVars != null) {
            respawnVars.put("obstacleClearCounter", obstacleClearCount);
        }
        root.put("cooldowns", new ArrayList<>());
        // The native client writes shop limits into these arrays, one slot per logical CSV row
        // of buildings.csv / traps.csv / decos.csv (slot = row ordinal):
        //  - newShopBuildings: cumulative Town Hall building limit from townhall_levels.csv
        //    (Town Hall slot = 0, Builder Building 1000015 = 5 at TH1);
        //  - newShopTraps: cumulative Town Hall trap limit from townhall_levels.csv;
        //  - newShopDecos: decos.csv MaxCount once RequiredExpLevel is reached.
        // Sending owned-object counts (or the C# placeholder 1000/8/10) makes the client open
        // the shop with invalid per-type limits and crash natively in libg.so.
        int internalTownHall = Math.max(0, Math.min(10, player.account().townHallLevel()));
        root.put("newShopBuildings", toObjectList(data.shopBuildingLimits(
                internalTownHall, GameData.SHOP_BUILDING_SLOTS)));
        root.put("newShopTraps", toObjectList(data.shopTrapLimits(
                internalTownHall, GameData.SHOP_TRAP_SLOTS)));
        root.put("newShopDecos", toObjectList(data.shopDecoCounts(
                player.account().avatarLevel(), GameData.SHOP_DECO_SLOTS)));
        root.put("troop_req_msg", null);
        root.put("last_league_rank", player.account().leagueId());
        root.put("last_league_shuffle", 1);
        root.put("last_season_seen", 1);
        root.put("last_news_seen", 999);
        root.put("edit_mode_shown", true);
        root.put("war_tutorials_seen", 1);
        root.put("war_base", true);
        root.put("help_opened", true);
        root.put("bool_layout_edit_shown_erase", false);
        // C# SaveToJSONforPlayer has no "tutorials" key in the village JSON; completed tutorial
        // steps travel in ClientAvatar (TutorialStepsCount + 21000000+i IDs).
        root.remove("tutorials");
        return Json.stringify(root);
    }

    private static List<Object> toObjectList(int[] values) {
        List<Object> result = new ArrayList<>(values.length);
        for (int value : values) {
            result.add(value);
        }
        return result;
    }

    // ---------------------------------------------------------------------
    // Commands
    // ---------------------------------------------------------------------

    /**
     * Command 518 BuyResourcesCommand: buys {@code resourceCount} of the resource for gems.
     *
     * <p>C# {@code BuyResourcesCommand.Process} rejects the purchase when
     * {@code m_vResourceCount > avatar.GetUnusedResourceCap(rd)}. The real 8.709.16 client
     * computes "fill storage" packs from its locally predicted resource balance, which can be
     * a few units below the server balance, so the requested count may exceed the server's
     * unused cap by a tiny amount (for example 10 gold). Rejecting that packet leaves the
     * client and server out of sync. We therefore clamp the credited resources to the unused
     * capacity while charging the diamond cost of the requested amount (the price the client
     * showed and deducted locally), so both sides end at the storage cap with the same gems.</p>
     */
    public boolean buyResources(int resourceCount, int resourceId) {
        if (resourceCount < 1) {
            return false;
        }
        ResourceData resource = data.resourceById(resourceId);
        if (resource == null || resource.premiumCurrency()) {
            return false;
        }
        int diamondCost = data.resourceDiamondCost(resourceCount, resource);
        int unusedResourceCap = Math.max(0, player.resourceCap(resource) - player.resourceCount(resource));
        int credited = Math.min(resourceCount, unusedResourceCap);
        if (credited <= 0 || !player.hasEnoughDiamonds(diamondCost)) {
            return false;
        }
        if (credited < resourceCount) {
            LOG.warn("518 BuyResources clamping {} {} -> {} (unusedCap={}, requested={})",
                    resource.name(), resourceCount, credited, unusedResourceCap, resourceCount);
        }
        player.useDiamonds(diamondCost);
        player.commodityCountChange(resource, credited);
        player.markDirty();
        return true;
    }

    /** Command 506: gather accumulated resources from a producer building. */
    public boolean collectResources(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || building.productionResource() == null) {
            return false;
        }
        building.collectResources(lastTickSaved, player, data);
        return true;
    }

    /**
     * Command 516 UpgradeUnitCommand: starts a Laboratory research for a troop or spell.
     * Mirrors C# {@code UnitUpgradeComponent.CanStartUpgrading} + {@code UpgradeUnitCommand}.
     */
    public boolean startUnitUpgrade(int buildingId, int unitDataId) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.data().upgradesUnits()
                || building.isConstructing() || building.level() < 0) {
            return false;
        }
        if (building.isUpgradingUnit()) {
            return false;
        }
        UnitData unit = data.unit(unitDataId);
        if (unit == null) {
            return false;
        }
        int currentLevel = unit.spell() ? player.spellUpgradeLevel(unitDataId)
                : player.unitUpgradeLevel(unitDataId);
        int upgradeCount = unit.upgradeLevelCount();
        if (upgradeCount <= 1 || currentLevel >= upgradeCount - 1) {
            return false;
        }
        int maxProductionLevel = maxProductionBuildingLevel(unit.spell());
        if (maxProductionLevel < unit.productionHouseLevel() - 1) {
            return false;
        }
        int requiredLabLevel = unit.laboratoryLevelAt(currentLevel + 1);
        if (building.level() < requiredLabLevel - 1) {
            return false;
        }
        int cost = unit.upgradeCostAt(currentLevel);
        ResourceData resource = data.resourceByName(unit.upgradeResourceAt(currentLevel));
        if (resource == null || !player.hasEnoughResources(resource, cost)) {
            LOG.info("516 UpgradeUnit skipped: userId={}, buildingId={}, unitId={}, level={}, "
                            + "resource={}, cost={}, have={}",
                    player.account().userId(), buildingId, unitDataId, currentLevel,
                    resource == null ? "?" : resource.name(), cost,
                    resource == null ? 0 : player.resourceCount(resource));
            return false;
        }
        int seconds = unit.upgradeTimeSecondsAt(currentLevel);
        if (cost > 0) {
            player.setResourceCount(resource, player.resourceCount(resource) - cost);
        }
        building.startUnitUpgrade(unitDataId, lastTickSaved, seconds);
        player.markDirty();
        LOG.info("516 UpgradeUnit: userId={}, buildingId={}, unitId={}, name='{}', level={}->{}, "
                        + "resource={}, cost={}, seconds={}, remainingElixir={}",
                player.account().userId(), buildingId, unitDataId, unit.name(), currentLevel,
                currentLevel + 1, resource.name(), cost, seconds, player.account().elixir());
        return true;
    }

    private int maxProductionBuildingLevel(boolean spells) {
        int result = 0;
        for (Building building : buildings) {
            ProductionQueue queue = building.productionQueue();
            if (queue == null || queue.isSpellForge() != spells || building.level() < 0) {
                continue;
            }
            result = Math.max(result, building.level());
        }
        return result;
    }

    /**
     * Command 517 SpeedUpUpgradeUnitCommand: finishes the active Laboratory research immediately
     * for gems ({@code GamePlayUtil.GetSpeedUpCost(remainingSeconds)}), matching C#.
     */
    public boolean speedUpUnitUpgrade(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.data().upgradesUnits() || !building.isUpgradingUnit()) {
            return false;
        }
        int remainingSeconds = building.remainingUnitUpgradeSeconds(lastTickSaved);
        int cost = data.speedUpCost(remainingSeconds);
        if (!player.hasEnoughDiamonds(cost)) {
            LOG.info("517 SpeedUpUpgradeUnit skipped (gems): userId={}, buildingId={}, "
                            + "remaining={}, cost={}, gems={}",
                    player.account().userId(), buildingId, remainingSeconds, cost,
                    player.account().gems());
            return false;
        }
        int unitId = building.upgradingUnitId();
        int levelBefore = unitId >= 26_000_000 ? player.spellUpgradeLevel(unitId)
                : player.unitUpgradeLevel(unitId);
        building.finishUnitUpgrade(player, data);
        if (cost > 0) {
            player.useDiamonds(cost);
        }
        player.markDirty();
        LOG.info("517 SpeedUpUpgradeUnit: userId={}, buildingId={}, unitId={}, level={}->{}, "
                        + "remaining={}, cost={}, gems={}",
                player.account().userId(), buildingId, unitId, levelBefore, levelBefore + 1,
                remainingSeconds, cost, player.account().gems());
        return true;
    }

    /**
     * Command 513 SpeedUpTrainingCommand: finishes queued Barracks/Dark Barracks
     * ({@code spells=false}) or Spell Forge/Mini Spell Factory ({@code spells=true}) training
     * for gems. Cost per queue is {@code GetSpeedUpCost(remainingSeconds * 4)} with the C#
     * bankers rounding (matching {@code UnitProductionComponent.SpeedUp}).
     */
    public int speedUpTraining(boolean spells) {
        int affected = 0;
        long now = lastTickSaved;
        for (Building building : buildings) {
            ProductionQueue queue = building.productionQueue();
            if (queue == null || queue.isEmpty() || queue.isSpellForge() != spells
                    || !building.data().hasUnitProduction()) {
                continue;
            }
            int remainingSeconds = queueRemainingSeconds(building, queue, now);
            long scaledSeconds = Math.min(Integer.MAX_VALUE, (long) remainingSeconds * 4L);
            int cost = data.speedUpCost((int) Math.max(0L, scaledSeconds));
            if (!player.hasEnoughDiamonds(cost)) {
                LOG.info("513 SpeedUpTraining skipped (gems): userId={}, buildingId={}, spells={}, "
                                + "remaining={}, cost={}, gems={}",
                        player.account().userId(), building.id(), spells, remainingSeconds, cost,
                        player.account().gems());
                continue;
            }
            int completed = completeQueuedUnitsImmediately(building, queue, now);
            if (completed > 0) {
                if (cost > 0) {
                    player.useDiamonds(cost);
                }
                affected++;
                LOG.info("513 SpeedUpTraining: userId={}, buildingId={}, spells={}, remaining={}, "
                                + "cost={}, completed={}, gems={}",
                        player.account().userId(), building.id(), spells, remainingSeconds, cost,
                        completed, player.account().gems());
            }
        }
        if (affected > 0) {
            player.markDirty();
        }
        return affected;
    }

    private int queueRemainingSeconds(Building building, ProductionQueue queue, long now) {
        settleProductionBoost(building, now);
        long remaining = queue.hasTimer() ? Math.max(0L, queue.trainingEnd() - now) : 0L;
        boolean firstSlot = true;
        for (ProductionQueue.Slot slot : queue.slots()) {
            UnitData unit = data.unit(slot.unitId());
            if (unit == null) {
                continue;
            }
            int units = slot.count();
            if (firstSlot) {
                units = Math.max(0, units - 1);
                firstSlot = false;
            }
            remaining += (long) units * effectiveTrainingSeconds(unit, building, now);
        }
        return (int) Math.min(Integer.MAX_VALUE, remaining);
    }

    private int completeQueuedUnitsImmediately(Building building, ProductionQueue queue, long now) {
        int completed = 0;
        while (!queue.isEmpty()) {
            ProductionQueue.Slot first = queue.slots().get(0);
            UnitData unit = data.unit(first.unitId());
            if (unit == null) {
                queue.clearTimer();
                break;
            }
            int used = unit.spell() ? existingSpellHousingOnly() : existingTroopHousingOnly();
            int capacity = unit.spell() ? maxSpellHousing() : maxTroopHousing();
            if (used + unit.housingSpace() > capacity) {
                break;
            }
            if (unit.spell()) {
                player.addSpell(unit.globalId(), 1);
            } else {
                player.addTroop(unit.globalId(), 1);
            }
            if (first.count() <= 1) {
                queue.slots().remove(0);
            } else {
                first.setCount(first.count() - 1);
            }
            completed++;
            if (queue.isEmpty()) {
                queue.clearTimer();
                break;
            }
        }
        if (!queue.isEmpty()) {
            UnitData next = data.unit(queue.slots().get(0).unitId());
            if (next == null) {
                queue.clearTimer();
            } else {
                int boostMultiplier = building.isBoostActiveAt(now)
                        ? building.boostMultiplier(data) : 1;
                queue.startTimer(
                        Building.saturatingAdd(now, effectiveTrainingSeconds(next, building, now)),
                        boostMultiplier);
            }
        }
        return completed;
    }

    /** Command 503 SellBuildingCommand: sell a trap or decoration for its C# sell price. */
    public boolean sellBuilding(int objectId) {
        Trap trap = findTrap(objectId);
        if (trap != null) {
            TrapData trapData = trap.data();
            if (trapData == null) {
                return false;
            }
            int level = trap.level();
            ResourceData resource = data.resourceByName(trapData.buildResourceAt(level));
            int sellPrice = trapData.sellPriceAt(level);
            if (resource != null && sellPrice > 0) {
                player.commodityCountChange(resource, sellPrice);
            }
            traps.remove(trap);
            player.markDirty();
            return true;
        }
        Deco deco = findDeco(objectId);
        if (deco != null) {
            DecoData decoData = deco.data();
            if (decoData == null) {
                return false;
            }
            ResourceData resource = data.resourceByName(decoData.buildResource());
            int sellPrice = decoData.sellPrice();
            if (resource != null && sellPrice > 0) {
                if (resource.premiumCurrency()) {
                    player.addDiamonds(sellPrice);
                } else {
                    player.commodityCountChange(resource, sellPrice);
                }
            }
            decos.remove(deco);
            player.markDirty();
            return true;
        }
        return false;
    }

    /**
     * Command 505 CancelConstructionCommand: cancels a building/obstacle construction timer and
     * refunds part of the cost using the C# BUILD_CANCEL_MULTIPLIER formula.
     */
    public boolean cancelConstruction(int objectId) {
        Building building = findBuilding(objectId);
        if (building != null) {
            if (!building.isConstructing()) {
                return false;
            }
            BuildingData buildingData = building.data();
            int nextLevel = building.level() + 1;
            ResourceData resource = data.resourceByName(buildingData.buildResourceAt(nextLevel));
            int cost = buildingData.buildCostAt(nextLevel);
            long multiplier = data.global("BUILD_CANCEL_MULTIPLIER", 50L);
            int refund = cancelRefund(cost, multiplier);
            building.cancelConstruction(workers);
            if (resource != null && refund > 0) {
                player.commodityCountChange(resource, refund);
            }
            if (building.level() < 0) {
                buildings.remove(building);
            }
            player.markDirty();
            return true;
        }
        Trap trap = findTrap(objectId);
        if (trap != null && trap.isConstructing()) {
            TrapData trapData = trap.data();
            int nextLevel = trap.level() + 1;
            ResourceData resource = data.resourceByName(trapData.buildResourceAt(Math.max(0, nextLevel)));
            int cost = trapData.buildCostAt(nextLevel);
            long multiplier = data.global("BUILD_CANCEL_MULTIPLIER", 50L);
            int refund = cancelRefund(cost, multiplier);
            trap.cancelConstruction(workers);
            if (resource != null && refund > 0) {
                player.commodityCountChange(resource, refund);
            }
            if (trap.level() < 0) {
                traps.remove(trap);
            }
            player.markDirty();
            return true;
        }
        Obstacle obstacle = findObstacle(objectId);
        if (obstacle != null && obstacle.isClearing()) {
            ObstacleData obstacleData = obstacle.data();
            ResourceData resource = data.resourceByName(obstacleData.clearResource());
            if (resource != null && obstacleData.clearCost() > 0) {
                player.commodityCountChange(resource, obstacleData.clearCost());
            }
            obstacle.cancelClearing(workers);
            player.markDirty();
            return true;
        }
        return false;
    }

    private static int cancelRefund(int cost, long multiplier) {
        if (cost <= 0 || multiplier <= 0) {
            return 0;
        }
        long product = (long) cost * multiplier;
        int resourceCount = (int) ((product * 1_374_389_535L) >> 32);
        return Math.max((resourceCount >> 5) + (resourceCount >> 31), 0);
    }

    /** Admin command helper: updates both the Town Hall building level and the avatar field. */
    public boolean setTownHallLevel(int internalLevel) {
        int level = Math.max(0, Math.min(10, internalLevel));
        for (Building building : buildings) {
            if (building.data().isTownHall()) {
                building.setLevel(level);
                player.setTownHallLevel(level);
                player.markDirty();
                return true;
            }
        }
        return false;
    }

    /** Command 500: place a new building. */
    public boolean buyBuilding(int x, int y, int dataId) {
        BuildingData buildingData = data.building(dataId);
        if (buildingData == null) {
            return false;
        }
        // Buildings need a free builder, except the Builder's Hut itself and walls (a new wall
        // has build time 0 and the client places it instantly without consuming a builder).
        if (!buildingData.isWorkerBuilding() && !buildingData.isWall() && !hasFreeWorkers()) {
            return false;
        }
        ResourceData resource = data.resourceByName(buildingData.buildResourceAt(0));
        int cost = buildingData.buildCostAt(0);

        int workerCost = 0;
        if (buildingData.isWorkerBuilding()) {
            int currentWorkers = workers.workerCount();
            workerCost = 250 * (int) Math.pow(2, Math.max(0, currentWorkers - 1));
            if (!player.hasEnoughDiamonds(workerCost)) {
                return false;
            }
        } else if (resource == null || !player.hasEnoughResources(resource, cost)) {
            return false;
        }

        ResourceData production = null;
        String produces = buildingData.producesResource();
        if (produces != null && !produces.trim().isEmpty()) {
            production = data.resourceByName(produces.trim());
        }
        int id = nextId(buildings, 500_000_000);
        Building building = new Building(buildingData, id, x, y, production, lastTickSaved);
        building.setLayoutPosition(activeLayout, x, y);
        building.startConstructing(x, y, lastTickSaved, player, workers, data);
        if (building.isHeroAltar()) {
            // Hero altars are delivered ready (lvl 0, no const_t) and immediately initialize the
            // hero's avatar slots (hero_upgrades / hero_states / hero_health).
            if (building.isConstructing()) {
                building.finishConstruction(lastTickSaved, player, workers, data);
            }
            int heroId = building.heroId();
            if (heroId > 0) {
                player.ensureHero(heroId);
                player.setHeroState(heroId, PlayerState.HERO_STATE_READY);
                player.restoreHeroFullHealth(heroId);
                building.setHeroHealthValue(player.heroHealthValue(heroId));
            } else {
                building.setHeroHealthValue(PlayerState.HERO_HEALTH_READY);
            }
            building.setHeroSleeping(false);
        }
        if (buildingData.isWorkerBuilding()) {
            // C# BuyBuildingCommand charges 250 * 2^(workers-1) gems for a Builder's Hut. The
            // Diamonds BuildCost(0)=200 in buildings.csv is not a second gem deduction: in C#
            // it only touched the legacy resource slot, while the gem wallet is m_vCurrentGems.
            player.useDiamonds(workerCost);
        } else {
            player.commodityCountChange(resource, -cost);
        }
        buildings.add(building);
        if (buildingData.isWorkerBuilding()) {
            workers.increaseWorkerCount();
        }
        player.markDirty();
        LOG.info("500 BuyBuilding: userId={}, dataId={}, id={}, x={}, y={}, cost={}, "
                        + "constructionTime={}, constructing={}, level={}, freeWorkers={}",
                player.account().userId(), dataId, id, x, y, cost,
                buildingData.constructionTimeAt(0), building.isConstructing(), building.level(),
                workers.freeWorkers());
        return true;
    }

    /**
     * Command 520 UnlockBuildingCommand. Mirrors C# {@code UnlockBuildingCommand.Process}:
     * the building must be locked, its level-0 build resource must cover BuildCost(0), and
     * unlocking deducts BuildCost(level) (clamped at zero) and clears the {@code locked} flag.
     */
    public boolean unlockBuilding(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.isLocked()) {
            return false;
        }
        BuildingData buildingData = building.data();
        int level = Math.max(0, Math.min(building.level(),
                Math.max(0, buildingData.levelCount() - 1)));
        ResourceData resource = data.resourceByName(buildingData.buildResourceAt(level));
        int required = buildingData.buildCostAt(0);
        int cost = buildingData.buildCostAt(level);
        if (resource == null || !player.hasEnoughResources(resource, required)) {
            LOG.info("520 UnlockBuilding skipped: userId={}, buildingId={}, resource={}, have={}, required={}",
                    player.account().userId(), buildingId,
                    resource == null ? "?" : resource.name(),
                    resource == null ? 0 : player.resourceCount(resource), required);
            return false;
        }
        building.unlock();
        int remaining = Math.max(0, player.resourceCount(resource) - cost);
        player.setResourceCount(resource, remaining);
        player.markDirty();
        LOG.info("520 UnlockBuilding: userId={}, buildingId={}, dataId={}, name='{}', resource={}, "
                        + "cost={}, remaining={}",
                player.account().userId(), buildingId, buildingData.globalId(),
                buildingData.name(), resource.name(), cost, remaining);
        return true;
    }

    /** True when the Alliance Castle (data 1000014) exists and is not locked. */
    public boolean isCastleUnlocked() {
        for (Building building : buildings) {
            if (building.data().globalId() == 1_000_014) {
                return !building.isLocked();
            }
        }
        return false;
    }

    /** Command 502: start upgrading a building or trap. */
    public boolean upgradeBuilding(int buildingId, boolean upgradeWithElixir) {
        Trap trap = findTrap(buildingId);
        if (trap != null) {
            return upgradeTrap(trap);
        }
        Building building = findBuilding(buildingId);
        if (building == null || building.isConstructing()) {
            return false;
        }
        BuildingData buildingData = building.data();
        int nextLevel = building.level() + 1;
        if (nextLevel < 0 || nextLevel >= buildingData.levelCount()) {
            return false;
        }
        int cost = buildingData.buildCostAt(nextLevel);
        ResourceData resource;
        if (upgradeWithElixir) {
            resource = data.resourceByName("Elixir");
        } else {
            resource = data.resourceByName(buildingData.buildResourceAt(Math.max(0, building.level())));
        }
        if (resource == null || !hasFreeWorkers() || !player.hasEnoughResources(resource, cost)) {
            return false;
        }
        building.startUpgrading(lastTickSaved, player, workers, data);
        player.setResourceCount(resource, player.resourceCount(resource) - cost);
        player.markDirty();
        return true;
    }

    private boolean upgradeTrap(Trap trap) {
        if (trap.isConstructing()) {
            return false;
        }
        TrapData trapData = trap.data();
        int oldLevel = trap.level();
        int nextLevel = oldLevel + 1;
        if (nextLevel < 0 || nextLevel >= trapData.levelCount()) {
            return false;
        }
        int cost = trapData.buildCostAt(nextLevel);
        ResourceData resource = data.resourceByName(trapData.buildResourceAt(Math.max(0, oldLevel)));
        if (resource == null || !hasFreeWorkers() || !player.hasEnoughResources(resource, cost)) {
            LOG.info("502 UpgradeTrap skipped: userId={}, trapId={}, nextLevel={}, resource={}, cost={}, workers={}",
                    player.account().userId(), trap.id(), nextLevel, resource == null ? "?" : resource.name(),
                    cost, hasFreeWorkers());
            return false;
        }
        boolean finished = trap.startConstructing(trap.x(), trap.y(), lastTickSaved, player, workers, data);
        if (cost > 0) {
            player.setResourceCount(resource, player.resourceCount(resource) - cost);
        }
        player.markDirty();
        LOG.info("502 UpgradeTrap: userId={}, trapId={}, dataId={}, level={}->{}, resource={}, cost={}, finished={}",
                player.account().userId(), trap.id(), trapData.globalId(), oldLevel, nextLevel,
                resource.name(), cost, finished);
        return true;
    }

    /** Command 504: finish construction/upgrade instantly for gems. */
    public boolean speedUpConstruction(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building != null) {
            if (building.isHeroAltar() && building.isUpgradingHero()) {
                return speedUpHeroUpgrade(buildingId);
            }
            return building.speedUpConstruction(lastTickSaved, player, workers, data);
        }
        Trap trap = findTrap(buildingId);
        if (trap != null) {
            return trap.speedUpConstruction(lastTickSaved, player, workers, data);
        }
        // Some 8.709.16 clients reuse command 504 for an obstacle id; the dedicated
        // SpeedUpClearingCommand is 514. Supporting both keeps either client path working.
        return speedUpClearing(buildingId);
    }

    /** Command 526 BoostBuildingCommand: boosts each listed resource/army building for gems. */
    public boolean boostBuilding(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || building.level() < 0) {
            return false;
        }
        int cost = building.data().boostCostAt(building.level());
        if (!player.hasEnoughDiamonds(cost)) {
            LOG.info("526 BoostBuilding skipped (gems): userId={}, buildingId={}, cost={}, gems={}",
                    player.account().userId(), buildingId, cost, player.account().gems());
            return false;
        }
        int durationMinutes = building.boostDurationMinutes(data);
        if (durationMinutes <= 0) {
            return false;
        }
        applyBuildingBoost(building, lastTickSaved, durationMinutes, cost);
        LOG.info("526 BoostBuilding: userId={}, buildingId={}, dataId={}, level={}, cost={}, "
                        + "durationMinutes={}, boostEnd={}, gems={}",
                player.account().userId(), buildingId, building.data().globalId(), building.level(),
                cost, durationMinutes, building.boostEndSeconds(), player.account().gems());
        return true;
    }

    /** Command 584 BoostBarracksCommand: free boost of all Barracks, as in C#. */
    public int boostAllBarracks() {
        int affected = 0;
        for (Building building : buildings) {
            if (building.data().globalId() != 1_000_006) {
                continue;
            }
            if (building.isBoostActiveAt(lastTickSaved)) {
                continue;
            }
            int durationMinutes = building.boostDurationMinutes(data);
            if (durationMinutes <= 0) {
                continue;
            }
            applyBuildingBoost(building, lastTickSaved, durationMinutes, 0);
            affected++;
        }
        if (affected > 0) {
            player.markDirty();
        }
        return affected;
    }

    private void applyBuildingBoost(Building building, long nowSeconds, int durationMinutes, int cost) {
        int oldMultiplier = building.isBoostActiveAt(nowSeconds)
                ? building.boostMultiplier(data) : 1;
        building.startBoosting(nowSeconds, durationMinutes);
        int newMultiplier = building.boostMultiplier(data);
        ProductionQueue queue = building.productionQueue();
        if (queue != null && queue.hasTimer() && oldMultiplier != newMultiplier) {
            long remaining = Math.max(0L, queue.trainingEnd() - nowSeconds);
            long work = remaining * oldMultiplier;
            long newRemaining = newMultiplier > 1
                    ? (work + newMultiplier - 1) / newMultiplier : work;
            queue.startTimer(Building.saturatingAdd(nowSeconds, newRemaining), newMultiplier);
        }
        if (cost > 0) {
            player.useDiamonds(cost);
        }
        player.markDirty();
    }

    /** Command 501: move one game object (building, trap, obstacle or decoration). */
    public boolean moveBuilding(int x, int y, int objectId) {
        GameObject object = findGameObject(objectId);
        if (object == null) {
            return false;
        }
        moveInActiveLayout(object, x, y);
        player.markDirty();
        return true;
    }

    /** Command 533: move several game objects in one command. */
    public int moveMultipleBuildings(List<Move> moves) {
        int moved = 0;
        for (Move move : moves) {
            GameObject object = findGameObject(move.objectId());
            if (object != null) {
                moveInActiveLayout(object, move.x(), move.y());
                moved++;
            }
        }
        if (moved > 0) {
            player.markDirty();
        }
        return moved;
    }

    private void moveInActiveLayout(GameObject object, int x, int y) {
        object.setLayoutPosition(activeLayout, x, y);
        object.setPosition(x, y);
    }

    /** Command 546 EditVillageLayoutCommand: store a position for a specific layout slot. */
    public boolean editVillageLayout(int x, int y, int objectId, int layout) {
        if (layout < 0 || layout > 5) {
            return false;
        }
        GameObject object = findGameObject(objectId);
        if (object == null) {
            return false;
        }
        object.setLayoutPosition(layout, x, y);
        if (layout == activeLayout) {
            object.setPosition(x, y);
        }
        player.markDirty();
        return true;
    }

    /** Command 567 SetActiveVillageLayoutCommand. */
    public boolean setActiveLayout(int layout) {
        if (layout < 0 || layout > 5) {
            return false;
        }
        // C# SetActiveVillageLayoutCommand rejects a layout containing invalid (-1) positions.
        for (GameObject object : allObjects()) {
            int[] target = object.layoutPosition(layout);
            if (target != null && (target[0] < 0 || target[1] < 0)) {
                return false;
            }
        }
        for (GameObject object : allObjects()) {
            int[] target = object.layoutPosition(layout);
            if (target == null) {
                // Layouts that were never edited inherit the current object position.
                object.setLayoutPosition(layout, object.x(), object.y());
            } else {
                object.setPosition(target[0], target[1]);
            }
        }
        activeLayout = layout;
        player.markDirty();
        return true;
    }

    /** Command 548/552 SaveVillageLayoutCommand. */
    public boolean saveVillageLayout(int layoutId, int unknown) {
        if (layoutId != activeLayout || unknown < 10_000) {
            return false;
        }
        for (GameObject object : allObjects()) {
            int[] target = object.layoutPosition(activeLayout);
            if (target != null) {
                object.setPosition(target[0], target[1]);
            }
        }
        player.markDirty();
        return true;
    }

    /** Command 556 MoveWholeLayoutCommand: shifts all stored coordinates for one layout. */
    public int moveWholeLayout(int dx, int dy, int layout) {
        if (layout < 0 || layout > 5) {
            return 0;
        }
        int moved = 0;
        for (GameObject object : allObjects()) {
            int[] current = object.layoutPosition(layout);
            if (current == null && layout == activeLayout) {
                current = new int[] {object.x(), object.y()};
            }
            if (current == null) {
                continue;
            }
            int newX = current[0] + dx;
            int newY = current[1] + dy;
            object.setLayoutPosition(layout, newX, newY);
            if (layout == activeLayout) {
                object.setPosition(newX, newY);
            }
            moved++;
        }
        if (moved > 0) {
            player.markDirty();
        }
        return moved;
    }

    /** Command 568 CopyVillageLayoutCommand. */
    public int copyVillageLayout(int copiedLayout, int pasteLayout) {
        if (copiedLayout < 0 || copiedLayout > 5 || pasteLayout < 0 || pasteLayout > 5) {
            return 0;
        }
        int copied = 0;
        for (GameObject object : allObjects()) {
            int[] source = object.layoutPosition(copiedLayout);
            if (source == null && copiedLayout == activeLayout) {
                source = new int[] {object.x(), object.y()};
            }
            if (source == null) {
                continue;
            }
            object.setLayoutPosition(pasteLayout, source[0], source[1]);
            if (pasteLayout == activeLayout) {
                object.setPosition(source[0], source[1]);
            }
            copied++;
        }
        if (copied > 0) {
            player.markDirty();
        }
        return copied;
    }

    /** Command 569 RemoveAllBuildingsFromLayoutCommand. */
    public boolean removeAllFromLayout(int layout) {
        if (layout < 0 || layout > 5) {
            return false;
        }
        for (GameObject object : allObjects()) {
            if (layout != activeLayout) {
                object.clearLayoutPosition(layout);
            }
        }
        player.markDirty();
        return true;
    }

    /** Command 577 MoveBuildingsCommand: swap two buildings in the active layout. */
    public boolean moveBuildings(int movedId, int replacedId) {
        GameObject moved = findGameObject(movedId);
        GameObject replaced = findGameObject(replacedId);
        if (moved == null || replaced == null) {
            return false;
        }
        int[] movedPos = moved.layoutPosition(activeLayout);
        int[] replacedPos = replaced.layoutPosition(activeLayout);
        int mx = movedPos != null ? movedPos[0] : moved.x();
        int my = movedPos != null ? movedPos[1] : moved.y();
        int rx = replacedPos != null ? replacedPos[0] : replaced.x();
        int ry = replacedPos != null ? replacedPos[1] : replaced.y();
        moveInActiveLayout(moved, rx, ry);
        moveInActiveLayout(replaced, mx, my);
        player.markDirty();
        return true;
    }

    private List<GameObject> allObjects() {
        List<GameObject> all = new ArrayList<>(buildings.size() + obstacles.size()
                + traps.size() + decos.size());
        all.addAll(buildings);
        all.addAll(obstacles);
        all.addAll(traps);
        all.addAll(decos);
        return all;
    }

    /** Command 507: start clearing an obstacle. */
    public boolean clearObstacle(int obstacleId) {
        Obstacle obstacle = findObstacle(obstacleId);
        if (obstacle == null || obstacle.isClearing()) {
            return false;
        }
        ObstacleData obstacleData = obstacle.data();
        ResourceData resource = data.resourceByName(obstacleData.clearResource());
        if (resource == null && obstacleData.clearCost() != 0) {
            return false;
        }
        if (resource != null && !player.hasEnoughResources(resource, obstacleData.clearCost())) {
            return false;
        }
        if (!hasFreeWorkers()) {
            return false;
        }
        boolean finished = obstacle.startClearing(lastTickSaved, workers);
        if (resource != null) {
            player.setResourceCount(resource, player.resourceCount(resource) - obstacleData.clearCost());
        }
        if (finished) {
            completeObstacle(obstacle);
        }
        player.markDirty();
        return true;
    }

    /**
     * Command 514 SpeedUpClearingCommand: finishes obstacle clearing instantly for gems.
     */
    public boolean speedUpClearing(int obstacleId) {
        Obstacle obstacle = findObstacle(obstacleId);
        if (obstacle == null || !obstacle.isClearing()) {
            return false;
        }
        int remainingSeconds = obstacle.remainingSeconds(lastTickSaved);
        int cost = data.speedUpCost(remainingSeconds);
        if (!player.hasEnoughDiamonds(cost)) {
            return false;
        }
        if (cost > 0) {
            player.useDiamonds(cost);
        }
        completeObstacle(obstacle);
        return true;
    }

    /**
     * Finishes obstacle clearing exactly once: frees the builder, removes the obstacle from the
     * village list, grants XP and loot (Gem Box = 25 gems, otherwise the cyclic Supercell gem
     * sequence indexed by the clear counter), increments {@code obstacleClearCounter} and
     * advances the Nice and Tidy achievement.
     */
    private void completeObstacle(Obstacle obstacle) {
        obstacle.finishClearing(workers);
        ObstacleData obstacleData = obstacle.data();
        int exp = (int) Math.sqrt(Math.max(0, obstacleData.clearTimeSeconds()));
        if (exp > 0) {
            player.addExperience(exp, data);
        }
        String lootResource = obstacleData.lootResource();
        if (lootResource != null && "diamonds".equalsIgnoreCase(lootResource.trim())) {
            int gems;
            if (obstacleData.globalId() == Obstacle.GEM_BOX_GLOBAL_ID) {
                gems = Obstacle.GEM_BOX_DIAMONDS;
            } else {
                gems = Obstacle.GEM_REWARD_SEQUENCE[
                        Math.floorMod(obstacleClearCount, Obstacle.GEM_REWARD_SEQUENCE.length)];
            }
            if (gems > 0) {
                player.addDiamonds(gems);
            }
        } else if (lootResource != null && !lootResource.trim().isEmpty()) {
            ResourceData resource = data.resourceByName(lootResource.trim());
            if (resource != null && obstacleData.lootCount() != 0) {
                player.commodityCountChange(resource, obstacleData.lootCount());
            }
        }
        obstacles.remove(obstacle);
        increaseObstacleClearCount();
        player.recordAchievementAction("clear_obstacles", "", 1, data);
        player.markDirty();
    }

    /** Command 525/544: refill ammo of defensive buildings (X-Bow, Inferno, Eagle) for resources. */
    public int loadTurret(List<Integer> buildingIds) {
        int refilled = 0;
        for (int id : buildingIds) {
            Building building = findBuilding(id);
            if (building == null) {
                continue;
            }
            BuildingData buildingData = building.data();
            int maxAmmo = buildingData.ammoCount();
            if (maxAmmo <= 0) {
                continue;
            }
            boolean needsRepair = building.needsRepair();
            if (building.ammo() >= maxAmmo && !needsRepair) {
                continue;
            }
            ResourceData resource = data.resourceByName(buildingData.ammoResource());
            if (resource == null) {
                continue;
            }
            int quarter = maxAmmo / 4;
            int parts = quarter > 0 ? 4 - (building.ammo() / quarter) : 4;
            parts = Math.max(1, parts);
            int cost = buildingData.ammoCost();
            if ("elixir".equalsIgnoreCase(buildingData.ammoResource())) {
                cost += 2000 * (building.level() + 1);
            } else if ("darkelixir".equalsIgnoreCase(buildingData.ammoResource())) {
                cost += 100 * building.level();
            }
            cost = Math.max(0, cost / 4 * parts);
            if (player.hasEnoughResources(resource, cost)) {
                if (cost > 0) {
                    player.commodityCountChange(resource, -cost);
                }
                building.setAmmo(maxAmmo);
                building.resetRepairState();
                player.markDirty();
                refilled++;
                LOG.info("RearmWeapon: userId={}, buildingId={}, dataId={}, ammo={}, cost={}, {}={}",
                        player.account().userId(), id, buildingData.globalId(), maxAmmo, cost,
                        resource.name(), player.resourceCount(resource));
            }
        }
        return refilled;
    }

    /** Command 515/525/545: rearm triggered traps, clearing needs_repair and charging gold. */
    public int rearmTraps(List<Integer> trapIds) {
        int repaired = 0;
        ResourceData gold = data.resourceByName("Gold");
        for (int id : trapIds) {
            Trap trap = findTrap(id);
            if (trap == null) {
                continue;
            }
            TrapData trapData = trap.data();
            if (trapData == null || gold == null) {
                continue;
            }
            int level = Math.max(0, trap.level());
            long configured = data.global("TRAP_REARM_COST", -1L);
            int cost = configured >= 0
                    ? (int) Math.min(Integer.MAX_VALUE, configured)
                    : Math.max(1, trapData.buildCostAt(level) / 10);
            if (!player.hasEnoughResources(gold, cost)) {
                continue;
            }
            if (cost > 0) {
                player.commodityCountChange(gold, -cost);
            }
            Map<String, Object> trapJson = trap.toJsonMap(lastTickSaved);
            trapJson.remove("needs_repair");
            player.markDirty();
            repaired++;
            LOG.info("RearmTrap: userId={}, trapId={}, dataId={}, level={}, cost={}, gold={}",
                    player.account().userId(), id, trapData.globalId(), level, cost,
                    player.account().gold());
        }
        return repaired;
    }

    /** Combined rearm payload used by 544/525/545: traps plus defensive ammo buildings. */
    public int rearmObjects(List<Integer> objectIds) {
        int traps = rearmTraps(objectIds);
        int weapons = loadTurret(objectIds);
        return traps + weapons;
    }

    /** Command 527 UpgradeHeroCommand: starts upgrading the hero bound to an altar. */
    public boolean upgradeHero(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.isHeroAltar() || building.isConstructing()
                || building.isUpgradingHero()) {
            return false;
        }
        int heroId = building.heroId();
        if (heroId <= 0) {
            return false;
        }
        player.ensureHero(heroId);
        int currentLevel = player.heroUpgradeLevel(heroId);
        HeroData hero = data.hero(heroId);
        if (hero != null && hero.upgradeLevelCount() > 0
                && currentLevel >= hero.upgradeLevelCount() - 1) {
            return false;
        }
        int cost = hero != null && hero.upgradeCostAt(currentLevel) > 0
                ? hero.upgradeCostAt(currentLevel)
                : (int) Math.min(Integer.MAX_VALUE,
                Math.max(1L, data.global("HERO_UPGRADE_COST", 1000L * (currentLevel + 1))));
        String resourceName = hero != null && !hero.upgradeResourceAt(currentLevel).trim().isEmpty()
                ? hero.upgradeResourceAt(currentLevel) : "Elixir";
        ResourceData resource = data.resourceByName(resourceName);
        if (resource == null || !player.hasEnoughResources(resource, cost)) {
            return false;
        }
        int seconds = hero != null && hero.upgradeTimeSecondsAt(currentLevel) > 0
                ? hero.upgradeTimeSecondsAt(currentLevel)
                : (int) Math.min(Integer.MAX_VALUE,
                Math.max(1L, data.global("HERO_UPGRADE_TIME_SECONDS", 3600L * (currentLevel + 1))));
        if (cost > 0) {
            player.setResourceCount(resource, player.resourceCount(resource) - cost);
        }
        building.setHeroSleeping(false);
        building.startHeroUpgrade(currentLevel + 1, lastTickSaved, seconds);
        player.setHeroState(heroId, 3);
        player.markDirty();
        LOG.info("527 UpgradeHero: userId={}, buildingId={}, dataId={}, heroId={}, level={}->{}, "
                        + "resource={}, cost={}, seconds={}",
                player.account().userId(), buildingId, building.data().globalId(), heroId,
                currentLevel, currentLevel + 1, resource.name(), cost, seconds);
        return true;
    }

    /** Command 504/528: finish hero upgrade instantly for gems. */
    public boolean speedUpHeroUpgrade(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.isHeroAltar() || !building.isUpgradingHero()) {
            return false;
        }
        int remaining = building.remainingHeroUpgradeSeconds(lastTickSaved);
        int cost = data.speedUpCost(remaining);
        if (!player.hasEnoughDiamonds(cost)) {
            return false;
        }
        building.finishHeroUpgrade(player);
        if (cost > 0) {
            player.useDiamonds(cost);
        }
        player.markDirty();
        LOG.info("SpeedUpHeroUpgrade: userId={}, buildingId={}, heroId={}, remaining={}, cost={}, gems={}",
                player.account().userId(), buildingId, building.heroId(), remaining, cost,
                player.account().gems());
        return true;
    }

    /** Command 531 CancelHeroUpgradeCommand. */
    public boolean cancelHeroUpgrade(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.isHeroAltar() || !building.isUpgradingHero()) {
            return false;
        }
        int heroId = building.heroId();
        if (heroId > 0) {
            player.ensureHero(heroId);
            player.setHeroState(heroId, 3);
        }
        building.cancelHeroUpgrade();
        player.markDirty();
        return true;
    }

    /**
     * Command 525/529 hero guard/sleep toggle. C# 8.709.16 ToggleHeroSleepCommand only
     * decodes BuildingId/FlagSleep/Tick and its Process body is commented out, so the hero
     * stays active (state 3, sleeping=false) as in the reference server.
     */
    public boolean setHeroSleep(int buildingId, boolean sleeping) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.isHeroAltar()) {
            return false;
        }
        building.setHeroSleeping(false);
        int heroId = building.heroId();
        if (heroId > 0) {
            player.ensureHero(heroId);
            player.setHeroState(heroId, PlayerState.HERO_STATE_READY);
            player.restoreHeroFullHealth(heroId);
            building.setHeroHealthValue(player.heroHealthValue(heroId));
        }
        player.markDirty();
        return true;
    }

    /** Command 526 hero healing: restores full/ready health (slot value 0 as in C#). */
    public boolean healHero(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null || !building.isHeroAltar()) {
            return false;
        }
        int heroId = building.heroId();
        if (heroId > 0) {
            player.ensureHero(heroId);
            player.setHeroState(heroId, PlayerState.HERO_STATE_READY);
            player.restoreHeroFullHealth(heroId);
            building.setHeroHealthValue(player.heroHealthValue(heroId));
        } else {
            building.healHero();
        }
        building.setHeroSleeping(false);
        player.markDirty();
        return true;
    }

    /** Command 524/572 attack-mode toggle for defenses and hero altars. */
    public boolean toggleAttackMode(int buildingId) {
        Building building = findBuilding(buildingId);
        if (building == null) {
            return false;
        }
        building.toggleAttackMode();
        player.markDirty();
        return true;
    }

    /** Command 510 BuyTrapCommand: buys a trap at X/Y for its level-0 build resource. */
    public boolean buyTrap(int x, int y, int trapId) {
        TrapData trapData = data.trap(trapId);
        if (trapData == null) {
            return false;
        }
        ResourceData resource = data.resourceByName(trapData.buildResourceAt(0));
        int cost = trapData.buildCostAt(0);
        if (resource == null && cost != 0) {
            return false;
        }
        if (resource != null && !player.hasEnoughResources(resource, cost)) {
            return false;
        }
        if (resource != null && cost != 0) {
            player.commodityCountChange(resource, -cost);
        }
        int id = nextId(traps, 504_000_000);
        Trap trap = new Trap(trapData, id, x, y);
        trap.setLayoutPosition(activeLayout, x, y);
        boolean finished = trap.startConstructing(x, y, lastTickSaved, player, workers, data);
        traps.add(trap);
        player.markDirty();
        LOG.info("510 BuyTrap: userId={}, trapId={}, id={}, x={}, y={}, cost={}, finished={}",
                player.account().userId(), trapId, id, x, y, cost, finished);
        return true;
    }

    /** Command 512: buy a decoration. */
    public boolean buyDeco(int x, int y, int decoId) {
        DecoData decoData = data.deco(decoId);
        if (decoData == null) {
            return false;
        }
        ResourceData resource = data.resourceByName(decoData.buildResource());
        if (resource == null && decoData.buildCost() != 0) {
            return false;
        }
        if (resource != null && !player.hasEnoughResources(resource, decoData.buildCost())) {
            return false;
        }
        if (resource != null) {
            player.commodityCountChange(resource, -decoData.buildCost());
        }
        int id = nextId(decos, 506_000_000);
        Deco deco = new Deco(decoData, id, x, y);
        deco.setLayoutPosition(activeLayout, x, y);
        decos.add(deco);
        player.markDirty();
        LOG.info("512 BuyDeco: userId={}, decoId={}, id={}, x={}, y={}, resource={}, cost={}",
                player.account().userId(), decoId, id, x, y, decoData.buildResource(),
                decoData.buildCost());
        return true;
    }

    private void increaseObstacleClearCount() {
        obstacleClearCount = Math.min(40, obstacleClearCount + 1);
    }

    private static int nextId(List<? extends GameObject> objects, int base) {
        int max = base - 1;
        for (GameObject object : objects) {
            max = Math.max(max, object.id());
        }
        return max + 1;
    }

    private Building findBuilding(int id) {
        for (Building building : buildings) {
            if (building.id() == id) {
                return building;
            }
        }
        return null;
    }

    private Obstacle findObstacle(int id) {
        for (Obstacle obstacle : obstacles) {
            if (obstacle.id() == id) {
                return obstacle;
            }
        }
        return null;
    }

    private Trap findTrap(int id) {
        for (Trap trap : traps) {
            if (trap.id() == id) {
                return trap;
            }
        }
        return null;
    }

    private Deco findDeco(int id) {
        for (Deco deco : decos) {
            if (deco.id() == id) {
                return deco;
            }
        }
        return null;
    }

    private GameObject findGameObject(int id) {
        for (Building building : buildings) {
            if (building.id() == id) {
                return building;
            }
        }
        for (Obstacle obstacle : obstacles) {
            if (obstacle.id() == id) {
                return obstacle;
            }
        }
        for (Trap trap : traps) {
            if (trap.id() == id) {
                return trap;
            }
        }
        for (Deco deco : decos) {
            if (deco.id() == id) {
                return deco;
            }
        }
        return null;
    }
}
