package com.ucs.server.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable account profile snapshot used by persistence and packet encoders.
 *
 * <p>Defaults for a new profile: level 1, 1000 gems, 10000 gold/elixir, 0 dark elixir, plus a
 * clean 1-Town-Hall starter village built from {@code starting_home_with_obstacles.json}
 * (Town Hall {@code lvl=0}, 5 buildings, 49 obstacles). Tutorial steps start at 0 and the name
 * is not chosen yet so the client runs the tutorial from the beginning.</p>
 *
 * <p>The trailing fields store league/battle statistics and the linked clan profile
 * ({@code clanId}, {@code clanName}, {@code clanBadgeId}, {@code clanRole}, plus level and
 * donation counters) in {@code players/<userId>.json}.</p>
 */
public record Account(
        long userId,
        String userToken,
        String name,
        String region,
        int townHallLevel,
        int avatarLevel,
        int experience,
        int gems,
        int gold,
        int elixir,
        int darkElixir,
        int trophies,
        int tutorialSteps,
        boolean nameChosen,
        boolean banned,
        int leagueId,
        int attacksWon,
        int defensesWon,
        int attacksLost,
        long clanId,
        int clanRole,
        String clanName,
        int clanBadgeId,
        int clanLevel,
        int clanDonated,
        int clanReceived,
        int warPreference) {

    public static final String DEFAULT_NAME = "NoNameYet";
    public static final String DEFAULT_REGION = "EN";
    public static final int DEFAULT_TOWN_HALL_LEVEL = 0; // TH lvl=0 is displayed Town Hall 1 (zero-based)
    public static final int DEFAULT_AVATAR_LEVEL = 1;
    public static final int DEFAULT_EXPERIENCE = 0;
    public static final int DEFAULT_GEMS = 1_000;
    public static final int DEFAULT_GOLD = 10_000;
    public static final int DEFAULT_ELIXIR = 10_000;
    public static final int DEFAULT_DARK_ELIXIR = 0;
    public static final int DEFAULT_TROPHIES = 0;
    /** In 8.709.16 the tutorial is fully completed at 13 steps (C# {@code SetName} sets 0x0D). */
    public static final int TUTORIAL_STEPS_COMPLETED = 13;
    public static final int DEFAULT_TUTORIAL_STEPS = 0;
    public static final int TUTORIAL_STEP_FIRST_GLOBAL_ID = 0x01406F40; // 21,000,000
    public static final boolean DEFAULT_NAME_CHOSEN = false;
    public static final boolean DEFAULT_BANNED = false;
    public static final int DEFAULT_LEAGUE_ID = 0;
    public static final int DEFAULT_ATTACKS_WON = 0;
    public static final int DEFAULT_DEFENSES_WON = 0;
    public static final int DEFAULT_ATTACKS_LOST = 0;
    public static final long DEFAULT_CLAN_ID = 0L;
    public static final int DEFAULT_CLAN_ROLE = 0;
    public static final String DEFAULT_CLAN_NAME = "";
    public static final int DEFAULT_CLAN_BADGE_ID = 0;
    public static final int DEFAULT_CLAN_LEVEL = 1;
    public static final int DEFAULT_CLAN_DONATED = 0;
    public static final int DEFAULT_CLAN_RECEIVED = 0;
    /** Clan war preference: 1 = green (opted in), 0 = red (opted out). */
    public static final int DEFAULT_WAR_PREFERENCE = 1;

    public Account {
        Objects.requireNonNull(userToken, "userToken");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(region, "region");
        if (userToken.trim().isEmpty()) {
            throw new IllegalArgumentException("userToken must not be blank");
        }
        if (region.trim().isEmpty()) {
            throw new IllegalArgumentException("region must not be blank");
        }
        if (tutorialSteps < 0) {
            throw new IllegalArgumentException("tutorialSteps must be non-negative");
        }
        leagueId = Math.max(0, leagueId);
        attacksWon = Math.max(0, attacksWon);
        defensesWon = Math.max(0, defensesWon);
        attacksLost = Math.max(0, attacksLost);
        clanId = Math.max(0L, clanId);
        clanRole = Math.max(0, clanRole);
        clanName = clanName == null ? DEFAULT_CLAN_NAME : clanName;
        clanBadgeId = Math.max(0, clanBadgeId);
        clanLevel = Math.max(1, clanLevel);
        clanDonated = Math.max(0, clanDonated);
        clanReceived = Math.max(0, clanReceived);
        warPreference = warPreference == 0 ? 0 : 1;
    }

    // C# ClientAvatar.updateLeague(): leagues.csv named rows 0..22, BucketPlacementRangeLow[0].
    // Row 20 (Hero2) has an empty range in 8.709.16; Hero3 (19) covers 4100..4699.
    private static final int[] LEAGUE_MIN_TROPHIES = {
            0, 400, 500, 600, 800, 1000, 1200, 1400, 1600, 1800, 2000,
            2200, 2400, 2600, 2800, 3000, 3200, 3500, 3800, 4100, 4700, 5000};
    private static final int[] LEAGUE_ROW_IDS = {
            0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10,
            11, 12, 13, 14, 15, 16, 17, 18, 19, 21, 22};

    /** Derives the 8.709.16 league row from trophies (Unranked = 0 ... Legendary = 22). */
    public static int leagueForTrophies(int trophies) {
        int score = Math.max(0, trophies);
        int league = 0;
        for (int i = 0; i < LEAGUE_MIN_TROPHIES.length; i++) {
            if (score >= LEAGUE_MIN_TROPHIES[i]) {
                league = LEAGUE_ROW_IDS[i];
            }
        }
        return league;
    }

    /** Completed tutorial step global IDs: {@code 21000000 + i} for {@code i < steps}. */
    public static List<Integer> tutorialStepIds(int steps) {
        int count = Math.max(0, steps);
        List<Integer> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ids.add(TUTORIAL_STEP_FIRST_GLOBAL_ID + i);
        }
        return ids;
    }

    /** Backwards-compatible constructor for synthetic/test accounts without league/clan fields. */
    public Account(long userId,
                   String userToken,
                   String name,
                   String region,
                   int townHallLevel,
                   int avatarLevel,
                   int experience,
                   int gems,
                   int gold,
                   int elixir,
                   int darkElixir,
                   int trophies,
                   int tutorialSteps,
                   boolean nameChosen,
                   boolean banned) {
        this(userId, userToken, name, region, townHallLevel, avatarLevel, experience, gems,
                gold, elixir, darkElixir, trophies, tutorialSteps, nameChosen, banned,
                DEFAULT_LEAGUE_ID, DEFAULT_ATTACKS_WON, DEFAULT_DEFENSES_WON, DEFAULT_ATTACKS_LOST,
                DEFAULT_CLAN_ID, DEFAULT_CLAN_ROLE, DEFAULT_CLAN_NAME, DEFAULT_CLAN_BADGE_ID,
                DEFAULT_CLAN_LEVEL, DEFAULT_CLAN_DONATED, DEFAULT_CLAN_RECEIVED,
                DEFAULT_WAR_PREFERENCE);
    }

    /** Backwards-compatible constructor for accounts with clan id/role only. */
    public Account(long userId,
                   String userToken,
                   String name,
                   String region,
                   int townHallLevel,
                   int avatarLevel,
                   int experience,
                   int gems,
                   int gold,
                   int elixir,
                   int darkElixir,
                   int trophies,
                   int tutorialSteps,
                   boolean nameChosen,
                   boolean banned,
                   int leagueId,
                   int attacksWon,
                   int defensesWon,
                   int attacksLost,
                   long clanId,
                   int clanRole) {
        this(userId, userToken, name, region, townHallLevel, avatarLevel, experience, gems,
                gold, elixir, darkElixir, trophies, tutorialSteps, nameChosen, banned,
                leagueId, attacksWon, defensesWon, attacksLost, clanId, clanRole,
                DEFAULT_CLAN_NAME, DEFAULT_CLAN_BADGE_ID, DEFAULT_CLAN_LEVEL,
                DEFAULT_CLAN_DONATED, DEFAULT_CLAN_RECEIVED, DEFAULT_WAR_PREFERENCE);
    }

    /** Backwards-compatible constructor without the war preference field (defaults to 1). */
    public Account(long userId,
                   String userToken,
                   String name,
                   String region,
                   int townHallLevel,
                   int avatarLevel,
                   int experience,
                   int gems,
                   int gold,
                   int elixir,
                   int darkElixir,
                   int trophies,
                   int tutorialSteps,
                   boolean nameChosen,
                   boolean banned,
                   int leagueId,
                   int attacksWon,
                   int defensesWon,
                   int attacksLost,
                   long clanId,
                   int clanRole,
                   String clanName,
                   int clanBadgeId,
                   int clanLevel,
                   int clanDonated,
                   int clanReceived) {
        this(userId, userToken, name, region, townHallLevel, avatarLevel, experience, gems,
                gold, elixir, darkElixir, trophies, tutorialSteps, nameChosen, banned,
                leagueId, attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName,
                clanBadgeId, clanLevel, clanDonated, clanReceived, DEFAULT_WAR_PREFERENCE);
    }

    public static Account starter(long userId, String userToken, String region) {
        return new Account(
                userId, userToken, DEFAULT_NAME, region,
                DEFAULT_TOWN_HALL_LEVEL, DEFAULT_AVATAR_LEVEL, DEFAULT_EXPERIENCE,
                DEFAULT_GEMS, DEFAULT_GOLD, DEFAULT_ELIXIR, DEFAULT_DARK_ELIXIR,
                DEFAULT_TROPHIES, DEFAULT_TUTORIAL_STEPS, DEFAULT_NAME_CHOSEN, DEFAULT_BANNED,
                DEFAULT_LEAGUE_ID, DEFAULT_ATTACKS_WON, DEFAULT_DEFENSES_WON, DEFAULT_ATTACKS_LOST,
                DEFAULT_CLAN_ID, DEFAULT_CLAN_ROLE, DEFAULT_CLAN_NAME, DEFAULT_CLAN_BADGE_ID,
                DEFAULT_CLAN_LEVEL, DEFAULT_CLAN_DONATED, DEFAULT_CLAN_RECEIVED,
                DEFAULT_WAR_PREFERENCE);
    }

    private Account copy(String newToken, String newRegion, String newName, int newTutorialSteps,
                         boolean newNameChosen, int newTownHallLevel, int newAvatarLevel,
                         int newExperience, int newGems, int newGold, int newElixir,
                         int newDarkElixir, int newTrophies, int newLeagueId,
                         int newAttacksWon, int newDefensesWon, int newAttacksLost,
                         long newClanId, int newClanRole, String newClanName,
                         int newClanBadgeId, int newClanLevel, int newClanDonated,
                         int newClanReceived) {
        return copy(newToken, newRegion, newName, newTutorialSteps, newNameChosen,
                newTownHallLevel, newAvatarLevel, newExperience, newGems, newGold, newElixir,
                newDarkElixir, newTrophies, newLeagueId, newAttacksWon, newDefensesWon,
                newAttacksLost, newClanId, newClanRole, newClanName, newClanBadgeId,
                newClanLevel, newClanDonated, newClanReceived, warPreference);
    }

    private Account copy(String newToken, String newRegion, String newName, int newTutorialSteps,
                         boolean newNameChosen, int newTownHallLevel, int newAvatarLevel,
                         int newExperience, int newGems, int newGold, int newElixir,
                         int newDarkElixir, int newTrophies, int newLeagueId,
                         int newAttacksWon, int newDefensesWon, int newAttacksLost,
                         long newClanId, int newClanRole, String newClanName,
                         int newClanBadgeId, int newClanLevel, int newClanDonated,
                         int newClanReceived, int newWarPreference) {
        return new Account(
                userId,
                newToken == null || newToken.trim().isEmpty() ? userToken : newToken,
                newName == null ? name : newName,
                newRegion == null || newRegion.trim().isEmpty() ? region : newRegion,
                newTownHallLevel, newAvatarLevel, newExperience, newGems, newGold, newElixir,
                newDarkElixir, newTrophies, newTutorialSteps, newNameChosen, banned,
                newLeagueId, newAttacksWon, newDefensesWon, newAttacksLost,
                newClanId, newClanRole, newClanName, newClanBadgeId, newClanLevel,
                newClanDonated, newClanReceived, newWarPreference);
    }

    public Account withSession(String newToken, String newRegion) {
        return copy(newToken, newRegion, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName, clanBadgeId,
                clanLevel, clanDonated, clanReceived);
    }

    public Account withName(String newName) {
        return copy(userToken, region, Objects.requireNonNull(newName, "name"), tutorialSteps,
                nameChosen, townHallLevel, avatarLevel, experience, gems, gold, elixir,
                darkElixir, trophies, leagueId, attacksWon, defensesWon, attacksLost, clanId,
                clanRole, clanName, clanBadgeId, clanLevel, clanDonated, clanReceived);
    }

    public Account withTutorialSteps(int newTutorialSteps) {
        return copy(userToken, region, name, newTutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName, clanBadgeId,
                clanLevel, clanDonated, clanReceived);
    }

    public Account withNameChosen(boolean newNameChosen) {
        return copy(userToken, region, name, tutorialSteps, newNameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName, clanBadgeId,
                clanLevel, clanDonated, clanReceived);
    }

    public Account withTownHallLevel(int newTownHallLevel) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, newTownHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName, clanBadgeId,
                clanLevel, clanDonated, clanReceived);
    }

    public Account withAvatarProgress(int newAvatarLevel, int newExperience) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                newAvatarLevel, newExperience, gems, gold, elixir, darkElixir, trophies,
                leagueId, attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName,
                clanBadgeId, clanLevel, clanDonated, clanReceived);
    }

    public Account withGems(int newGems) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, newGems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName, clanBadgeId,
                clanLevel, clanDonated, clanReceived);
    }

    public Account withResources(int newGold, int newElixir, int newDarkElixir) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, newGold, newElixir, newDarkElixir, trophies,
                leagueId, attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName,
                clanBadgeId, clanLevel, clanDonated, clanReceived);
    }

    public Account withTrophies(int newTrophies) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir,
                Math.max(0, newTrophies), leagueId, attacksWon, defensesWon, attacksLost,
                clanId, clanRole, clanName, clanBadgeId, clanLevel, clanDonated, clanReceived);
    }

    public Account withLeagueId(int newLeagueId) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies,
                Math.max(0, newLeagueId), attacksWon, defensesWon, attacksLost, clanId, clanRole,
                clanName, clanBadgeId, clanLevel, clanDonated, clanReceived);
    }

    public Account withAttackStats(int newAttacksWon, int newAttacksLost) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                Math.max(0, newAttacksWon), defensesWon, Math.max(0, newAttacksLost), clanId,
                clanRole, clanName, clanBadgeId, clanLevel, clanDonated, clanReceived);
    }

    public Account withDefensesWon(int newDefensesWon) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, Math.max(0, newDefensesWon), attacksLost, clanId, clanRole,
                clanName, clanBadgeId, clanLevel, clanDonated, clanReceived);
    }

    public Account withClan(long newClanId, int newClanRole) {
        return withClanProfile(newClanId, newClanId > 0 ? clanName : DEFAULT_CLAN_NAME,
                newClanId > 0 ? clanBadgeId : DEFAULT_CLAN_BADGE_ID, newClanRole, clanLevel);
    }

    public Account withClanProfile(long newClanId, String newClanName, int newClanBadgeId,
                                   int newClanRole, int newClanLevel) {
        boolean inClan = newClanId > 0;
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost,
                inClan ? newClanId : 0L, inClan ? Math.max(0, newClanRole) : 0,
                inClan ? (newClanName == null ? DEFAULT_CLAN_NAME : newClanName) : DEFAULT_CLAN_NAME,
                inClan ? Math.max(0, newClanBadgeId) : DEFAULT_CLAN_BADGE_ID,
                inClan ? Math.max(1, newClanLevel) : DEFAULT_CLAN_LEVEL,
                inClan ? clanDonated : 0, inClan ? clanReceived : 0);
    }

    public Account withClanStats(int newClanDonated, int newClanReceived) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName, clanBadgeId,
                clanLevel, Math.max(0, newClanDonated), Math.max(0, newClanReceived));
    }

    /** Returns a copy with the clan war preference (1 = green, 0 = red). */
    public Account withWarPreference(int newWarPreference) {
        return copy(userToken, region, name, tutorialSteps, nameChosen, townHallLevel,
                avatarLevel, experience, gems, gold, elixir, darkElixir, trophies, leagueId,
                attacksWon, defensesWon, attacksLost, clanId, clanRole, clanName, clanBadgeId,
                clanLevel, clanDonated, clanReceived, newWarPreference == 0 ? 0 : 1);
    }
}
