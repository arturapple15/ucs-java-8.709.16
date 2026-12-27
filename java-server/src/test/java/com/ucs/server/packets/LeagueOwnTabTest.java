package com.ucs.server.packets;

import com.ucs.server.data.GameData;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.ClanStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Own-league resolution: leagueId is derived from trophies and 24503 always includes the requester. */
class LeagueOwnTabTest {

    private static final long START = 1_800_000_000L;
    private static final long NOW = 1_790_000_000L;

    @TempDir
    Path tempDir;

    @Test
    void zeroLeagueInSaveIsDerivedFromTrophiesOnLoadAndAfterScoreChanges() throws Exception {
        MutableClock clock = new MutableClock(START);
        AccountStore store = AccountStore.open(tempDir.resolve("players"));
        Account raw = Account.starter(851_401_618L, "tok", "RU")
                .withName("artur").withAvatarProgress(5, 100).withTrophies(474);
        PlayerState state = PlayerState.starter(raw, "{\"buildings\":[]}", GameData.getDefault(), clock);
        assertEquals(0, raw.leagueId());
        assertEquals(1, state.account().leagueId(), "474 trophies = Bronze3 (row 1)");

        state.setTrophies(1500);
        assertEquals(7, state.account().leagueId(), "1500 trophies = Gold3 (row 7)");
        state.setTrophies(474);
        assertEquals(1, state.account().leagueId());

        store.put(state.account());
        store.savePlayerNow(store.findPlayer(851_401_618L));
        AccountStore reopened = AccountStore.open(tempDir.resolve("players"));
        assertTrue(reopened.allAccounts().stream()
                .anyMatch(a -> a.userId() == 851_401_618L && a.leagueId() == 1));
    }

    @Test
    void leaguePlayersAlwaysContainsRequesterWithRankTrophiesAndSeason() throws Exception {
        Account self = Account.starter(42L, "tok", "RU")
                .withAvatarProgress(5, 100).withTrophies(474).withLeagueId(1);
        Account other = Account.starter(43L, "tok2", "RU")
                .withName("Other").withAvatarProgress(4, 100).withTrophies(450).withLeagueId(1);
        byte[] body = LeaderboardMessages.leaguePlayers(self, List.of(other), new ClanStore(), 1, NOW);
        ByteReader reader = new ByteReader(body);
        int seasonRemaining = reader.readInt();
        assertTrue(seasonRemaining > 0 && seasonRemaining <= 31 * 24 * 3600,
                "UTC seconds until next month");
        assertEquals(2, reader.readInt());
        assertEquals(42L, reader.readLong(), "requester is first (higher trophies)");
        assertEquals("NoNameYet", reader.readString());
        assertEquals(1, reader.readInt());
        assertEquals(474, reader.readInt());
    }
}
