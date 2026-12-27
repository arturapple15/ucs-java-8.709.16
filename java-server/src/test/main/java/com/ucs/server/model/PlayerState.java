package com.ucs.server.model;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.ResourceData;
import com.ucs.server.data.GameData.ShieldData;
import com.ucs.server.game.Building;
import com.ucs.server.game.Village;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Mutable per-account game state: the profile snapshot ({@link Account}) and the village.
 *
 * <p>{@link Account} remains an immutable record; every mutation replaces it through one of its
 * {@code with...} helpers so existing snapshot/encoder code keeps working. {@link #dirty()}
 * tracks unsaved changes for the periodic disk writer.</p>
 */
public final class PlayerState {

    public static final int DEFAULT_NAME_CHANGES_LEFT = 2;
    public static final int LOADED_NAME_CHANGES_LEFT = 0xFF;

    /** ClientAvatar hero_state value for an active/ready hero (C# FinishConstruction/FinishUpgrading). */
    public static final int HERO_STATE_READY = 3;
    /** ClientAvatar hero_health value for full/ready health (C# SetHeroHealth(hd, 0)). */
    public static final int HERO_HEALTH_READY = 0;

    public static final int GOLD_CAP = 10_000_000;
    public static final int ELIXIR_CAP = 10_000_000;
    public static final int DARK_ELIXIR_CAP = 200_000;
    public static final int WAR_GOLD_CAP = 2_000_000;
    public static final int WAR_ELIXIR_CAP = 2_000_000;
    public static final int WAR_DARK_ELIXIR_CAP = 10_000;

    /** Goblin campaign progression for one mission index. */
    public record NpcProgress(int stars, int lootedGold, int lootedElixir) {
        public static final NpcProgress EMPTY = new NpcProgress(0, 0, 0);
    }

    /**
     * Persisted shield/guard state, mirroring {@code ClientAvatar.cs} fields
     * {@code m_vShieldTime}, {@code m_vShieldTimeValue}, {@code mv_ShieldTimeStamp},
     * {@code m_vProtectionTime}, {@code m_vProtectionTimeValue} and
     * {@code m_vProtectionTimeStamp}.
     */
    public record ShieldState(int shieldTime, int shieldTimeValue, long shieldTimestamp,
                              int protectionTime, int protectionTimeValue,
                              long protectionTimestamp) {
        public static final ShieldState EMPTY = new ShieldState(0, 0, 0L, 0, 0, 0L);
    }

    /** One troop stack donated to this player's Clan Castle. */
    public record AllianceUnit(long donorId, int troopId, int count, int level) {
    }

    public static final int MAX_STREAM_ENTRIES = 30;
    public static final int STREAM_TYPE_DEFENDED = 2;
    public static final int STREAM_TYPE_ALLIANCE_DECLINE = 3;
    public static final int STREAM_TYPE_ALLIANCE_INVITE = 4;
    public static final int STREAM_TYPE_ALLIANCE_KICK = 5;
    public static final int STREAM_TYPE_ALLIANCE_MAIL = 6;
    public static final int STREAM_TYPE_ATTACKED = 7;

    /**
     * One persisted Avatar Stream entry (battle log entry, alliance invite/decline/kick or
     * clan mail). The fields mirror the C# {@code AvatarStreamEntry} hierarchy so the encoder
     * can render every entry type from a single model.
     */
    public record StreamEntry(
            int type,
            long id,
            long senderId,
            String senderName,
            int senderLevel,
            int senderLeagueId,
            long timestampSeconds,
            int isNew,
            String resultJson,
            long allianceId,
            String allianceName,
            int allianceBadgeId,
            int allianceLevel,
            long senderUserId,
            String message) {

        public StreamEntry {
            senderName = senderName == null ? "" : senderName;
            resultJson = resultJson == null ? "" : resultJson;
            allianceName = allianceName == null ? "" : allianceName;
            message = message == null ? "" : message;
        }

        public StreamEntry withId(long newId) {
            return new StreamEntry(type, newId, senderId, senderName, senderLevel, senderLeagueId,
                    timestampSeconds, isNew, resultJson, allianceId, allianceName, allianceBadgeId,
                    allianceLevel, senderUserId, message);
        }

        public StreamEntry withIsNew(int newIsNew) {
            return new StreamEntry(type, id, senderId, senderName, senderLevel, senderLeagueId,
                    timestampSeconds, newIsNew, resultJson, allianceId, allianceName,
                    allianceBadgeId, allianceLevel, senderUserId, message);
        }

        public static StreamEntry battle(int type, long opponentId, String opponentName,
                                         int opponentLevel, String resultJson, long timestampSeconds) {
            return new StreamEntry(type, 0L, opponentId, opponentName, opponentLevel, 0,
                    timestampSeconds, 2, resultJson, 0L, "", 0, 0, 0L, "");
        }

        public static StreamEntry allianceInvite(long inviterId, String inviterName,
                                                 int inviterLevel, int inviterLeagueId,
                                                 long allianceId, String allianceName,
                                                 int allianceBadgeId, int allianceLevel,
                                                 long timestampSeconds) {
            return new StreamEntry(STREAM_TYPE_ALLIANCE_INVITE, 0L, inviterId, inviterName,
                    inviterLevel, inviterLeagueId, timestampSeconds, 2, "", allianceId,
                    allianceName, allianceBadgeId, allianceLevel, inviterId, "");
        }

        public static StreamEntry allianceDecline(long senderId, String senderName,
                                                  int senderLevel, int senderLeagueId,
                                                  long allianceId, String allianceName,
                                                  int allianceBadgeId, int allianceLevel,
                                                  long timestampSeconds) {
            return new StreamEntry(STREAM_TYPE_ALLIANCE_DECLINE, 0L, senderId, senderName,
                    senderLevel, senderLeagueId, timestampSeconds, 2, "", allianceId,
                    allianceName, allianceBadgeId, allianceLevel, senderId, "");
        }

        public static StreamEntry allianceKick(long senderId, String senderName,
                                               int senderLevel, int senderLeagueId,
                                               long allianceId, String allianceName,
                                               int allianceBadgeId, String message,
                                               long timestampSeconds) {
            return new StreamEntry(STREAM_TYPE_ALLIANCE_KICK, 0L, senderId, senderName,
                    senderLevel, senderLeagueId, timestampSeconds, 2, "", allianceId,
                    allianceName, allianceBadgeId, 0, senderId, message);
        }

        public static StreamEntry allianceMail(long senderId, String senderName,
                                               int senderLevel, int senderLeagueId,
                                               long allianceId, String allianceName,
                                               int allianceBadgeId, String message,
                                               long timestampSeconds) {
            return new StreamEntry(STREAM_TYPE_ALLIANCE_MAIL, 0L, senderId, senderName,
                    senderLevel, senderLeagueId, timestampSeconds, 2, "", allianceId,
                    allianceName, allianceBadgeId, 0, senderId, message);
        }
    }

    private Account account;
    private final Village village;
    private final LinkedHashMap<Integer, Integer> troopCounts = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> spellCounts = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> unitUpgradeLevels = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> spellUpgradeLevels = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> heroUpgradeLevels = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> heroStates = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Integer> heroHealth = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, NpcProgress> npcProgress = new LinkedHashMap<>();
    private final LinkedHashSet<Integer> claimedAchievements = new LinkedHashSet<>();
    private final LinkedHashMap<Integer, Integer> achievementProgress = new LinkedHashMap<>();
    private final List<AllianceUnit> allianceUnits = new ArrayList<>();
    private final LinkedHashSet<Long> bookmarkedClans = new LinkedHashSet<>();
    private final LinkedHashSet<Long> friends = new LinkedHashSet<>();
    private final LinkedHashSet<Long> incomingFriendRequests = new LinkedHashSet<>();
    private final LinkedHashSet<Long> outgoingFriendRequests = new LinkedHashSet<>();
    private final List<StreamEntry> streamEntries = new ArrayList<>();
    private long nextStreamEntryId = 1L;
    private int nameChangesLeft;
    private int shieldTime;
    private int shieldTimeValue;
    private long shieldTimestamp;
    private int protectionTime;
    private int protectionTimeValue;
    private long protectionTimestamp;
    private boolean androidClient;
    private volatile boolean dirty;

    private PlayerState(Account account, Map<String, Object> villageJson, GameData gameData,
                        LongSupplier clock, int nameChangesLeft,
                        Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                        Map<Integer, NpcProgress> npcProgress,
                        Set<Integer> claimedAchievements, ShieldState shieldState,
                        Map<Integer, Integer> achievementProgress,
                        List<AllianceUnit> allianceUnits,
                        Set<Long> friends,
                        Set<Long> incomingFriendRequests,
                        Set<Long> outgoingFriendRequests,
                        List<StreamEntry> streamEntries,
                        Map<Integer, Integer> unitUpgrades,
                        Map<Integer, Integer> spellUpgrades,
                        Map<Integer, Integer> heroUpgrades,
                        Map<Integer, Integer> heroStateValues,
                        Map<Integer, Integer> heroHealthValues,
                        long lastTickSavedSeconds) {
        boolean leagueNormalized = false;
        if (account.leagueId() == 0) {
            int derivedLeague = Account.leagueForTrophies(account.trophies());
            if (derivedLeague != 0) {
                account = account.withLeagueId(derivedLeague);
                leagueNormalized = true;
            }
        }
        this.account = Objects.requireNonNull(account, "account");
        ShieldState shield = shieldState == null ? ShieldState.EMPTY : shieldState;
        this.shieldTime = Math.max(0, shield.shieldTime());
        this.shieldTimeValue = Math.max(0, shield.shieldTimeValue());
        this.shieldTimestamp = Math.max(0L, shield.shieldTimestamp());
        this.protectionTime = Math.max(0, shield.protectionTime());
        this.protectionTimeValue = Math.max(0, shield.protectionTimeValue());
        this.protectionTimestamp = Math.max(0L, shield.protectionTimestamp());
        boolean experienceNormalized = normalizeExperience(gameData);
        boolean resourcesNormalized = normalizeResources();
        this.nameChangesLeft = Math.max(0, nameChangesLeft);
        putPositive(troopCounts, troops);
        putPositive(spellCounts, spells);
        putPositive(unitUpgradeLevels, unitUpgrades);
        putPositive(spellUpgradeLevels, spellUpgrades);
        putHeroValues(this.heroUpgradeLevels, heroUpgrades);
        putHeroValues(this.heroStates, heroStateValues);
        putHeroValues(this.heroHealth, heroHealthValues);
        boolean upgradesNormalized = normalizeUpgrades(gameData);
        boolean healthNormalized = false;
        // C# ConstructionItem.FinishConstruction calls ClientAvatar.SetHeroHealth(hd, 0) and
        // the reference server never writes any other value. For the 8.709.16 client a
        // non-zero ClientAvatar HeroHealth is a recovery timer, so legacy saves written with
        // heroes.csv Hitpoints (1742/725/1000) make the hero look like it is resting on every
        // login. Normalize every hero health slot back to 0 (full / ready), as in C#.
        for (Integer heroId : new ArrayList<>(this.heroHealth.keySet())) {
            Integer value = this.heroHealth.get(heroId);
            if (value == null || value != HERO_HEALTH_READY) {
                this.heroHealth.put(heroId, HERO_HEALTH_READY);
                healthNormalized = true;
            }
        }
        // 8.709.16: an active hero must be state 3 in ClientAvatar HeroStates. Legacy saves
        // written with 0/1/2 (upgrading / healing / sleeping guard mode) make the client
        // treat the hero as resting; C# ToggleHeroSleepCommand is a no-op, so normalize every
        // stored state to ready (3).
        boolean statesNormalized = false;
        for (Map.Entry<Integer, Integer> entry : this.heroStates.entrySet()) {
            if (entry.getValue() == null || entry.getValue() != HERO_STATE_READY) {
                entry.setValue(HERO_STATE_READY);
                statesNormalized = true;
            }
        }
        putPositiveNpc(this.npcProgress, npcProgress);
        if (claimedAchievements != null) {
            for (Integer id : claimedAchievements) {
                if (id != null && id >= 0) {
                    this.claimedAchievements.add(id);
                }
            }
        }
        if (achievementProgress != null) {
            for (Map.Entry<Integer, Integer> entry : achievementProgress.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    this.achievementProgress.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (allianceUnits != null) {
            for (AllianceUnit unit : allianceUnits) {
                if (unit != null && unit.troopId() > 0 && unit.count() > 0) {
                    this.allianceUnits.add(unit);
                }
            }
        }
        putFriendIds(this.friends, friends, account.userId());
        putFriendIds(this.incomingFriendRequests, incomingFriendRequests, account.userId());
        putFriendIds(this.outgoingFriendRequests, outgoingFriendRequests, account.userId());
        if (streamEntries != null) {
            for (StreamEntry entry : streamEntries) {
                if (entry == null) {
                    continue;
                }
                StreamEntry assigned = entry.id() > 0 ? entry : entry.withId(nextStreamEntryId);
                if (assigned.id() >= nextStreamEntryId) {
                    nextStreamEntryId = assigned.id() + 1;
                }
                this.streamEntries.add(assigned);
            }
            while (this.streamEntries.size() > MAX_STREAM_ENTRIES) {
                this.streamEntries.remove(0);
            }
        }
        this.village = Village.fromJson(villageJson, gameData, this, clock, lastTickSavedSeconds);
        this.dirty = experienceNormalized || resourcesNormalized || upgradesNormalized
                || healthNormalized || statesNormalized || leagueNormalized;
    }

    /**
     * Repairs upgrade maps from older saves:
     * - hero upgrade levels were once written under the altar building id (1000022/25/30/33)
     *   in unit_upgrades; migrate them to hero_upgrades (28000000+) and remove them;
     * - unit_upgrades may only contain character ids (4000000+) and spell_upgrades only spell
     *   ids (26000000+). Invalid ids in ClientAvatar DataSlots make the native client crash
     *   on base/battle UI (barracks, hero panel, battle deployment bar).
     */
    private boolean normalizeUpgrades(GameData gameData) {
        boolean changed = false;
        int[] legacyAltars = {1_000_022, 1_000_025, 1_000_030, 1_000_033};
        for (int altarId : legacyAltars) {
            Integer legacyLevel = unitUpgradeLevels.remove(altarId);
            if (legacyLevel != null) {
                changed = true;
                int heroId = GameData.heroIdForAltarData(altarId);
                if (heroId > 0 && legacyLevel > 0
                        && legacyLevel > heroUpgradeLevels.getOrDefault(heroId, 0)) {
                    heroUpgradeLevels.put(heroId, legacyLevel);
                }
            }
        }
        var unitIt = unitUpgradeLevels.entrySet().iterator();
        while (unitIt.hasNext()) {
            Map.Entry<Integer, Integer> entry = unitIt.next();
            GameData.UnitData unit = gameData == null ? null : gameData.unit(entry.getKey());
            boolean valid = unit != null ? !unit.spell()
                    : (entry.getKey() >= 4_000_000 && entry.getKey() < 5_000_000);
            if (!valid) {
                unitIt.remove();
                changed = true;
            }
        }
        var spellIt = spellUpgradeLevels.entrySet().iterator();
        while (spellIt.hasNext()) {
            Map.Entry<Integer, Integer> entry = spellIt.next();
            GameData.UnitData unit = gameData == null ? null : gameData.unit(entry.getKey());
            boolean valid = unit != null ? unit.spell()
                    : (entry.getKey() >= 26_000_000 && entry.getKey() < 27_000_000);
            if (!valid) {
                spellIt.remove();
                changed = true;
            }
        }
        return changed;
    }

    /**
     * Repairs saves that exceeded storage capacity (for example 10,001,000 gold caused by the
     * old GoHome reward path). The client never holds more than ResourceMax, so clamp on load.
     */
    private boolean normalizeResources() {
        int gold = Math.max(0, Math.min(GOLD_CAP, account.gold()));
        int elixir = Math.max(0, Math.min(ELIXIR_CAP, account.elixir()));
        int darkElixir = Math.max(0, Math.min(DARK_ELIXIR_CAP, account.darkElixir()));
        if (gold != account.gold() || elixir != account.elixir()
                || darkElixir != account.darkElixir()) {
            account = account.withResources(gold, elixir, darkElixir);
            return true;
        }
        return false;
    }

    /**
     * Repairs saves produced by the old single-level {@code AddExperience}: an account could end
     * up with {@code experience >= experienceForLevel(avatarLevel)} (for example level 11 with
     * 2160 XP while the level 11 cap is 500). The client expects a valid level/XP pair in
     * ClientAvatar, so normalize by leveling up until the experience fits the current level.
     */
    private boolean normalizeExperience(GameData gameData) {
        int level = account.avatarLevel();
        int experience = account.experience();
        boolean changed = false;
        int maxLevel = gameData.maxExperienceLevel();
        for (int guard = 0; guard < 100_000; guard++) {
            int cap = gameData.experienceForLevel(level);
            if (experience < cap) {
                break;
            }
            if (level >= maxLevel || !gameData.hasExperienceLevel(level + 1)) {
                experience = 0;
                changed = true;
                break;
            }
            experience -= cap;
            level++;
            changed = true;
        }
        if (level != account.avatarLevel() || experience != account.experience()) {
            account = account.withAvatarProgress(level, experience);
            return true;
        }
        return changed;
    }

    public static PlayerState starter(Account account, String villageJson, GameData gameData, LongSupplier clock) {
        return new PlayerState(account, com.ucs.server.json.Json.parseObject(villageJson), gameData, clock,
                DEFAULT_NAME_CHANGES_LEFT, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.setOf(), ShieldState.EMPTY,
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.listOf(), com.ucs.server.util.Compat.setOf(), com.ucs.server.util.Compat.setOf(), com.ucs.server.util.Compat.setOf(), com.ucs.server.util.Compat.listOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), clock.getAsLong());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.setOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.setOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, com.ucs.server.util.Compat.setOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, claimedAchievements, ShieldState.EMPTY);
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements, ShieldState shieldState) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, claimedAchievements, shieldState, com.ucs.server.util.Compat.mapOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements, ShieldState shieldState,
                                   Map<Integer, Integer> achievementProgress) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, claimedAchievements, shieldState, achievementProgress, com.ucs.server.util.Compat.listOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements, ShieldState shieldState,
                                   Map<Integer, Integer> achievementProgress,
                                   List<AllianceUnit> allianceUnits) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, claimedAchievements, shieldState, achievementProgress, allianceUnits,
                com.ucs.server.util.Compat.setOf(), com.ucs.server.util.Compat.setOf(), com.ucs.server.util.Compat.setOf(), com.ucs.server.util.Compat.listOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements, ShieldState shieldState,
                                   Map<Integer, Integer> achievementProgress,
                                   List<AllianceUnit> allianceUnits,
                                   Set<Long> friends,
                                   Set<Long> incomingFriendRequests,
                                   Set<Long> outgoingFriendRequests,
                                   List<StreamEntry> streamEntries) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, claimedAchievements, shieldState, achievementProgress, allianceUnits,
                friends, incomingFriendRequests, outgoingFriendRequests, streamEntries,
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements, ShieldState shieldState,
                                   Map<Integer, Integer> achievementProgress,
                                   List<AllianceUnit> allianceUnits,
                                   Set<Long> friends,
                                   Set<Long> incomingFriendRequests,
                                   Set<Long> outgoingFriendRequests,
                                   List<StreamEntry> streamEntries,
                                   Map<Integer, Integer> unitUpgrades,
                                   Map<Integer, Integer> spellUpgrades) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, claimedAchievements, shieldState, achievementProgress, allianceUnits,
                friends, incomingFriendRequests, outgoingFriendRequests, streamEntries,
                unitUpgrades, spellUpgrades, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements, ShieldState shieldState,
                                   Map<Integer, Integer> achievementProgress,
                                   List<AllianceUnit> allianceUnits,
                                   Set<Long> friends,
                                   Set<Long> incomingFriendRequests,
                                   Set<Long> outgoingFriendRequests,
                                   List<StreamEntry> streamEntries,
                                   Map<Integer, Integer> unitUpgrades,
                                   Map<Integer, Integer> spellUpgrades,
                                   Map<Integer, Integer> heroUpgrades,
                                   Map<Integer, Integer> heroStates,
                                   Map<Integer, Integer> heroHealth) {
        return load(account, villageJson, gameData, clock, nameChangesLeft, troops, spells,
                npcProgress, claimedAchievements, shieldState, achievementProgress, allianceUnits,
                friends, incomingFriendRequests, outgoingFriendRequests, streamEntries,
                unitUpgrades, spellUpgrades, heroUpgrades, heroStates, heroHealth, clock.getAsLong());
    }

    public static PlayerState load(Account account, Map<String, Object> villageJson, GameData gameData,
                                   LongSupplier clock, int nameChangesLeft,
                                   Map<Integer, Integer> troops, Map<Integer, Integer> spells,
                                   Map<Integer, NpcProgress> npcProgress,
                                   Set<Integer> claimedAchievements, ShieldState shieldState,
                                   Map<Integer, Integer> achievementProgress,
                                   List<AllianceUnit> allianceUnits,
                                   Set<Long> friends,
                                   Set<Long> incomingFriendRequests,
                                   Set<Long> outgoingFriendRequests,
                                   List<StreamEntry> streamEntries,
                                   Map<Integer, Integer> unitUpgrades,
                                   Map<Integer, Integer> spellUpgrades,
                                   Map<Integer, Integer> heroUpgrades,
                                   Map<Integer, Integer> heroStates,
                                   Map<Integer, Integer> heroHealth,
                                   long lastTickSavedSeconds) {
        return new PlayerState(account, villageJson, gameData, clock, nameChangesLeft,
                troops, spells, npcProgress, claimedAchievements, shieldState, achievementProgress,
                allianceUnits, friends, incomingFriendRequests, outgoingFriendRequests,
                streamEntries, unitUpgrades, spellUpgrades, heroUpgrades, heroStates, heroHealth,
                lastTickSavedSeconds);
    }

    private static void putHeroValues(Map<Integer, Integer> target, Map<Integer, Integer> source) {
        if (source == null) {
            return;
        }
        for (Map.Entry<Integer, Integer> entry : source.entrySet()) {
            Integer id = entry.getKey();
            Integer value = entry.getValue();
            if (id != null && value != null && GameData.isHeroGlobalId(id)) {
                target.put(id, Math.max(0, value));
            }
        }
    }

    private static void putFriendIds(Set<Long> target, Set<Long> source, long selfId) {
        if (source == null) {
            return;
        }
        for (Long id : source) {
            if (id != null && id > 0L && id != selfId) {
                target.add(id);
            }
        }
    }

    private static void putPositiveNpc(Map<Integer, NpcProgress> target,
                                       Map<Integer, NpcProgress> source) {
        if (source == null) {
            return;
        }
        for (Map.Entry<Integer, NpcProgress> entry : source.entrySet()) {
            Integer index = entry.getKey();
            NpcProgress progress = entry.getValue();
            if (index == null || index < 0 || progress == null) {
                continue;
            }
            if (progress.stars() > 0 || progress.lootedGold() > 0 || progress.lootedElixir() > 0) {
                target.put(index, progress);
            }
        }
    }

    private static void putPositive(Map<Integer, Integer> target, Map<Integer, Integer> source) {
        if (source == null) {
            return;
        }
        for (Map.Entry<Integer, Integer> entry : source.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                target.put(entry.getKey(), entry.getValue());
            }
        }
    }

    /** Snapshot of trained troops: unit global ID -> count. */
    public synchronized Map<Integer, Integer> units() {
        return new LinkedHashMap<>(troopCounts);
    }

    /** Snapshot of trained spells: spell global ID -> count. */
    public synchronized Map<Integer, Integer> spells() {
        return new LinkedHashMap<>(spellCounts);
    }

    /** Snapshot of researched troop upgrade levels: character global ID -> zero-based level. */
    public synchronized Map<Integer, Integer> unitUpgrades() {
        return new LinkedHashMap<>(unitUpgradeLevels);
    }

    /** Snapshot of researched spell upgrade levels: spell global ID -> zero-based level. */
    public synchronized Map<Integer, Integer> spellUpgrades() {
        return new LinkedHashMap<>(spellUpgradeLevels);
    }

    public synchronized int unitUpgradeLevel(int unitId) {
        return unitUpgradeLevels.getOrDefault(unitId, 0);
    }

    public synchronized int spellUpgradeLevel(int spellId) {
        return spellUpgradeLevels.getOrDefault(spellId, 0);
    }

    /** Updates the researched level for a troop (positive levels only; 0 removes the entry). */
    public synchronized boolean setUnitUpgradeLevel(int unitId, int level) {
        return setUpgradeLevel(unitUpgradeLevels, unitId, level);
    }

    /** Updates the researched level for a spell (positive levels only; 0 removes the entry). */
    public synchronized boolean setSpellUpgradeLevel(int spellId, int level) {
        return setUpgradeLevel(spellUpgradeLevels, spellId, level);
    }

    /** Snapshot of hero upgrade levels: hero global ID (28000000+) -> level (0 is valid). */
    public synchronized Map<Integer, Integer> heroUpgrades() {
        return new LinkedHashMap<>(heroUpgradeLevels);
    }

    /**
     * Snapshot of hero states for packets/persistence. Always reports state 3 (ready) so
     * no legacy or in-memory sleeping/healing value can ever reach the 8.709.16 client.
     */
    public synchronized Map<Integer, Integer> heroStates() {
        Map<Integer, Integer> ready = new LinkedHashMap<>();
        for (Integer heroId : heroStates.keySet()) {
            ready.put(heroId, HERO_STATE_READY);
        }
        return ready;
    }

    /**
     * Snapshot of hero health for packets/persistence. Always reports 0 (full / ready, as C#
     * SetHeroHealth(hd, 0)); a nonzero value makes the client show the hero as recovering.
     */
    public synchronized Map<Integer, Integer> heroHealth() {
        Map<Integer, Integer> ready = new LinkedHashMap<>();
        for (Integer heroId : heroHealth.keySet()) {
            ready.put(heroId, HERO_HEALTH_READY);
        }
        return ready;
    }

    public synchronized boolean hasHero(int heroId) {
        return heroUpgradeLevels.containsKey(heroId) || heroStates.containsKey(heroId)
                || heroHealth.containsKey(heroId);
    }

    public synchronized int heroUpgradeLevel(int heroId) {
        return heroUpgradeLevels.getOrDefault(heroId, 0);
    }

    public synchronized int heroState(int heroId) {
        return heroStates.getOrDefault(heroId, HERO_STATE_READY);
    }

    /** Current hero health slot value; 0 means full / ready health as in C#. */
    public synchronized int heroHealthValue(int heroId) {
        Integer value = heroHealth.get(heroId);
        return value != null ? value : HERO_HEALTH_READY;
    }

    /** Full hero HP for the given hero global ID and zero-based upgrade level. */
    public static int fullHeroHealth(int heroId, int level) {
        GameData.HeroData hero = GameData.getDefault().hero(heroId);
        if (hero == null) {
            return 0;
        }
        return Math.max(0, hero.hitpointsAt(Math.max(0, level)));
    }

    /** Initializes a hero's avatar slots when its altar is built (level 0, ready, full health). */
    public synchronized boolean ensureHero(int heroId) {
        if (!GameData.isHeroGlobalId(heroId)) {
            return false;
        }
        boolean changed = false;
        if (!heroUpgradeLevels.containsKey(heroId)) {
            heroUpgradeLevels.put(heroId, 0);
            changed = true;
        }
        if (!heroStates.containsKey(heroId) || !Objects.equals(heroStates.get(heroId), HERO_STATE_READY)) {
            heroStates.put(heroId, HERO_STATE_READY);
            changed = true;
        }
        if (!heroHealth.containsKey(heroId) || !Objects.equals(heroHealth.get(heroId), HERO_HEALTH_READY)) {
            heroHealth.put(heroId, HERO_HEALTH_READY);
            changed = true;
        }
        if (changed) {
            markDirty();
        }
        return changed;
    }

    public synchronized boolean setHeroUpgradeLevel(int heroId, int level) {
        if (!GameData.isHeroGlobalId(heroId)) {
            return false;
        }
        int safe = Math.max(0, level);
        if (Objects.equals(heroUpgradeLevels.get(heroId), safe)) {
            return false;
        }
        heroUpgradeLevels.put(heroId, safe);
        markDirty();
        return true;
    }

    public synchronized boolean setHeroState(int heroId, int state) {
        if (!GameData.isHeroGlobalId(heroId)) {
            return false;
        }
        // C# keeps hero_state at 3 for every active hero (FinishConstruction/FinishUpgrading);
        // ToggleHeroSleepCommand is a no-op in 8.709.16. Never persist sleeping/healing states.
        int safe = HERO_STATE_READY;
        if (Objects.equals(heroStates.get(heroId), safe)) {
            return false;
        }
        heroStates.put(heroId, safe);
        markDirty();
        return true;
    }

    public synchronized boolean setHeroHealth(int heroId, int health) {
        if (!GameData.isHeroGlobalId(heroId)) {
            return false;
        }
        int safe = Math.max(0, health);
        if (Objects.equals(heroHealth.get(heroId), safe)) {
            return false;
        }
        heroHealth.put(heroId, safe);
        markDirty();
        return true;
    }

    /** Restores the hero to full/ready health (slot value 0, as C# SetHeroHealth(hd, 0)). */
    public synchronized void restoreHeroFullHealth(int heroId) {
        if (!GameData.isHeroGlobalId(heroId)) {
            return;
        }
        if (!Objects.equals(heroHealth.get(heroId), HERO_HEALTH_READY)) {
            heroHealth.put(heroId, HERO_HEALTH_READY);
            markDirty();
        }
    }

    private boolean setUpgradeLevel(Map<Integer, Integer> levels, int id, int level) {
        if (id <= 0) {
            return false;
        }
        int safe = Math.max(0, level);
        int current = levels.getOrDefault(id, 0);
        if (current == safe) {
            return false;
        }
        if (safe == 0) {
            levels.remove(id);
        } else {
            levels.put(id, safe);
        }
        markDirty();
        return true;
    }

    /** Snapshot of troops housed in the player's Clan Castle. */
    public synchronized List<AllianceUnit> allianceUnits() {
        return new ArrayList<>(allianceUnits);
    }

    public synchronized void addAllianceUnit(long donorId, int troopId, int count, int level) {
        if (troopId <= 0 || count <= 0) {
            return;
        }
        for (int i = 0; i < allianceUnits.size(); i++) {
            AllianceUnit unit = allianceUnits.get(i);
            if (unit.donorId() == donorId && unit.troopId() == troopId && unit.level() == level) {
                allianceUnits.set(i, new AllianceUnit(donorId, troopId,
                        unit.count() + count, level));
                markDirty();
                return;
            }
        }
        allianceUnits.add(new AllianceUnit(donorId, troopId, count, level));
        markDirty();
    }

    public synchronized int allianceHousingUsed(GameData gameData) {
        int used = 0;
        if (gameData == null) {
            return 0;
        }
        for (AllianceUnit allianceUnit : allianceUnits) {
            var unit = gameData.unit(allianceUnit.troopId());
            if (unit != null) {
                used += Math.max(0, allianceUnit.count()) * Math.max(0, unit.housingSpace());
            }
        }
        return used;
    }

    /** Bookmarked clan IDs, in insertion order (C# ClientAvatar.BookmarkedClan). */
    public synchronized Set<Long> bookmarkedClans() {
        return new LinkedHashSet<>(bookmarkedClans);
    }

    public synchronized boolean addBookmarkedClan(long clanId) {
        if (clanId <= 0L || !bookmarkedClans.add(clanId)) {
            return false;
        }
        markDirty();
        return true;
    }

    public synchronized boolean removeBookmarkedClan(long clanId) {
        if (!bookmarkedClans.remove(clanId)) {
            return false;
        }
        markDirty();
        return true;
    }

    /** Restores bookmarks parsed from a save without marking the freshly loaded state dirty. */
    synchronized void restoreBookmarkedClans(java.util.Collection<Long> clanIds) {
        bookmarkedClans.clear();
        if (clanIds != null) {
            for (Long id : clanIds) {
                if (id != null && id > 0L) {
                    bookmarkedClans.add(id);
                }
            }
        }
    }

    /** Accepted Clash Friends user IDs. */
    public synchronized Set<Long> friends() {
        return new LinkedHashSet<>(friends);
    }

    public synchronized Set<Long> friendIds() {
        return friends();
    }

    /** Pending friend requests received from other players. */
    public synchronized Set<Long> incomingFriendRequests() {
        return new LinkedHashSet<>(incomingFriendRequests);
    }

    /** Pending friend requests sent to other players. */
    public synchronized Set<Long> outgoingFriendRequests() {
        return new LinkedHashSet<>(outgoingFriendRequests);
    }

    public synchronized boolean isFriend(long userId) {
        return friends.contains(userId);
    }

    public synchronized boolean hasIncomingFriendRequest(long fromUserId) {
        return incomingFriendRequests.contains(fromUserId);
    }

    public synchronized boolean hasOutgoingFriendRequest(long targetUserId) {
        return outgoingFriendRequests.contains(targetUserId);
    }

    /** Records an outgoing friend request; returns true when it was newly added. */
    public synchronized boolean addOutgoingFriendRequest(long targetUserId) {
        if (targetUserId <= 0L || targetUserId == account.userId()
                || friends.contains(targetUserId) || outgoingFriendRequests.contains(targetUserId)) {
            return false;
        }
        incomingFriendRequests.remove(targetUserId);
        outgoingFriendRequests.add(targetUserId);
        markDirty();
        return true;
    }

    /** Records an incoming friend request; returns true when it was newly added. */
    public synchronized boolean addIncomingFriendRequest(long fromUserId) {
        if (fromUserId <= 0L || fromUserId == account.userId()
                || friends.contains(fromUserId) || incomingFriendRequests.contains(fromUserId)) {
            return false;
        }
        outgoingFriendRequests.remove(fromUserId);
        incomingFriendRequests.add(fromUserId);
        markDirty();
        return true;
    }

    /** Accepts a pending request from {@code fromUserId} and adds the friend. */
    public synchronized boolean acceptFriendRequest(long fromUserId) {
        if (fromUserId <= 0L || fromUserId == account.userId() || friends.contains(fromUserId)) {
            return false;
        }
        incomingFriendRequests.remove(fromUserId);
        outgoingFriendRequests.remove(fromUserId);
        friends.add(fromUserId);
        markDirty();
        return true;
    }

    /** Adds an accepted friend directly (used when the other side accepts our request). */
    public synchronized boolean addFriend(long friendId) {
        if (friendId <= 0L || friendId == account.userId() || friends.contains(friendId)) {
            return false;
        }
        incomingFriendRequests.remove(friendId);
        outgoingFriendRequests.remove(friendId);
        friends.add(friendId);
        markDirty();
        return true;
    }

    /** Removes a friend and any pending request in either direction. */
    public synchronized boolean removeFriend(long friendId) {
        boolean changed = friends.remove(friendId)
                | incomingFriendRequests.remove(friendId)
                | outgoingFriendRequests.remove(friendId);
        if (changed) {
            markDirty();
        }
        return changed;
    }

    /** Snapshot of the avatar stream entries, oldest first. */
    public synchronized List<StreamEntry> streamEntries() {
        return new ArrayList<>(streamEntries);
    }

    /** Adds a stream entry, assigning an ID when {@code entry.id() <= 0}; keeps the last 30. */
    public synchronized StreamEntry addStreamEntry(StreamEntry entry) {
        if (entry == null) {
            return null;
        }
        long id = entry.id();
        if (id <= 0L) {
            id = nextStreamEntryId;
        }
        if (id >= nextStreamEntryId) {
            nextStreamEntryId = id + 1;
        }
        StreamEntry stored = entry.withId(id);
        streamEntries.add(stored);
        while (streamEntries.size() > MAX_STREAM_ENTRIES) {
            streamEntries.remove(0);
        }
        markDirty();
        return stored;
    }

    public synchronized StreamEntry findStreamEntry(long entryId) {
        for (StreamEntry entry : streamEntries) {
            if (entry.id() == entryId) {
                return entry;
            }
        }
        return null;
    }

    public synchronized boolean removeStreamEntry(long entryId) {
        for (int i = 0; i < streamEntries.size(); i++) {
            if (streamEntries.get(i).id() == entryId) {
                streamEntries.remove(i);
                markDirty();
                return true;
            }
        }
        return false;
    }

    /** Marks every stream entry as read (IsNew=0); returns the number of entries changed. */
    public synchronized int markStreamEntriesRead() {
        int changed = 0;
        for (int i = 0; i < streamEntries.size(); i++) {
            StreamEntry entry = streamEntries.get(i);
            if (entry.isNew() != 0) {
                streamEntries.set(i, entry.withIsNew(0));
                changed++;
            }
        }
        if (changed > 0) {
            markDirty();
        }
        return changed;
    }

    public synchronized long nextStreamEntryId() {
        return nextStreamEntryId;
    }

    public synchronized int warPreference() {
        return account.warPreference();
    }

    public synchronized void setWarPreference(int value) {
        int normalized = value == 0 ? 0 : 1;
        if (account.warPreference() != normalized) {
            setAccount(account.withWarPreference(normalized));
        }
    }

    /** Toggles war preference (green 1 <-> red 0) and returns the new value. */
    public synchronized int toggleWarPreference() {
        int next = account.warPreference() == 1 ? 0 : 1;
        setAccount(account.withWarPreference(next));
        return next;
    }

    public synchronized int unitCount(int unitId) {
        return troopCounts.getOrDefault(unitId, 0);
    }

    public synchronized int spellCount(int spellId) {
        return spellCounts.getOrDefault(spellId, 0);
    }

    public synchronized void addTroop(int unitId, int delta) {
        applyArmyDelta(troopCounts, unitId, delta);
    }

    public synchronized void addSpell(int spellId, int delta) {
        applyArmyDelta(spellCounts, spellId, delta);
    }

    /**
     * Consumes up to {@code count} trained troops, returning the number actually removed.
     * Used by battle command 600 so deployment never goes below zero and always marks dirty.
     */
    public synchronized int consumeTroop(int unitId, int count) {
        return consumeArmy(troopCounts, unitId, count);
    }

    /** Consumes up to {@code count} trained spells for battle command 604. */
    public synchronized int consumeSpell(int spellId, int count) {
        return consumeArmy(spellCounts, spellId, count);
    }

    private int consumeArmy(Map<Integer, Integer> counts, int id, int requested) {
        if (requested <= 0) {
            return 0;
        }
        int have = counts.getOrDefault(id, 0);
        int consumed = Math.min(have, requested);
        if (consumed <= 0) {
            return 0;
        }
        int left = have - consumed;
        if (left == 0) {
            counts.remove(id);
        } else {
            counts.put(id, left);
        }
        markDirty();
        return consumed;
    }

    private void applyArmyDelta(Map<Integer, Integer> counts, int id, int delta) {
        int next = Math.max(0, counts.getOrDefault(id, 0) + delta);
        if (next == 0) {
            counts.remove(id);
        } else {
            counts.put(id, next);
        }
        markDirty();
    }

    public synchronized Account account() {
        return account;
    }

    public Village village() {
        return village;
    }

    public synchronized NpcProgress npcProgress(int index) {
        return npcProgress.getOrDefault(index, NpcProgress.EMPTY);
    }

    /** Snapshot of goblin campaign progress: mission index -> progress. */
    public synchronized Map<Integer, NpcProgress> npcProgressMap() {
        return new LinkedHashMap<>(npcProgress);
    }

    /** Snapshot of mission stars: mission index -> stars, only for missions with stars > 0. */
    public synchronized Map<Integer, Integer> npcStars() {
        LinkedHashMap<Integer, Integer> stars = new LinkedHashMap<>();
        for (Map.Entry<Integer, NpcProgress> entry : npcProgress.entrySet()) {
            if (entry.getValue().stars() > 0) {
                stars.put(entry.getKey(), entry.getValue().stars());
            }
        }
        return stars;
    }

    /**
     * Records a won goblin mission: three stars and the accumulated looted gold/elixir.
     * Matches C# {@code GoHomeMessage.ResourcesNpc} (stars are always set to 3).
     */
    public synchronized void recordNpcVictory(int index, int gold, int elixir) {
        if (index < 0) {
            return;
        }
        NpcProgress current = npcProgress.getOrDefault(index, NpcProgress.EMPTY);
        int safeGold = Math.max(0, gold);
        int safeElixir = Math.max(0, elixir);
        npcProgress.put(index, new NpcProgress(
                Math.max(3, current.stars()),
                Math.min(Integer.MAX_VALUE, current.lootedGold() + safeGold),
                Math.min(Integer.MAX_VALUE, current.lootedElixir() + safeElixir)));
        markDirty();
    }

    public synchronized Set<Integer> claimedAchievements() {
        return new LinkedHashSet<>(claimedAchievements);
    }

    public synchronized Map<Integer, Integer> achievementProgressMap() {
        return new LinkedHashMap<>(achievementProgress);
    }

    public synchronized int achievementProgress(int achievementId) {
        return achievementProgress.getOrDefault(achievementId, 0);
    }

    public synchronized boolean isAchievementClaimed(int achievementId) {
        return claimedAchievements.contains(achievementId);
    }

    /** Recomputes achievement counters derived from current buildings, stars, trophies and stats. */
    public synchronized void syncAchievements(GameData gameData) {
        if (gameData == null) {
            return;
        }
        boolean changed = false;
        for (GameData.AchievementData achievement : gameData.achievements()) {
            String action = achievement.action() == null ? "" : achievement.action();
            int value;
            switch (action) {
                case "upgrade" -> {
                    String target = achievement.actionData() == null ? "" : achievement.actionData().trim();
                    int best = 0;
                    for (GameData.BuildingData buildingData : gameData.buildings()) {
                        if (!buildingData.name().equalsIgnoreCase(target)) {
                            continue;
                        }
                        for (Building building : village.buildings()) {
                            if (building.data().globalId() != buildingData.globalId()) {
                                continue;
                            }
                            if (building.data().globalId() == 1_000_014 && building.isLocked()) {
                                continue;
                            }
                            best = Math.max(best, building.level() + 1);
                        }
                    }
                    value = best;
                }
                case "npc_stars" -> value = npcStars().values().stream().mapToInt(Integer::intValue).sum();
                case "victory_points" -> value = account.trophies();
                case "win_pvp_attack" -> value = account.attacksWon();
                case "win_pvp_defense" -> value = account.defensesWon();
                case "league" -> value = account.leagueId();
                default -> {
                    continue; // incremental counters are updated by recordAchievementAction
                }
            }
            if (claimedAchievements.contains(achievement.globalId())) {
                value = Math.max(value, achievement.actionCount());
            }
            if (setProgressValue(achievement.globalId(), value)) {
                changed = true;
            }
        }
        if (changed) {
            markDirty();
        }
    }

    /**
     * Adds incremental achievement progress (loot, cleared obstacles, donations, ...).
     * Incremental actions are identified by matching Action and ActionData in achievements.csv.
     */
    public synchronized void recordAchievementAction(String action, String actionData,
                                                     int amount, GameData gameData) {
        if (gameData == null || action == null || amount <= 0) {
            return;
        }
        syncAchievements(gameData);
        boolean changed = false;
        for (GameData.AchievementData achievement : gameData.achievements()) {
            if (!action.equals(achievement.action())) {
                continue;
            }
            String target = achievement.actionData() == null ? "" : achievement.actionData().trim();
            if (!target.isEmpty() && (actionData == null
                    || !target.equalsIgnoreCase(actionData.trim()))) {
                continue;
            }
            int current = achievementProgress.getOrDefault(achievement.globalId(), 0);
            int next = (int) Math.min(Integer.MAX_VALUE, (long) current + amount);
            if (next != current) {
                achievementProgress.put(achievement.globalId(), next);
                changed = true;
            }
        }
        if (changed) {
            markDirty();
        }
    }

    private boolean setProgressValue(int achievementId, int value) {
        int safe = Math.max(0, value);
        int current = achievementProgress.getOrDefault(achievementId, 0);
        if (current == safe) {
            return false;
        }
        if (safe == 0) {
            achievementProgress.remove(achievementId);
        } else {
            achievementProgress.put(achievementId, safe);
        }
        return true;
    }

    /**
     * Port of {@code ClaimAchievementRewardCommand.Process} + {@code ClientAvatar.SetAchievment}.
     * Claiming is idempotent so duplicate/retried commands cannot grant the reward twice.
     */
    public synchronized boolean claimAchievement(int achievementId, int diamonds, int exp, GameData gameData) {
        if (achievementId < 0 || !claimedAchievements.add(achievementId)) {
            return false;
        }
        if (diamonds > 0) {
            addDiamonds(diamonds);
        }
        if (exp > 0) {
            addExperience(exp, gameData);
        }
        if (gameData != null) {
            GameData.AchievementData achievement = gameData.achievement(achievementId);
            if (achievement != null) {
                achievementProgress.merge(achievementId, achievement.actionCount(), Math::max);
            }
        }
        markDirty();
        return true;
    }

    public synchronized void setTrophies(int trophies) {
        int score = Math.max(0, trophies);
        setAccount(account.withTrophies(score)
                .withLeagueId(Account.leagueForTrophies(score)));
    }

    public synchronized void recordAttackWin() {
        setAccount(account.withAttackStats(account.attacksWon() + 1, account.attacksLost()));
    }

    public synchronized void recordAttackLoss() {
        setAccount(account.withAttackStats(account.attacksWon(), account.attacksLost() + 1));
    }

    public synchronized void recordDefenseWon() {
        setAccount(account.withDefensesWon(account.defensesWon() + 1));
    }

    public synchronized void setLeagueId(int leagueId) {
        setAccount(account.withLeagueId(leagueId));
    }

    public synchronized void setClan(long clanId, int clanRole) {
        setAccount(account.withClan(clanId, clanRole));
    }

    /** Ensures at least {@code minSteps} tutorial steps are marked completed. */
    public synchronized void ensureTutorialSteps(int minSteps) {
        if (account.tutorialSteps() < minSteps) {
            setAccount(account.withTutorialSteps(minSteps));
        }
    }

    public synchronized int nameChangesLeft() {
        return nameChangesLeft;
    }

    /** Mirrors C# {@code ClientAvatar.m_vAndroid}, taken from the login request. */
    public synchronized boolean androidClient() {
        return androidClient;
    }

    public synchronized void setAndroidClient(boolean androidClient) {
        this.androidClient = androidClient;
    }

    public boolean dirty() {
        return dirty;
    }

    public void markDirty() {
        this.dirty = true;
    }

    public void clearDirty() {
        this.dirty = false;
    }

    public synchronized void replaceAccount(Account updated) {
        Objects.requireNonNull(updated, "updated");
        if (!updated.equals(this.account)) {
            this.account = updated;
            markDirty();
        }
    }

    public synchronized void updateSession(String newToken, String newRegion) {
        Account updated = account.withSession(newToken, newRegion);
        if (!updated.equals(account)) {
            account = updated;
            markDirty();
        }
    }

    public synchronized int resourceCount(ResourceData resource) {
        if (resource == null) {
            return 0;
        }
        return switch (resource.name()) {
            case "Gold" -> account.gold();
            case "Elixir" -> account.elixir();
            case "DarkElixir" -> account.darkElixir();
            case "Diamonds" -> account.gems();
            default -> 0;
        };
    }

    public int resourceCap(ResourceData resource) {
        if (resource == null) {
            return 0;
        }
        return switch (resource.name()) {
            case "Gold" -> GOLD_CAP;
            case "Elixir" -> ELIXIR_CAP;
            case "DarkElixir" -> DARK_ELIXIR_CAP;
            case "Diamonds" -> Integer.MAX_VALUE;
            case "WarGold" -> WAR_GOLD_CAP;
            case "WarElixir" -> WAR_ELIXIR_CAP;
            case "WarDarkElixir" -> WAR_DARK_ELIXIR_CAP;
            default -> 0;
        };
    }

    public boolean hasEnoughResources(ResourceData resource, int cost) {
        return resource != null && resourceCount(resource) >= cost;
    }

    public synchronized void setResourceCount(ResourceData resource, int value) {
        if (resource == null) {
            return;
        }
        int clamped = Math.max(0, value);
        switch (resource.name()) {
            case "Gold" -> setAccount(account.withResources(clamped, account.elixir(), account.darkElixir()));
            case "Elixir" -> setAccount(account.withResources(account.gold(), clamped, account.darkElixir()));
            case "DarkElixir" -> setAccount(account.withResources(account.gold(), account.elixir(), clamped));
            case "Diamonds" -> setAccount(account.withGems(clamped));
            default -> {
                // War resources are not stored in the current Account snapshot.
            }
        }
    }

    /**
     * Port of {@code Avatar.CommodityCountChangeHelper(0, data, count)}.
     */
    public synchronized void commodityCountChange(ResourceData resource, int delta) {
        if (resource == null) {
            return;
        }
        int resourceCount = resourceCount(resource);
        long newValue = Math.max((long) resourceCount + delta, 0L);
        if (delta >= 1) {
            int cap = resourceCap(resource);
            if (cap > 0 && newValue > cap) {
                newValue = cap;
            }
        }
        setResourceCount(resource, (int) Math.min(Integer.MAX_VALUE, newValue));
    }

    /**
     * Adds a refund/gain while clamping to the storage capacity (including when the storage is
     * already exactly full). Cancellation refunds use this instead of raw
     * {@code SetResourceCount} so the server never reports more than the client can hold.
     */
    public synchronized int addResourceClipped(ResourceData resource, int amount) {
        if (resource == null || amount <= 0) {
            return 0;
        }
        int before = resourceCount(resource);
        int cap = resourceCap(resource);
        long target = (long) before + amount;
        if (cap > 0 && cap < Integer.MAX_VALUE) {
            long ceiling = Math.max(before, cap);
            if (target > ceiling) {
                target = ceiling;
            }
        }
        target = Math.max(0L, Math.min(Integer.MAX_VALUE, target));
        setResourceCount(resource, (int) target);
        return resourceCount(resource) - before;
    }

    public synchronized ShieldState shieldState() {
        return new ShieldState(shieldTime, shieldTimeValue, shieldTimestamp,
                protectionTime, protectionTimeValue, protectionTimestamp);
    }

    /** Recomputes the current shield/guard remaining seconds at {@code nowSeconds}. */
    public synchronized void refreshShieldTimes(long nowSeconds) {
        shieldTime = remainingShieldSeconds(shieldTime, shieldTimeValue, shieldTimestamp, nowSeconds);
        protectionTime = remainingShieldSeconds(protectionTime, protectionTimeValue,
                protectionTimestamp, nowSeconds);
    }

    private static int remainingShieldSeconds(int current, int value, long timestamp, long nowSeconds) {
        if (timestamp > 0L && value > 0) {
            long elapsed = Math.max(0L, nowSeconds - timestamp);
            return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, (long) value - elapsed));
        }
        if (value > 0) {
            return value;
        }
        return Math.max(0, current);
    }

    public synchronized int shieldTime() {
        return shieldTime;
    }

    public synchronized int protectionTime() {
        return protectionTime;
    }

    public synchronized long shieldTimestamp() {
        return shieldTimestamp;
    }

    public synchronized long protectionTimestamp() {
        return protectionTimestamp;
    }

    /**
     * Port of {@code BuyShieldCommand.Process}. Shield ID {@code 20000000} is the Guard 2H offer
     * (2 hours of protection); every other row adds {@code TimeH} hours of shield. The C# code
     * has no cooldown check; it deducts {@code ShieldData.Diamonds}.
     */
    public synchronized boolean buyShield(ShieldData shield, long nowSeconds) {
        if (shield == null) {
            return false;
        }
        int cost = Math.max(0, shield.diamonds());
        if (!hasEnoughDiamonds(cost)) {
            return false;
        }
        refreshShieldTimes(nowSeconds);
        if (shield.globalId() == 20_000_000) {
            long extended = Math.max(0, protectionTime) + 7200L;
            protectionTime = (int) Math.min(Integer.MAX_VALUE, extended);
            protectionTimeValue = protectionTime;
            protectionTimestamp = nowSeconds;
        } else {
            long extended = Math.max(0, shieldTime) + Math.max(0, shield.timeH()) * 3600L;
            shieldTime = (int) Math.min(Integer.MAX_VALUE, extended);
            shieldTimeValue = shieldTime;
            shieldTimestamp = nowSeconds;
        }
        if (cost > 0) {
            useDiamonds(cost);
        }
        markDirty();
        return true;
    }

    /** Port of {@code CancelShieldCommand.Process}. */
    public synchronized void cancelShield(long nowSeconds) {
        refreshShieldTimes(nowSeconds);
        if (shieldTime == 0) {
            protectionTime = 0;
            protectionTimeValue = 0;
            protectionTimestamp = 0L;
        }
        shieldTime = 0;
        shieldTimeValue = 0;
        shieldTimestamp = 0L;
        markDirty();
    }

    public synchronized boolean hasEnoughDiamonds(int cost) {
        return account.gems() >= cost;
    }

    public synchronized void useDiamonds(int cost) {
        setAccount(account.withGems(Math.max(0, account.gems() - cost)));
    }

    public synchronized void addDiamonds(int count) {
        setAccount(account.withGems(Math.max(0, account.gems() + count)));
    }

    public synchronized void addExperience(int exp, GameData gameData) {
        int experience = account.experience() + Math.max(0, exp);
        int level = account.avatarLevel();
        int maxLevel = gameData.maxExperienceLevel();
        for (int guard = 0; guard < 100_000; guard++) {
            int cap = gameData.experienceForLevel(level);
            if (experience < cap) {
                break;
            }
            if (level >= maxLevel || !gameData.hasExperienceLevel(level + 1)) {
                experience = 0;
                break;
            }
            experience -= cap;
            level++;
        }
        setAccount(account.withAvatarProgress(level, experience));
    }

    public synchronized void setTownHallLevel(int level) {
        if (account.townHallLevel() != level) {
            setAccount(account.withTownHallLevel(level));
        }
    }

    /**
     * Applies {@code 10212 ChangeAvatarName}: name update, tutorial step 13 and one name change
     * consumed, matching {@code ClientAvatar.SetName} + {@code ChangeAvatarNameMessage.Process}.
     */
    public synchronized void rename(String newName) {
        account = account.withName(newName)
                .withNameChosen(true)
                .withTutorialSteps(Account.TUTORIAL_STEPS_COMPLETED);
        nameChangesLeft = Math.max(0, nameChangesLeft - 1);
        markDirty();
    }

    /** Command 519 MissionProgressCommand: tutorial mission 21000001 grants 5 Wizards and step 3. */
    public synchronized void applyMissionProgress(long missionId) {
        if (missionId == 21_000_001L) {
            addTroop(4_000_006, 5);
            ensureTutorialSteps(3);
            markDirty();
        }
    }

    private void setAccount(Account updated) {
        this.account = updated;
        markDirty();
    }
}
