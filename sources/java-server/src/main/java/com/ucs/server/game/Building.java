package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.BuildingData;
import com.ucs.server.data.GameData.ResourceData;
import com.ucs.server.data.GameData.UnitData;
import com.ucs.server.json.Json;
import com.ucs.server.model.PlayerState;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Port of the parts of {@code Logic/Building.cs}, {@code Logic/ConstructionItem.cs} and
 * {@code Logic/Component/ResourceProductionComponent.cs} needed by the Phase-2 commands.
 */
public final class Building extends GameObject {

    private final BuildingData data;
    private final ResourceData productionResource;
    private final ProductionQueue productionQueue;

    private int level;
    private boolean locked;
    private boolean constructing;
    private long constructionEnd;
    private long lastClick;
    private int ammo;
    private int unitUpgradeId;
    private long unitUpgradeEnd;
    private boolean heroSleeping;
    private int heroHealth = 0;
    private long heroUpgradeEnd;
    private int heroUpgradeTarget;
    private final boolean combat;
    private boolean attackMode;
    private boolean attackModeWar;
    private boolean attackModeDraft;
    private int aimAngle;
    private int aimAngleWar;
    private boolean boosted;
    private long boostEndSeconds;
    /** True right after construction finishes (or when loaded with res_time=0): write res_time=0. */
    private boolean resourceFresh;

    public Building(BuildingData data, Map<String, Object> raw, int defaultId,
                    ResourceData productionResource, long nowSeconds) {
        super(raw, defaultId);
        this.data = data;
        this.productionResource = productionResource;
        this.level = Json.getInt(json, "lvl", -1);
        this.locked = Json.getBoolean(json, "locked", false);
        this.lastClick = nowSeconds;
        this.combat = data.combat();
        this.ammo = data.ammoCount() > 0 ? Json.getInt(json, "ammo", data.ammoCount()) : 0;
        if (combat) {
            this.ammo = Json.getInt(json, "ammo", data.ammoCount());
            this.attackMode = Json.getBoolean(json, "attack_mode", false);
            this.attackModeWar = Json.getBoolean(json, "attack_mode_war", false);
            this.attackModeDraft = Json.getBoolean(json, "attack_mode_draft", false);
            this.aimAngle = Json.getInt(json, "aim_angle", 0);
            this.aimAngleWar = Json.getInt(json, "aim_angle_war", 0);
        }
        if (data.hasUnitProduction()) {
            Map<String, Object> unitProd = Json.getObject(json, "unit_prod");
            boolean spellForge = data.isSpellForge();
            if (unitProd != null && unitProd.containsKey("unit_type")) {
                spellForge = Json.getInt(unitProd, "unit_type", spellForge ? 1 : 0) == 1;
            }
            this.productionQueue = new ProductionQueue(spellForge, unitProd, nowSeconds);
        } else {
            this.productionQueue = null;
        }

        if (json.containsKey("const_t") && json.get("const_t") != null) {
            this.constructing = true;
            long remaining = Math.max(0, Json.getLong(json, "const_t", 0));
            this.constructionEnd = saturatingAdd(nowSeconds, remaining);
        }
        if (productionResource != null) {
            Map<String, Object> production = Json.getObject(json, "production");
            if (production != null && production.containsKey("t_lastClick")) {
                Long parsed = parseDateSeconds(production.get("t_lastClick"));
                if (parsed != null) {
                    this.lastClick = parsed;
                }
            } else if (json.containsKey("res_time") && data.resourcePerHourAt(level) > 0) {
                // The starter level-th11.json stores only res_time. Reconstruct t_lastClick so
                // the accumulated offline production matches what the client displays.
                int savedResTime = Json.getInt(json, "res_time", 0);
                long rate = data.resourcePerHourAt(level);
                long max = data.resourceMaxAt(level);
                double cycle = max * 3600.0 / rate;
                double elapsed = cycle - savedResTime;
                this.lastClick = nowSeconds - (long) elapsed;
                if (savedResTime == 0) {
                    this.resourceFresh = true;
                }
            }
        }
        Object boostEndToken = json.get("boost_endTime");
        if (boostEndToken != null) {
            Long parsed = parseDateSeconds(boostEndToken);
            if (parsed != null) {
                this.boosted = true;
                this.boostEndSeconds = parsed;
            }
        }
        if (!boosted && json.get("boost_t") != null) {
            this.boosted = true;
            this.boostEndSeconds = saturatingAdd(nowSeconds,
                    Math.max(0L, Json.getLong(json, "boost_t", 0L)));
        }
        Map<String, Object> unitUpgrade = Json.getObject(json, "unit_upg");
        if (unitUpgrade != null && data.upgradesUnits()) {
            int id = Json.getInt(unitUpgrade, "id", 0);
            if (id > 0) {
                this.unitUpgradeId = id;
                this.unitUpgradeEnd = saturatingAdd(nowSeconds,
                        Math.max(0L, Json.getLong(unitUpgrade, "t", 0L)));
            }
        }
        if (isHeroAltar()) {
            // C# 8.709.16 never persists sleeping/hero_health on the altar building:
            // ToggleHeroSleep is a no-op and ClientAvatar hero_health=0 means full/ready.
            // Ignore stale legacy values from older saves so a hero can never load asleep.
            this.heroSleeping = false;
            this.heroHealth = 0;
            Map<String, Object> heroUpgrade = Json.getObject(json, "hero_upg");
            if (heroUpgrade != null) {
                long remaining = Math.max(0L, Json.getLong(heroUpgrade, "t", 0L));
                this.heroUpgradeEnd = saturatingAdd(nowSeconds, remaining);
                this.heroUpgradeTarget = Json.getInt(heroUpgrade, "level", 0);
            }
        }
    }

