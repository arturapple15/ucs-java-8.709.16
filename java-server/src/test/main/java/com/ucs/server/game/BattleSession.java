package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.NpcData;
import com.ucs.server.data.GameData.ResourceData;
import com.ucs.server.data.GameData.TownHallData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.AvatarStreamMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * Per-connection battle state: goblin campaign mission or multiplayer (real player / offline bot).
 *
 * <p>Ports the relevant pieces of C# {@code Device.AttackInfo/NpcAttacked/AttackVictim},
 * {@code AttackNpcMessage}, {@code SearchOpponentCommand}, {@code PlaceAttackerCommand},
 * {@code CastSpellCommand}, {@code PlaceHeroCommand} and {@code GoHomeMessage}.</p>
 */
public final class BattleSession {

    private static final Logger LOG = LoggerFactory.getLogger(BattleSession.class);

    public enum Kind { NONE, NPC, MULTIPLAYER, FRIENDLY }

    public record NpcEncounter(int levelId, int index, NpcData npc, String villageJson) {
    }

    public record BattleTarget(
            long userId,
            String name,
            int townHallLevel,
            String region,
            Account account,
            String villageJson,
            long lastTickSaved,
            int shieldTime,
            int protectionTime,
            Map<Integer, Integer> units,
            Map<Integer, Integer> spells,
            Map<Integer, Integer> heroUpgrades,
            Map<Integer, Integer> heroStates,
            Map<Integer, Integer> heroHealth,
            PlayerState realPlayer) {

        /** Backwards-compatible constructor without hero slot maps (empty hero slots). */
        public BattleTarget(long userId, String name, int townHallLevel, String region,
                            Account account, String villageJson, long lastTickSaved,
                            int shieldTime, int protectionTime, Map<Integer, Integer> units,
                            Map<Integer, Integer> spells, PlayerState realPlayer) {
            this(userId, name, townHallLevel, region, account, villageJson, lastTickSaved,
                    shieldTime, protectionTime, units, spells, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                    realPlayer);
        }

        public boolean isRealPlayer() {
            return realPlayer != null;
        }
    }

    public record Outcome(
            boolean hadBattle,
            boolean multiplayer,
            boolean npc,
            boolean win,
            int gold,
            int elixir,
            int darkElixir,
            int trophyDelta,
            int npcIndex,
            int npcStars,
            AvatarStreamMessage.BattleEntry streamEntry) {
    }

    private final PlayerState player;
    private final AccountStore store;
    private final GameData data;
    private final Random random;

    private Kind kind = Kind.NONE;
    private int npcIndex = -1;
    private int npcLevelId = -1;
    private String npcVillageJson;
    private boolean npcAttacked;
    private BattleTarget target;
    private BattleTarget pendingOpponent;
    private final LinkedHashMap<Integer, Integer> deployedUnits = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> deployedSpells = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> deployedHeroes = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> heroAbilities = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> levels = new LinkedHashMap<>();

    public BattleSession(PlayerState player) {
        this(player, null, new Random());
    }

    public BattleSession(PlayerState player, AccountStore store) {
        this(player, store, new Random());
    }

    public BattleSession(PlayerState player, AccountStore store, Random random) {
        this.player = Objects.requireNonNull(player, "player");
        this.store = store;
        this.data = GameData.getDefault();
        this.random = random == null ? new Random() : random;
    }

    public synchronized Kind kind() {
        return kind;
    }

    public synchronized boolean isActive() {
        return kind != Kind.NONE;
    }

    public synchronized boolean npcAttacked() {
        return npcAttacked;
    }

    public synchronized int npcIndex() {
        return npcIndex;
    }

    public synchronized BattleTarget target() {
        return target;
    }

    public synchronized Map<Integer, Integer> deployedUnits() {
        return new LinkedHashMap<>(deployedUnits);
    }

    public synchronized Map<Integer, Integer> deployedSpells() {
        return new LinkedHashMap<>(deployedSpells);
    }

    public synchronized Map<Integer, Integer> deployedHeroes() {
        return new LinkedHashMap<>(deployedHeroes);
    }

