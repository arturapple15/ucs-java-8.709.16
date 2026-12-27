package com.ucs.server.packets;

import com.ucs.server.model.Account;
import com.ucs.server.model.Clan;
import com.ucs.server.model.ClanStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Leaderboard / league server messages for the 8.709.16 client, ported from the C# reference:
 * 24401 GlobalAlliances, 24402 LocalAlliances, 24403 GlobalPlayers, 24404 LocalPlayers,
 * 24405 PreviousGlobalPlayers and 24503 LeaguePlayers.
 *
 * <p>Player data comes from {@code players/*.json} (via {@link AccountStore} snapshots) and
 * clan data from {@code clans/*.json} (via {@link ClanStore}). Lists are sorted by trophies
 * descending with a stable userId tie-breaker and capped to the C# limits, so an empty or
 * single-player server still produces well-formed payloads.</p>
 */
public final class LeaderboardMessages {

    public static final int GLOBAL_ALLIANCES_ID = 24_401;
    public static final int LOCAL_ALLIANCES_ID = 24_402;
    public static final int GLOBAL_PLAYERS_ID = 24_403;
    public static final int LOCAL_PLAYERS_ID = 24_404;
    public static final int PREVIOUS_GLOBAL_PLAYERS_ID = 24_405;
    public static final int LEAGUE_PLAYERS_ID = 24_503;

    public static final int MAX_PLAYERS = 200;
    public static final int MAX_LEAGUE_PLAYERS = 50;
    public static final int MAX_ALLIANCES = 200;

    private LeaderboardMessages() {
    }

    /** UTC season boundary used by the player leaderboard footer and league tab. */
    public record SeasonInfo(int secondsUntilNextMonth, int year, int month,
                             int previousMonth, int previousYear) {
        public static SeasonInfo at(long nowSeconds) {
            Instant instant = Instant.ofEpochSecond(nowSeconds);
            ZonedDateTime utc = instant.atZone(ZoneOffset.UTC);
            ZonedDateTime nextMonth = utc.withDayOfMonth(1)
                    .withHour(0).withMinute(0).withSecond(0).withNano(0)
                    .plusMonths(1);
            long remaining = Math.max(0L, nextMonth.toEpochSecond() - nowSeconds);
            int year = utc.getYear();
            int month = utc.getMonthValue();
            return new SeasonInfo(
                    (int) Math.min(Integer.MAX_VALUE, remaining),
                    year,
                    month,
                    month == 1 ? 12 : month - 1,
                    month == 1 ? year - 1 : year);
        }
    }

    public static byte[] globalPlayers(List<Account> accounts, ClanStore clans, long nowSeconds) {
        List<Account> ranked = rankedPlayers(accounts, null, null, MAX_PLAYERS);
        ByteWriter data = new ByteWriter(64 + ranked.size() * 96);
        data.writeInt(ranked.size());
        int index = 0;
        for (Account account : ranked) {
            data.writeLong(account.userId());
            data.writeString(account.name());
            data.writeInt(index + 1);
            data.writeInt(account.trophies());
            data.writeInt(index + 1);
            data.writeInt(account.avatarLevel());
            data.writeInt(0);
            data.writeInt(index);
            data.writeInt(0);
            data.writeInt(1);
            data.writeInt(account.leagueId());
            data.writeString(regionUpper(account.region()));
            data.writeLong(account.userId());
            data.writeInt(1);
            data.writeInt(1);
            writeAlliance(data, account, clans);
            index++;
        }
        SeasonInfo season = SeasonInfo.at(nowSeconds);
        data.writeInt(0); // previous season entries (no snapshot stored)
        data.writeInt(season.secondsUntilNextMonth());
        data.writeInt(season.year());
        data.writeInt(season.month());
        data.writeInt(season.previousYear());
        data.writeInt(season.previousMonth());
        return data.toByteArray();
    }

    public static byte[] localPlayers(Account self, List<Account> accounts, ClanStore clans,
                                      long nowSeconds) {
        String region = self == null ? null : regionUpper(self.region());
        List<Account> candidates = new ArrayList<>();
        if (self != null) {
            candidates.add(self);
        }
        if (accounts != null) {
            for (Account account : accounts) {
                if (account == null || (self != null && account.userId() == self.userId())) {
                    continue;
                }
                if (!eligible(account)) {
                    continue;
                }
                if (region == null || !regionUpper(account.region()).equals(region)) {
                    continue;
                }
                candidates.add(account);
                if (candidates.size() >= MAX_PLAYERS) {
                    break;
                }
            }
        }
        candidates.sort(playerOrder());
        if (candidates.size() > MAX_PLAYERS) {
            candidates = new ArrayList<>(candidates.subList(0, MAX_PLAYERS));
        }
        ByteWriter data = new ByteWriter(64 + candidates.size() * 96);
        data.writeInt(candidates.size());
        int index = 0;
        for (Account account : candidates) {
            data.writeLong(account.userId());
            data.writeString(account.name());
            data.writeInt(index + 1);
            data.writeInt(account.trophies());
            data.writeInt(index + 1);
            data.writeInt(account.avatarLevel());
            data.writeInt(0);
            data.writeInt(1);
            data.writeInt(0);
            data.writeInt(1);
            data.writeInt(account.leagueId());
            data.writeString(regionUpper(account.region()));
            data.writeLong(account.userId());
            data.writeInt(1);
            data.writeInt(1);
            writeAlliance(data, account, clans);
            index++;
        }
        return data.toByteArray();
    }

    public static byte[] leaguePlayers(Account self, List<Account> accounts, ClanStore clans,
                                       int leagueId, long nowSeconds) {
        List<Account> ranked = new ArrayList<>();
        if (self != null) {
            ranked.add(self);
        }
        if (accounts != null) {
            for (Account account : accounts) {
                if (account == null || (self != null && account.userId() == self.userId())
                        || !eligible(account) || account.leagueId() != leagueId) {
                    continue;
                }
                ranked.add(account);
                if (ranked.size() >= MAX_LEAGUE_PLAYERS) {
                    break;
                }
            }
        }
        ranked.sort(playerOrder());
        if (ranked.size() > MAX_LEAGUE_PLAYERS) {
            boolean selfDropped = self != null && !ranked.subList(0, MAX_LEAGUE_PLAYERS).contains(self);
            ranked = new ArrayList<>(ranked.subList(0, MAX_LEAGUE_PLAYERS));
            if (selfDropped) {
                ranked.set(ranked.size() - 1, self);
                ranked.sort(playerOrder());
            }
        }
        ByteWriter data = new ByteWriter(64 + ranked.size() * 96);
        data.writeInt(SeasonInfo.at(nowSeconds).secondsUntilNextMonth());
        data.writeInt(ranked.size());
        int rank = 1;
        for (Account account : ranked) {
            Clan clan = allianceOf(account, clans);
            long allianceId = clan == null ? 0L : clan.id();
            data.writeLong(account.userId());
            data.writeString(account.name());
            data.writeInt(rank);
            data.writeInt(account.trophies());
            data.writeInt(rank);
            data.writeInt(account.avatarLevel());
            data.writeInt(200);
            data.writeInt(rank);
            data.writeInt(100);
            data.writeInt(1);
            data.writeLong(allianceId);
            data.writeInt(1);
            data.writeInt(1);
            if (clan != null) {
                data.writeByte(1);
                data.writeLong(clan.id());
                data.writeString(clan.name());
                data.writeInt(clan.badgeId());
                data.writeLong(rank);
            } else {
                data.writeByte(0);
            }
            rank++;
        }
        return data.toByteArray();
    }

    public static byte[] globalAlliances(List<Clan> clans, long nowSeconds) {
        List<Clan> ranked = rankedClans(clans);
        ByteWriter data = new ByteWriter(64 + ranked.size() * 64);
        data.writeInt(ranked.size());
        writeAllianceEntries(data, ranked);
        SeasonInfo season = SeasonInfo.at(nowSeconds);
        data.writeInt(season.secondsUntilNextMonth());
        data.writeInt(3);
        data.writeInt(50_000);
        data.writeInt(30_000);
        data.writeInt(15_000);
        return data.toByteArray();
    }

    public static byte[] localAlliances(List<Clan> clans) {
        List<Clan> ranked = rankedClans(clans);
        ByteWriter data = new ByteWriter(64 + ranked.size() * 64);
        data.writeInt(ranked.size());
        writeAllianceEntries(data, ranked);
        return data.toByteArray();
    }

    public static byte[] previousGlobalPlayers(long nowSeconds) {
        SeasonInfo season = SeasonInfo.at(nowSeconds);
        return new ByteWriter(12)
                .writeInt(0) // no stored previous-season entries
                .writeInt(season.previousMonth())
                .writeInt(season.previousYear())
                .toByteArray();
    }

    private static void writeAllianceEntries(ByteWriter data, List<Clan> ranked) {
        int rank = 1;
        for (Clan clan : ranked) {
            data.writeLong(clan.id());
            data.writeString(clan.name());
            data.writeInt(rank);
            data.writeInt(clan.totalTrophies());
            data.writeInt(rank);
            data.writeInt(clan.badgeId());
            data.writeInt(clan.memberCount());
            data.writeInt(0);
            data.writeInt(clan.level());
            rank++;
        }
    }

    private static List<Account> rankedPlayers(List<Account> accounts, Integer leagueId,
                                               String region, int limit) {
        List<Account> result = new ArrayList<>();
        if (accounts == null) {
            return result;
        }
        for (Account account : accounts) {
            if (!eligible(account)) {
                continue;
            }
            if (leagueId != null && account.leagueId() != leagueId) {
                continue;
            }
            if (region != null && !regionUpper(account.region()).equals(region)) {
                continue;
            }
            result.add(account);
        }
        result.sort(playerOrder());
        if (result.size() > limit) {
            return new ArrayList<>(result.subList(0, limit));
        }
        return result;
    }

    private static List<Clan> rankedClans(List<Clan> clans) {
        List<Clan> result = new ArrayList<>();
        if (clans == null) {
            return result;
        }
        for (Clan clan : clans) {
            if (clan != null && clan.memberCount() > 0) {
                result.add(clan);
            }
        }
        result.sort(Comparator.comparingInt(Clan::totalTrophies).reversed()
                .thenComparingLong(Clan::id));
        if (result.size() > MAX_ALLIANCES) {
            return new ArrayList<>(result.subList(0, MAX_ALLIANCES));
        }
        return result;
    }

    private static Comparator<Account> playerOrder() {
        return Comparator.comparingInt(Account::trophies).reversed()
                .thenComparingLong(Account::userId);
    }

    /** Mirrors C# filters: avatar level >= 1 and a chosen name. */
    private static boolean eligible(Account account) {
        return account != null
                && account.avatarLevel() >= 1
                && account.name() != null
                && !account.name().isEmpty()
                && !Account.DEFAULT_NAME.equals(account.name());
    }

    private static String regionUpper(String region) {
        return region == null ? "" : region.toUpperCase(Locale.ROOT);
    }

    private static Clan allianceOf(Account account, ClanStore clans) {
        if (account == null || account.clanId() <= 0 || clans == null) {
            return null;
        }
        Clan clan = clans.find(account.clanId()).orElse(null);
        if (clan == null || clan.member(account.userId()) == null) {
            return null;
        }
        return clan;
    }

    private static void writeAlliance(ByteWriter data, Account account, ClanStore clans) {
        Clan clan = allianceOf(account, clans);
        if (clan != null) {
            data.writeByte(1);
            data.writeLong(clan.id());
            data.writeString(clan.name());
            data.writeInt(clan.badgeId());
        } else {
            data.writeByte(0);
        }
    }
}