    public Building(BuildingData data, int id, int x, int y, ResourceData productionResource, long nowSeconds) {
        super(data.globalId(), id, x, y);
        this.data = data;
        this.productionResource = productionResource;
        this.level = -1;
        this.locked = data.locked();
        this.lastClick = nowSeconds;
        this.combat = data.combat();
        this.ammo = data.ammoCount();
        this.productionQueue = data.hasUnitProduction()
                ? new ProductionQueue(data.isSpellForge(), null, nowSeconds)
                : null;
        json.put("lvl", level);
    }

    public BuildingData data() {
        return data;
    }

    public ProductionQueue productionQueue() {
        return productionQueue;
    }

    public boolean isUpgradingUnit() {
        return unitUpgradeId > 0;
    }

    public int upgradingUnitId() {
        return unitUpgradeId;
    }

    public long unitUpgradeEnd() {
        return unitUpgradeEnd;
    }

    public void startUnitUpgrade(int unitId, long nowSeconds, int totalSeconds) {
        this.unitUpgradeId = unitId;
        this.unitUpgradeEnd = saturatingAdd(nowSeconds, Math.max(0, totalSeconds));
    }

    public int remainingUnitUpgradeSeconds(long nowSeconds) {
        if (unitUpgradeId <= 0) {
            return 0;
        }
        long remaining = unitUpgradeEnd - nowSeconds;
        if (remaining <= 0) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, remaining);
    }

    /** Port of {@code UnitUpgradeComponent.FinishUpgrading}. */
    public boolean finishUnitUpgrade(PlayerState player, GameData gameData) {
        if (unitUpgradeId <= 0) {
            return false;
        }
        int id = unitUpgradeId;
        unitUpgradeId = 0;
        unitUpgradeEnd = 0L;
        UnitData unit = gameData == null ? null : gameData.unit(id);
        boolean spell = unit != null ? unit.spell() : id >= 26_000_000;
        if (spell) {
            int level = player.spellUpgradeLevel(id);
            player.setSpellUpgradeLevel(id, level + 1);
        } else {
            int level = player.unitUpgradeLevel(id);
            player.setUnitUpgradeLevel(id, level + 1);
        }
        json.remove("unit_upg");
        if (player != null) {
            player.markDirty();
        }
        return true;
    }

    public void setLevel(int level) {
        this.level = level;
    }

    public void cancelConstruction(WorkerManager workers) {
        this.constructing = false;
        this.constructionEnd = 0;
        workers.deallocate(id);
    }

    public int ammo() {
        return ammo;
    }

    public void setAmmo(int ammo) {
        this.ammo = ammo;
    }

    public boolean needsRepair() {
        return Json.getBoolean(json, "needs_repair", false);
    }

    /** Clears a CombatComponent/TriggerComponent repair flag after rearming. */
    public void resetRepairState() {
        json.remove("needs_repair");
    }

    public boolean isHeroAltar() {
        int gid = data.globalId();
        return gid == 1_000_022 || gid == 1_000_025 || gid == 1_000_030 || gid == 1_000_033
                || (data.name() != null && data.name().startsWith("Hero Altar"));
    }

    /** Hero global ID (28000000+) bound to this altar, or 0 when this is not a hero altar. */
    public int heroId() {
        int mapped = GameData.heroIdForAltarData(data.globalId());
        if (mapped != 0) {
            return mapped;
        }
        if (data.name() != null) {
            if (data.name().contains("Barbarian King")) {
                return 28_000_000;
            }
            if (data.name().contains("Archer Queen")) {
                return 28_000_001;
            }
            if (data.name().contains("Grand Warden")) {
                return 28_000_002;
            }
        }
        return 0;
    }

    public boolean heroSleeping() {
        return heroSleeping;
    }

    public void setHeroSleeping(boolean sleeping) {
        this.heroSleeping = sleeping;
    }

    public int heroHealth() {
        return heroHealth;
    }

    public void healHero() {
        // C# ClientAvatar.SetHeroHealth(hd, 0): 0 means full/ready hero health.
        this.heroHealth = 0;
    }

    public void setHeroHealthValue(int health) {
        this.heroHealth = Math.max(0, health);
    }

    public boolean isUpgradingHero() {
        return heroUpgradeEnd > 0L;
    }

    public long heroUpgradeEnd() {
        return heroUpgradeEnd;
    }

    public int heroUpgradeTarget() {
        return heroUpgradeTarget;
    }

    public int remainingHeroUpgradeSeconds(long nowSeconds) {
        if (heroUpgradeEnd <= 0L) {
            return 0;
        }
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, heroUpgradeEnd - nowSeconds));
    }

    public void startHeroUpgrade(int targetLevel, long nowSeconds, int totalSeconds) {
        this.heroUpgradeTarget = Math.max(1, targetLevel);
        this.heroUpgradeEnd = saturatingAdd(nowSeconds, Math.max(1, totalSeconds));
    }

    public boolean finishHeroUpgrade(PlayerState player) {
        if (heroUpgradeEnd <= 0L) {
            return false;
        }
        int target = Math.max(1, heroUpgradeTarget);
        heroUpgradeEnd = 0L;
        heroUpgradeTarget = 0;
        int heroId = heroId();
        if (heroId > 0) {
            player.ensureHero(heroId);
            player.setHeroUpgradeLevel(heroId, target);
            player.setHeroState(heroId, 3);
            player.setHeroHealth(heroId, 0);
            this.heroHealth = 0;
        } else {
            player.setUnitUpgradeLevel(data.globalId(), target);
        }
        json.remove("hero_upg");
        return true;
    }

    public void cancelHeroUpgrade() {
        heroUpgradeEnd = 0L;
        heroUpgradeTarget = 0;
        json.remove("hero_upg");
    }

    public boolean attackMode() {
        return attackMode;
    }

    public void toggleAttackMode() {
        attackMode = !attackMode;
    }

    /** Whether this building has a boost record (matching C# {@code ConstructionItem.IsBoosted}). */
    public boolean isBoosted() {
        return boosted;
    }

    public boolean isBoostActiveAt(long nowSeconds) {
        return boosted && boostEndSeconds >= nowSeconds;
    }

    public long boostEndSeconds() {
        return boostEndSeconds;
    }

    public void startBoosting(long nowSeconds, int durationMinutes) {
        this.boosted = true;
        long seconds = Math.max(0, durationMinutes) * 60L;
        this.boostEndSeconds = saturatingAdd(nowSeconds, seconds);
    }

    public void clearBoost() {
        this.boosted = false;
        this.boostEndSeconds = 0L;
    }

    /** Port of {@code ConstructionItem.GetBoostMultipier()}. */
    public int boostMultiplier(GameData gameData) {
        if (productionResource != null) {
            return (int) Math.max(1L, gameData.global("RESOURCE_PRODUCTION_BOOST_MULTIPLIER", 2L));
        }
        if (productionQueue != null) {
            if (productionQueue.isSpellForge()) {
                return (int) Math.max(1L, gameData.global("SPELL_FACTORY_BOOST_MULTIPLIER", 4L));
            }
            return (int) Math.max(1L, gameData.global("BARRACKS_BOOST_MULTIPLIER", 4L));
        }
        return 1;
    }

    /** Port of {@code ConstructionItem.GetBoostDuration()} (minutes). */
    public int boostDurationMinutes(GameData gameData) {
        if (productionResource != null) {
            return (int) Math.max(0L, gameData.global("RESOURCE_PRODUCTION_BOOST_MINS", 1440L));
        }
        if (productionQueue != null) {
            if (productionQueue.isSpellForge()) {
                return (int) Math.max(0L, gameData.global("SPELL_FACTORY_BOOST_MINS", 60L));
            }
            return (int) Math.max(0L, gameData.global("BARRACKS_BOOST_MINS", 60L));
        }
        return 0;
    }

    public ResourceData productionResource() {
        return productionResource;
    }

    public int level() {
        return level;
    }

    public boolean isConstructing() {
        return constructing;
    }

    public boolean isLocked() {
        return locked;
    }

    /** Port of {@code ConstructionItem.Unlock()} (command 520). */
    public void unlock() {
        this.locked = false;
        json.remove("locked");
    }

    public long constructionEnd() {
        return constructionEnd;
    }

    public long lastClick() {
        return lastClick;
    }

    public void allocateOnLoad(WorkerManager workers) {
        if (constructing) {
            workers.allocate(id);
        }
    }

    /**
     * Port of {@code ConstructionItem.StartConstructing(newX, newY)}.
     */
    public void startConstructing(int newX, int newY, long nowSeconds,
                                  PlayerState player, WorkerManager workers, GameData gameData) {
        this.x = newX;
        this.y = newY;
        this.resourceFresh = false;
        int constructionTime = data.constructionTimeAt(level + 1);
        if (constructionTime < 1) {
            finishConstruction(nowSeconds, player, workers, gameData);
        } else {
            this.constructing = true;
            this.constructionEnd = saturatingAdd(nowSeconds, constructionTime);
            workers.allocate(id);
        }
    }

    /**
     * Port of {@code ConstructionItem.StartUpgrading()}.
     */
    public void startUpgrading(long nowSeconds, PlayerState player, WorkerManager workers, GameData gameData) {
        this.resourceFresh = false;
        int constructionTime = data.constructionTimeAt(level + 1);
        if (constructionTime < 1) {
            finishConstruction(nowSeconds, player, workers, gameData);
        } else {
            this.constructing = true;
            this.constructionEnd = saturatingAdd(nowSeconds, constructionTime);
            workers.allocate(id);
        }
    }

    /**
     * Port of {@code ConstructionItem.FinishConstruction()}.
     */
    public void finishConstruction(long nowSeconds, PlayerState player, WorkerManager workers, GameData gameData) {
        this.level = Math.max(0, level + 1);
        this.constructing = false;
        this.constructionEnd = 0L;
        this.resourceFresh = productionResource != null;
        workers.deallocate(id);
        if (productionResource != null) {
            this.lastClick = nowSeconds;
        }
        if (data.hasUnitStorage() && !data.bunker()) {
            Object units = json.get("units");
            json.put("units", units instanceof List<?> ? units : new ArrayList<>());
            json.put("storage_type", data.isSpellForge() ? 1 : 0);
        }
        if (productionQueue != null) {
            Map<String, Object> unitProd = new LinkedHashMap<>();
            unitProd.put("unit_type", productionQueue.isSpellForge() ? 1 : 0);
            if (!productionQueue.isEmpty()) {
                List<Object> slots = new ArrayList<>();
                for (ProductionQueue.Slot slot : productionQueue.slots()) {
                    Map<String, Object> slotMap = new LinkedHashMap<>();
                    slotMap.put("id", slot.unitId());
                    slotMap.put("cnt", slot.count());
                    slotMap.put("cooked", 0);
                    slots.add(slotMap);
                }
                unitProd.put("slots", slots);
                if (productionQueue.hasTimer()) {
                    unitProd.put("t", (int) Math.max(0,
                            Math.min(Integer.MAX_VALUE, productionQueue.trainingEnd() - nowSeconds)));
                }
            }
            json.put("unit_prod", unitProd);
        }
        if (productionResource != null) {
            Map<String, Object> production = new LinkedHashMap<>();
            production.put("t_lastClick", Instant.ofEpochSecond(lastClick).toString());
            json.put("production", production);
            json.put("res_time", 0);
        }
        json.put("lvl", level);
        json.remove("const_t");
        int constructionTime = data.constructionTimeAt(level);
        int exp = (int) Math.sqrt(Math.max(0, constructionTime));
        player.addExperience(exp, gameData);
        if (data.isTownHall()) {
            player.setTownHallLevel(level);
        }
        if (isHeroAltar() && level >= 0) {
            int heroId = heroId();
            if (heroId > 0) {
                player.ensureHero(heroId);
            }
        }
        player.markDirty();
    }

    /**
     * Port of {@code ConstructionItem.SpeedUpConstruction()}: finishes the timer for gems.
     */
    public boolean speedUpConstruction(long nowSeconds, PlayerState player, WorkerManager workers, GameData gameData) {
        if (!constructing) {
            return false;
        }
        int remainingSeconds = (int) Math.max(0, Math.min(Integer.MAX_VALUE, constructionEnd - nowSeconds));
        int cost = gameData.speedUpCost(remainingSeconds);
        if (!player.hasEnoughDiamonds(cost)) {
            return false;
        }
        finishConstruction(nowSeconds, player, workers, gameData);
        player.useDiamonds(cost);
        return true;
    }

    /**
     * Port of {@code ResourceProductionComponent.CollectResources()}.
     *
     * @return the amount added to the player's resource balance (0 if nothing was collected)
     */
    public int collectResources(long nowSeconds, PlayerState player, GameData gameData) {
        if (productionResource == null || level < 0) {
            return 0;
        }
        long ratePerHour = data.resourcePerHourAt(level);
        long maxResources = data.resourceMaxAt(level);
        if (ratePerHour <= 0 || maxResources <= 0) {
            return 0;
        }
        double spanSeconds = nowSeconds - lastClick;
        double perSecond = ratePerHour / 3600.0;
        double current;
        boolean boostCleared = false;
        if (!boosted) {
            current = perSecond * spanSeconds;
        } else if (boostEndSeconds >= nowSeconds) {
            current = perSecond * spanSeconds * boostMultiplier(gameData);
        } else {
            double boostedTime = Math.max(0.0, Math.min(spanSeconds, boostEndSeconds - lastClick));
            double notBoostedTime = spanSeconds - boostedTime;
            current = perSecond * (boostedTime * boostMultiplier(gameData) + notBoostedTime);
            boosted = false;
            boostCleared = true;
        }
        current = Math.min(Math.max(current, 0), maxResources);

        if (current >= 1) {
            int resourceCount = player.resourceCount(productionResource);
            int resourceCap = player.resourceCap(productionResource);
            if (resourceCap >= resourceCount) {
                double collect = current;
                if (resourceCap - resourceCount < collect) {
                    double newCurrent = resourceCap - resourceCount;
                    double extraSeconds = (collect - newCurrent) / perSecond;
                    lastClick = nowSeconds - (long) extraSeconds;
                    collect = newCurrent;
                } else {
                    lastClick = nowSeconds;
                }
                int amount = (int) collect;
                player.commodityCountChange(productionResource, amount);
                resourceFresh = false;
                player.markDirty();
                return amount;
            }
        }
        if (boostCleared) {
            player.markDirty();
        }
        return 0;
    }

    public boolean tick(long nowSeconds, PlayerState player, WorkerManager workers, GameData gameData) {
        boolean changed = false;
        if (constructing && nowSeconds >= constructionEnd) {
            finishConstruction(nowSeconds, player, workers, gameData);
            changed = true;
        }
        if (unitUpgradeId > 0 && nowSeconds >= unitUpgradeEnd) {
            if (finishUnitUpgrade(player, gameData)) {
                changed = true;
            }
        }
        if (heroUpgradeEnd > 0L && nowSeconds >= heroUpgradeEnd) {
            if (finishHeroUpgrade(player)) {
                changed = true;
            }
        }
        return changed;
    }

    public Map<String, Object> toJsonMap(long nowSeconds, GameData gameData) {
        if (!constructing && !locked && level < 0) {
            level = 0;
        }
        syncBaseJson();
        json.put("x", x());
        json.put("y", y());
        for (int layout = 1; layout <= 5; layout++) {
            int[] pos = layoutPosition(layout);
            if (pos != null) {
                json.put("l" + layout + "_x", pos[0]);
                json.put("l" + layout + "_y", pos[1]);
            } else {
                json.remove("l" + layout + "_x");
                json.remove("l" + layout + "_y");
            }
        }
        json.put("lvl", level);
        if (constructing) {
            json.put("const_t", (int) Math.max(0, Math.min(Integer.MAX_VALUE, constructionEnd - nowSeconds)));
        } else {
            json.remove("const_t");
        }
        if (locked) {
            json.put("locked", true);
        } else {
            json.remove("locked");
        }
        if (boosted) {
            long remaining = boostEndSeconds - nowSeconds;
            if (remaining >= 0) {
                json.put("boost_t", (int) Math.min(Integer.MAX_VALUE, remaining));
            } else {
                json.remove("boost_t");
            }
            json.put("boost_endTime", Instant.ofEpochSecond(boostEndSeconds).toString());
        } else {
            json.remove("boost_t");
            json.remove("boost_endTime");
        }
        if (productionResource != null && level >= 0) {
            Map<String, Object> production = new LinkedHashMap<>();
            production.put("t_lastClick", Instant.ofEpochSecond(lastClick).toString());
            json.put("production", production);
            long rate = data.resourcePerHourAt(level);
            if (rate > 0) {
                double seconds = nowSeconds - lastClick;
                if (boosted) {
                    int multiplier = boostMultiplier(gameData);
                    if (boostEndSeconds >= nowSeconds) {
                        seconds *= multiplier;
                    } else {
                        double boostedTime = Math.max(0.0,
                                Math.min(seconds, boostEndSeconds - lastClick));
                        double notBoostedTime = seconds - boostedTime;
                        seconds = boostedTime * multiplier + notBoostedTime;
                    }
                }
                if (resourceFresh) {
                    json.put("res_time", 0);
                } else {
                    double resTime = data.resourceMaxAt(level) / (double) rate * 3600.0 - seconds;
                    json.put("res_time", (int) resTime);
                }
            }
        } else if (productionResource != null) {
            json.remove("production");
            json.remove("res_time");
        }
        if (combat) {
            // Port of CombatComponent.Save (C# Building ctor adds CombatComponent for
            // Damage[0] > 0 or BuildingClass == "Defense").
            json.put("ammo", ammo);
            json.put("attack_mode", attackMode);
            json.put("attack_mode_war", attackModeWar);
            json.put("attack_mode_draft", attackModeDraft);
            json.put("aim_angle", aimAngle);
            json.put("aim_angle_war", aimAngleWar);
        } else if (data.ammoCount() > 0) {
            json.put("ammo", ammo);
        }
        if (!constructing && level >= 0 && data.hasUnitStorage()) {
            // Port of UnitStorageComponent.Save: Army Camps/Spell Forges and the Alliance Castle
            // (bunker, data 1000014) serialize units and storage_type. The castle keeps
            // units: [] and storage_type: 1 even while locked.
            Object units = json.get("units");
            json.put("units", units instanceof List<?> ? units : new ArrayList<>());
            json.put("storage_type", (data.isSpellForge() || data.bunker()) ? 1 : 0);
        } else if (constructing || level < 0) {
            // A building under construction has no active UnitStorageComponent yet (C# creates
            // components only once the building reaches level 0).
            json.remove("units");
            json.remove("storage_type");
        }
        if (isHeroAltar()) {
            // Always deliver the altar active with full/ready health (C# layout has no
            // recovery timer here; 0/false means the hero is available immediately).
            json.put("sleeping", false);
            json.put("hero_health", 0);
            if (heroUpgradeEnd > 0L) {
                Map<String, Object> heroUpgrade = new LinkedHashMap<>();
                heroUpgrade.put("level", heroUpgradeTarget);
                heroUpgrade.put("t", (int) Math.max(0L, Math.min(Integer.MAX_VALUE,
                        heroUpgradeEnd - nowSeconds)));
                json.put("hero_upg", heroUpgrade);
            } else {
                json.remove("hero_upg");
            }
        }
        if (unitUpgradeId > 0) {
            UnitData unit = gameData == null ? null : gameData.unit(unitUpgradeId);
            Map<String, Object> unitUpgrade = new LinkedHashMap<>();
            unitUpgrade.put("unit_type", unit != null && unit.spell() ? 1 : 0);
            unitUpgrade.put("t", (int) Math.max(0, Math.min(Integer.MAX_VALUE,
                    unitUpgradeEnd - nowSeconds)));
            unitUpgrade.put("id", unitUpgradeId);
            json.put("unit_upg", unitUpgrade);
        } else {
            json.remove("unit_upg");
        }
        if (productionQueue != null && ((!constructing && level >= 0) || !productionQueue.isEmpty())) {
            Map<String, Object> unitProd = new LinkedHashMap<>();
            unitProd.put("unit_type", productionQueue.isSpellForge() ? 1 : 0);
            if (productionQueue.hasTimer()) {
                unitProd.put("t", (int) Math.max(0,
                        Math.min(Integer.MAX_VALUE, productionQueue.trainingEnd() - nowSeconds)));
            }
            if (!productionQueue.isEmpty()) {
                List<Object> slots = new ArrayList<>();
                for (ProductionQueue.Slot slot : productionQueue.slots()) {
                    Map<String, Object> slotMap = new LinkedHashMap<>();
                    slotMap.put("id", slot.unitId());
                    slotMap.put("cnt", slot.count());
                    slotMap.put("cooked", 0);
                    slots.add(slotMap);
                }
                unitProd.put("slots", slots);
            }
            json.put("unit_prod", unitProd);
        }
        return json;
    }

    static Long parseDateSeconds(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (!(value instanceof String string) || string.trim().isEmpty()) {
            return null;
        }
        String trimmed = string.trim();
        try {
            return Instant.parse(trimmed).getEpochSecond();
        } catch (DateTimeException ignored) {
            try {
                return OffsetDateTime.parse(trimmed).toInstant().getEpochSecond();
            } catch (DateTimeException ignoredAgain) {
                // Legacy C# Newtonsoft timestamps have no offset (DateTime.Now/UtcNow);
                // treat them as UTC so the server timezone never shifts resource timers.
                try {
                    return java.time.LocalDateTime.parse(trimmed)
                            .toInstant(java.time.ZoneOffset.UTC).getEpochSecond();
                } catch (DateTimeException ignoredThird) {
                    return null;
                }
            }
        }
    }

    static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            return b > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
    }
}