    public synchronized Map<Integer, Integer> heroAbilities() {
        return new LinkedHashMap<>(heroAbilities);
    }

    public synchronized void reset() {
        // 8.709.16 has no persisted hero recovery timer in this server: after every battle
        // (or cancelled battle) return deployed heroes to active state (state 3, health 0).
        for (Integer heroId : deployedHeroes.keySet()) {
            player.ensureHero(heroId);
            player.setHeroState(heroId, PlayerState.HERO_STATE_READY);
            player.restoreHeroFullHealth(heroId);
        }
        kind = Kind.NONE;
        npcIndex = -1;
        npcLevelId = -1;
        npcVillageJson = null;
        npcAttacked = false;
        target = null;
        pendingOpponent = null;
        deployedUnits.clear();
        deployedSpells.clear();
        deployedHeroes.clear();
        heroAbilities.clear();
        levels.clear();
    }

    /** Handles {@code 14134 AttackNpcMessage}: validates the mission and loads its map JSON. */
    public synchronized NpcEncounter startNpc(int levelId) {
        if (isActive()) {
            return null;
        }
        int index = NpcCampaign.indexForLevelId(levelId);
        if (index < 0 || index >= data.npcCount()) {
            return null;
        }
        NpcData npc = data.npc(index);
        String villageJson = NpcCampaign.levelJson(index, data);
        if (npc == null || villageJson == null) {
            return null;
        }
        reset();
        kind = Kind.NPC;
        npcIndex = index;
        npcLevelId = levelId;
        npcVillageJson = villageJson;
        npcAttacked = false;
        // C# AttackNpcMessage sets TutorialStepsCount = 10 only after NpcDataMessage has been
        // sent, so the 24133 payload still carries the pre-attack tutorial step count.
        return new NpcEncounter(levelId, index, npc, villageJson);
    }

    /** Handles command 700 SearchOpponentCommand: pays the attack cost and picks a target. */
    public synchronized BattleTarget searchOpponent() {
        if (isActive()) {
            reset();
        }
        TownHallData townHall = data.townHall(player.account().townHallLevel());
        if (townHall != null && townHall.attackCost() > 0) {
            ResourceData gold = data.resourceByName("Gold");
            player.setResourceCount(gold, Math.max(0, player.resourceCount(gold) - townHall.attackCost()));
        }
        reset();
        BattleTarget selected = selectTarget();
        kind = Kind.MULTIPLAYER;
        target = selected;
        pendingOpponent = selected;
        return selected;
    }

    public synchronized BattleTarget takeFoundOpponent() {
        BattleTarget found = pendingOpponent;
        pendingOpponent = null;
        return found;
    }

    private BattleTarget selectTarget() {
        if (store != null) {
            List<PlayerState> candidates = new ArrayList<>(store.matchmakingCandidates(player));
            // Real stored players within the Town Hall window are picked with ~30% probability;
            // otherwise a procedural base is generated for the attacker's Town Hall range.
            if (!candidates.isEmpty() && random.nextInt(100) < 30) {
                PlayerState victim = candidates.get(random.nextInt(candidates.size()));
                synchronized (victim) {
                    victim.village().tick();
                    victim.refreshShieldTimes(victim.village().lastTickSaved());
                    Account victimAccount = victim.account();
                    return new BattleTarget(
                            victimAccount.userId(),
                            victimAccount.name(),
                            victimAccount.townHallLevel(),
                            victimAccount.region(),
                            victimAccount,
                            victim.village().toJson(),
                            victim.village().lastTickSaved(),
                            victim.shieldTime(),
                            victim.protectionTime(),
                            victim.units(),
                            victim.spells(),
                            victim.heroUpgrades(),
                            victim.heroStates(),
                            victim.heroHealth(),
                            victim);
                }
            }
        }
        return proceduralTarget();
    }

    private BattleTarget proceduralTarget() {
        Account attacker = player.account();
        ProceduralBaseGenerator.GeneratedBase generated = ProceduralBaseGenerator.generateForAttacker(
                attacker.townHallLevel(), attacker.userId(), attacker.trophies(), random);
        Account owner = generated.account();
        long lastTick = Instant.now().getEpochSecond();
        return new BattleTarget(owner.userId(), owner.name(), owner.townHallLevel(), owner.region(),
                owner, generated.villageJson(), lastTick, 0, 0, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), null);
    }

    /**
     * Starts a friendly challenge battle (command 574 + 14120) against a clanmate's base.
     * Nothing is consumed or rewarded; the battle only exists to return home cleanly via 14101.
     */
    public synchronized BattleTarget startFriendly(PlayerState owner, int layoutId) {
        if (owner == null) {
            return null;
        }
        reset();
        synchronized (owner) {
            owner.village().tick();
            owner.refreshShieldTimes(owner.village().lastTickSaved());
            Account ownerAccount = owner.account();
            String villageJson = layoutId >= 0 && layoutId <= 5
                    ? owner.village().toJsonForLayout(layoutId)
                    : owner.village().toJson();
            BattleTarget snapshot = new BattleTarget(
                    ownerAccount.userId(),
                    ownerAccount.name(),
                    ownerAccount.townHallLevel(),
                    ownerAccount.region(),
                    ownerAccount,
                    villageJson,
                    owner.village().lastTickSaved(),
                    owner.shieldTime(),
                    owner.protectionTime(),
                    owner.units(),
                    owner.spells(),
                    owner.heroUpgrades(),
                    owner.heroStates(),
                    owner.heroHealth(),
                    owner);
            kind = Kind.FRIENDLY;
            target = snapshot;
            pendingOpponent = null;
            return snapshot;
        }
    }

    /** Command 600 PlaceAttackerCommand: consumes one troop (or deploys a hero) and records it. */
    public synchronized void placeAttacker(int unitId) {
        defaultToMultiplayer();
        if (kind == Kind.NPC) {
            npcAttacked = true;
        }
        if (isHeroUnit(unitId)) {
            deployHero(unitId, "600 PlaceAttacker");
            return;
        }
        deployedUnits.merge(unitId, 1, Integer::sum);
        levels.putIfAbsent(unitId, player.unitUpgradeLevel(unitId));
        int consumed = kind == Kind.FRIENDLY ? 0 : player.consumeTroop(unitId, 1);
        LOG.info("600 PlaceAttacker: userId={}, kind={}, unitId={}, consumed={}, remaining={}, deployed={}",
                player.account().userId(), kind, unitId, consumed, player.unitCount(unitId),
                deployedUnits.get(unitId));
    }

    /** Command 604 CastSpellCommand: consumes one spell, or records a hero ability activation. */
    public synchronized void castSpell(int spellId) {
        defaultToMultiplayer();
        if (kind == Kind.NPC) {
            npcAttacked = true;
        }
        boolean heroAbility = isHeroAbility(spellId);
        deployedSpells.merge(spellId, 1, Integer::sum);
        levels.putIfAbsent(spellId, heroAbility ? 0 : player.spellUpgradeLevel(spellId));
        if (heroAbility) {
            heroAbilities.merge(spellId, 1, Integer::sum);
            // Hero abilities are part of the deployed hero, not a consumable trained spell.
            LOG.info("604 CastSpell hero ability: userId={}, kind={}, abilityId={}, count={}",
                    player.account().userId(), kind, spellId, heroAbilities.get(spellId));
            return;
        }
        int consumed = kind == Kind.FRIENDLY ? 0 : player.consumeSpell(spellId, 1);
        LOG.info("604 CastSpell: userId={}, kind={}, spellId={}, consumed={}, remaining={}, deployed={}",
                player.account().userId(), kind, spellId, consumed, player.spellCount(spellId),
                deployedSpells.get(spellId));
    }

    /** Command 605 PlaceHeroCommand. */
    public synchronized void placeHero(int heroId) {
        defaultToMultiplayer();
        if (kind == Kind.NPC) {
            npcAttacked = true;
        }
        if (isHeroUnit(heroId)) {
            deployHero(heroId, "605 PlaceHero");
            return;
        }
        deployedUnits.merge(heroId, 1, Integer::sum);
        levels.putIfAbsent(heroId, 0);
        LOG.info("605 PlaceHero: userId={}, kind={}, heroId={}, deployed={}",
                player.account().userId(), kind, heroId, deployedUnits.get(heroId));
    }

    private static boolean isHeroUnit(int id) {
        return GameData.isHeroGlobalId(id);
    }

    private boolean isHeroAbility(int id) {
        if (GameData.isHeroGlobalId(id)) {
            return true;
        }
        GameData.UnitData unit = data.unit(id);
        // Unknown ids / non-spell combat items (for example hero ability spells) never consume
        // from the trained spell inventory.
        return unit == null || !unit.spell();
    }

    private void deployHero(int heroId, String source) {
        player.ensureHero(heroId);
        player.setHeroState(heroId, PlayerState.HERO_STATE_READY);
        player.restoreHeroFullHealth(heroId);
        deployedHeroes.merge(heroId, 1, Integer::sum);
        deployedUnits.merge(heroId, 1, Integer::sum);
        levels.put(heroId, player.heroUpgradeLevel(heroId));
        LOG.info("{} hero deploy: userId={}, kind={}, heroId={}, level={}, consumedTroops=0, deployed={}",
                source, player.account().userId(), kind, heroId,
                player.heroUpgradeLevel(heroId), deployedUnits.get(heroId));
    }

    /** Command 601 PlaceAllianceTroopsCommand. */
    public synchronized void placeAllianceTroops() {
        defaultToMultiplayer();
        // The server does not implement clan castles yet; nothing beyond the mode switch.
        LOG.info("601 PlaceAllianceTroops: userId={}, kind={}", player.account().userId(), kind);
    }

    private void defaultToMultiplayer() {
        if (kind == Kind.NONE) {
            kind = Kind.MULTIPLAYER;
        }
    }

    /** Handles {@code 14101 GoHomeMessage} with state 0: applies loot, stars and trophies. */
    public synchronized Outcome finishAndReset() {
        Kind finishedKind = kind;
        if (finishedKind == Kind.NONE) {
            reset();
            return new Outcome(false, false, false, false, 0, 0, 0, 0, -1, 0, null);
        }

        Outcome outcome;
        if (finishedKind == Kind.NPC) {
            outcome = finishNpc();
        } else if (finishedKind == Kind.FRIENDLY) {
            // Friendly Challenge: no loot, no trophies, no army loss and no battle stream entry.
            outcome = new Outcome(true, false, false, false, 0, 0, 0, 0, -1, 0, null);
        } else {
            outcome = finishMultiplayer();
        }
        reset();
        return outcome;
    }

    private Outcome finishNpc() {
        int index = npcIndex;
        if (!npcAttacked || index < 0) {
            int stars = player.npcProgress(index).stars();
            return new Outcome(true, false, true, false, 0, 0, 0, 0, index, stars, null);
        }
        ResourceData goldResource = data.resourceByName("Gold");
        ResourceData elixirResource = data.resourceByName("Elixir");
        NpcData npc = data.npc(index);
        int gold;
        int elixir;
        if (npc != null) {
            gold = Math.max(0, npc.gold());
            elixir = Math.max(0, npc.elixir());
        } else {
            gold = Math.min(800_000, player.resourceCap(goldResource));
            elixir = Math.min(800_000, player.resourceCap(elixirResource));
        }
        // C# GoHomeMessage.ResourcesNpc explicitly caps at GetResourceCap; addResourceClipped
        // also caps when the balance is already exactly at ResourceMax.
        int addedGold = player.addResourceClipped(goldResource, gold);
        int addedElixir = player.addResourceClipped(elixirResource, elixir);
        player.recordAchievementAction("loot", "Gold", addedGold, data);
        player.recordAchievementAction("loot", "Elixir", addedElixir, data);
        player.recordNpcVictory(index, gold, elixir);
        player.syncAchievements(data);
        // C# GoHomeMessage.ResourcesNpc only updates stars and resources; it does not touch
        // experience or the NpcLootedGold/Elixir lists.
        return new Outcome(true, false, true, true, gold, elixir, 0, 0, index, 3, null);
    }

    private Outcome finishMultiplayer() {
        // A single deployed unit type can be a zero-star raid (the client does not send the star
        // count in 14101), so only 2+ distinct deployed unit types count as a victory. When
        // stars == 0 the battle is a loss with the normal negative trophy delta.
        int stars = deployedUnits.size() > 1 ? 3 : 0;
        boolean win = stars > 0;
        if (win) {
            player.recordAttackWin();
        } else {
            player.recordAttackLoss();
        }

        BattleTarget victim = target;
        int gold = 0;
        int elixir = 0;
        int darkElixir = 0;
        int oldAttackerScore = player.account().trophies();
        int oldDefenderScore = 0;
        int trophyDelta = 0;
        AvatarStreamMessage.BattleEntry streamEntry = null;

        if (victim != null) {
            oldDefenderScore = victim.account().trophies();
            Account victimAccount = victim.account();
            if (win) {
                TownHallData townHall = data.townHall(victim.townHallLevel());
                int percentage = townHall != null ? townHall.resourceStorageLootPercentage() : 20;
                int cap = townHall != null ? townHall.resourceStorageLootCap() : 200_000;
                int darkPercentage = townHall != null ? townHall.darkElixirStorageLootPercentage() : 6;
                int darkCap = townHall != null ? townHall.darkElixirStorageLootCap() : 2_000;
                gold = lootFrom(victimAccount.gold(), percentage, cap);
                elixir = lootFrom(victimAccount.elixir(), percentage, cap);
                if (victim.townHallLevel() >= 6) {
                    darkElixir = lootFrom(victimAccount.darkElixir(), darkPercentage, darkCap);
                }
                // C# GoHomeMessage.ResourcesMultiplayer caps each resource at GetResourceCap.
                int addedGold = player.addResourceClipped(data.resourceByName("Gold"), gold);
                int addedElixir = player.addResourceClipped(data.resourceByName("Elixir"), elixir);
                int addedDark = player.addResourceClipped(data.resourceByName("DarkElixir"), darkElixir);
                player.recordAchievementAction("loot", "Gold", addedGold, data);
                player.recordAchievementAction("loot", "Elixir", addedElixir, data);
                player.recordAchievementAction("loot", "DarkElixir", addedDark, data);

                int newAttackerScore = calculateNewRating(true, oldAttackerScore, oldDefenderScore, 60);
                trophyDelta = newAttackerScore - oldAttackerScore;
                player.setTrophies(newAttackerScore);
                if (victim.realPlayer() != null) {
                    synchronized (victim.realPlayer()) {
                        victim.realPlayer().setTrophies(oldDefenderScore - trophyDelta);
                    }
                }
            } else {
                int newDefenderScore = calculateNewRating(true, oldDefenderScore, oldAttackerScore, 40);
                int score = newDefenderScore - oldDefenderScore;
                int newAttackerScore = Math.max(0, oldAttackerScore - score);
                trophyDelta = newAttackerScore - oldAttackerScore;
                player.setTrophies(newAttackerScore);
                if (victim.realPlayer() != null) {
                    synchronized (victim.realPlayer()) {
                        victim.realPlayer().setTrophies(newDefenderScore);
                        victim.realPlayer().recordDefenseWon();
                    }
                }
            }
            // C# ResourcesMultiplayer appends this result to both battle logs and
            // GoHomeMessage immediately sends AvatarStreamMessage(update=false) for it.
            String resultJson = battleResultJson(win, stars, gold, elixir, darkElixir,
                    oldAttackerScore, oldDefenderScore, trophyDelta, victim.userId());
            long nowSeconds = System.currentTimeMillis() / 1000L;
            int victimLevel = Math.max(1, victimAccount.avatarLevel());
            PlayerState.StreamEntry storedAttacker = player.addStreamEntry(
                    PlayerState.StreamEntry.battle(PlayerState.STREAM_TYPE_ATTACKED,
                            victim.userId(), victim.name(), victimLevel, resultJson, nowSeconds));
            streamEntry = AvatarStreamMessage.BattleEntry.attacked(
                    storedAttacker.id(),
                    victim.userId(),
                    victim.name(),
                    victimLevel,
                    resultJson);
            if (victim.realPlayer() != null) {
                PlayerState victimState = victim.realPlayer();
                Account attackerAccount = player.account();
                synchronized (victimState) {
                    victimState.addStreamEntry(PlayerState.StreamEntry.battle(
                            PlayerState.STREAM_TYPE_DEFENDED,
                            attackerAccount.userId(),
                            attackerAccount.name(),
                            Math.max(1, attackerAccount.avatarLevel()),
                            resultJson,
                            nowSeconds));
                }
                if (store != null) {
                    store.savePlayerNow(victimState);
                }
            }
        }
        player.syncAchievements(data);
        // C# GoHomeMessage.ResourcesMultiplayer does not modify avatar experience.
        return new Outcome(true, true, false, win, gold, elixir, darkElixir, trophyDelta, -1, 0,
                streamEntry);
    }

    /**
     * Builds the compact {@code battleResult["result"]} JSON that C# stores in both battle logs
     * and encodes inside {@code AvatarStreamMessage} entry strings.
     */
    private String battleResultJson(boolean win, int stars, int gold, int elixir, int darkElixir,
                                    int oldAttackerScore, int oldDefenderScore, int trophyDelta,
                                    long victimId) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Object> loot = new ArrayList<>();
        loot.add(com.ucs.server.util.Compat.listOf(3_000_001, gold));
        loot.add(com.ucs.server.util.Compat.listOf(3_000_002, elixir));
        loot.add(com.ucs.server.util.Compat.listOf(3_000_003, darkElixir));
        result.put("loot", loot);
        result.put("availableLoot", new ArrayList<>());
        result.put("units", slotPairs(deployedUnits));
        result.put("spells", slotPairs(deployedSpells));
        result.put("levels", slotPairs(levels));

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("townhallDestroyed", win);
        stats.put("battleEnded", true);
        stats.put("allianceUsed", false);
        stats.put("destructionPercentage", win ? 100 : 0);
        stats.put("battleTime", win ? 180 : 10);
        stats.put("originalAttackerScore", oldAttackerScore);
        stats.put("attackerScore", trophyDelta);
        stats.put("originalDefenderScore", oldDefenderScore);
        stats.put("defenderScore", -trophyDelta);
        stats.put("attackerStars", win ? stars : 0);
        stats.put("homeID", com.ucs.server.util.Compat.listOf(0, victimId));
        stats.put("deployedHousingSpace", 120);
        stats.put("armyDeploymentPercentage", 75);
        result.put("stats", stats);
        return Json.stringify(result);
    }

    private static List<Object> slotPairs(Map<Integer, Integer> values) {
        List<Object> pairs = new ArrayList<>(values.size());
        for (Map.Entry<Integer, Integer> entry : values.entrySet()) {
            pairs.add(com.ucs.server.util.Compat.listOf(entry.getKey(), entry.getValue()));
        }
        return pairs;
    }

    private static int lootFrom(int available, int percentage, int cap) {
        if (available <= 0 || percentage <= 0 || cap <= 0) {
            return 0;
        }
        long raw = (long) available * percentage / 100L;
        return (int) Math.min(cap, raw);
    }

    /**
     * Simplified port of C# {@code LogicELOMath.CalculateNewRating}: expected score derived from
     * the rating difference, returning the new rating for the attacker.
     */
    static int calculateNewRating(boolean gain, int attackerScore, int defenderScore, int multiplier) {
        double expected = 10_000.0 / (1.0 + Math.pow(10.0, (defenderScore - attackerScore) / 400.0));
        int winChance = (int) Math.round(expected);
        winChance = Math.max(0, Math.min(10_000, winChance));
        return attackerScore + multiplier * ((gain ? 10_000 : 0) - winChance) / 10_000;
    }
}
