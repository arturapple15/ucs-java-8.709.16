package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.Clan;
import com.ucs.server.model.ClanStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.AllianceFullEntryMessage;
import com.ucs.server.packets.AllianceStreamMessage;
import com.ucs.server.packets.AllianceWarHistoryMessage;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.packets.BookmarkMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaderboardAndClanLoginTest {

    @TempDir
    Path tempDir;

    @Test
    void leaderboardMessagesUseJsonPlayersAndClansSortedByTrophies() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore seedPlayers = AccountStore.open(playersDir);
        seedPlayers.put(Account.starter(1001L, "tok-1", "RU").withName("Alpha")
                .withAvatarProgress(5, 100).withTrophies(1500).withLeagueId(2));
        seedPlayers.savePlayerNow(seedPlayers.findPlayer(1001L));
        seedPlayers.put(Account.starter(1002L, "tok-2", "RU").withName("Beta")
                .withAvatarProgress(4, 100).withTrophies(1200).withLeagueId(2));
        seedPlayers.savePlayerNow(seedPlayers.findPlayer(1002L));
        seedPlayers.put(Account.starter(1003L, "tok-3", "EN").withName("Gamma")
                .withAvatarProgress(3, 100).withTrophies(1800).withLeagueId(3));
        seedPlayers.savePlayerNow(seedPlayers.findPlayer(1003L));

        ClanStore seedClans = ClanStore.open(clansDir);
        Clan clan = seedClans.create();
        clan.setName("TopClan");
        clan.setBadgeId(42);
        clan.setLevel(3);
        Clan.Member member = new Clan.Member(1001L, "Alpha", Clan.ROLE_LEADER, 5, 2,
                1500, 0, 0, System.currentTimeMillis() / 1000L);
        clan.addMember(member);
        seedClans.save(clan);

        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long requesterId = 2000L;
        String token = "token-requester";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(requesterId, token, "ru-RU", sequence(24, 1));
            client.readLoginOk(requesterId, token, "RU", 8, 709, 16);
            client.decryptNextServerFrame(AvatarStreamMessage.ID);
            byte[] homeBody = client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            client.decryptNextServerFrame(BookmarkMessage.ID);
            // Claim a name/trophies/league so the requester appears in all three lists.
            PlayerState requester = accountStore.findPlayer(requesterId);
            requester.replaceAccount(requester.account().withName("Me")
                    .withTrophies(1000).withLeagueId(2));
            accountStore.savePlayerNow(requester);
            assertTrue(homeBody.length > 0);

            // 14403 -> 24403 GlobalPlayers: all regions sorted desc (Gamma, Alpha, Beta, Me).
            client.sendEncryptedFrame(14_403, new byte[0]);
            ByteReader global = new ByteReader(
                    client.decryptNextServerFrame(24_403));
            assertEquals(4, global.readInt());
            assertEquals(1003L, global.readLong());
            assertEquals("Gamma", global.readString());
            assertEquals(1, global.readInt());
            assertEquals(1800, global.readInt());

            // 14404 -> 24404 LocalPlayers: RU region = Alpha, Beta, Me.
            client.sendEncryptedFrame(14_404, new byte[0]);
            ByteReader local = new ByteReader(client.decryptNextServerFrame(24_404));
            assertEquals(3, local.readInt());
            assertEquals(1001L, local.readLong());
            assertEquals("Alpha", local.readString());
            assertEquals(1, local.readInt());
            assertEquals(1500, local.readInt());

            // 14503 -> 24503 LeaguePlayers: league 2 = Alpha, Beta, Me.
            client.sendEncryptedFrame(14_503, new byte[0]);
            ByteReader league = new ByteReader(client.decryptNextServerFrame(24_503));
            int seasonEnd = league.readInt();
            assertTrue(seasonEnd > 0 && seasonEnd <= 31 * 24 * 3600,
                    "season end is UTC seconds until next month");
            assertEquals(3, league.readInt());
            assertEquals(1001L, league.readLong());
            assertEquals("Alpha", league.readString());
            assertEquals(1, league.readInt());
            assertEquals(1500, league.readInt());

            // 14401 -> 24401 GlobalAlliances: TopClan with member trophies 1500.
            client.sendEncryptedFrame(14_401, new ByteWriter().writeLong(0L).toByteArray());
            ByteReader alliances = new ByteReader(client.decryptNextServerFrame(24_401));
            assertEquals(1, alliances.readInt());
            assertEquals(clan.id(), alliances.readLong());
            assertEquals("TopClan", alliances.readString());
            assertEquals(1, alliances.readInt());
            assertEquals(1500, alliances.readInt());

            // 14402 -> 24402 LocalAlliances.
            client.sendEncryptedFrame(14_402, new byte[0]);
            ByteReader localAlliances = new ByteReader(client.decryptNextServerFrame(24_402));
            assertEquals(1, localAlliances.readInt());
            assertEquals(clan.id(), localAlliances.readLong());

            // 14406 -> 24405 PreviousGlobalPlayers: empty but well-formed (count + prev month/year).
            client.sendEncryptedFrame(14_406, new byte[0]);
            byte[] previous = client.decryptNextServerFrame(24_405);
            ByteReader prev = new ByteReader(previous);
            assertEquals(0, prev.readInt());
            assertTrue(prev.remaining() >= 8, "previous season footer must still be present");
        } finally {
            server.close();
        }
    }

    @Test
    void emptyLeaderboardsStillReturnValidHeaders() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long userId = 3000L;
        String token = "token-empty";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 5));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.decryptNextServerFrame(AvatarStreamMessage.ID);
            client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            client.decryptNextServerFrame(BookmarkMessage.ID);

            client.sendEncryptedFrame(14_401, new ByteWriter().writeLong(0L).toByteArray());
            ByteReader alliances = new ByteReader(client.decryptNextServerFrame(24_401));
            assertEquals(0, alliances.readInt());
            assertTrue(alliances.remaining() >= 20, "global alliance footer is present with 0 entries");

            client.sendEncryptedFrame(14_402, new byte[0]);
            assertEquals(0, new ByteReader(client.decryptNextServerFrame(24_402)).readInt());

            client.sendEncryptedFrame(14_503, new byte[0]);
            ByteReader league = new ByteReader(client.decryptNextServerFrame(24_503));
            assertTrue(league.readInt() > 0);
            assertEquals(1, league.readInt(), "own league always contains the requester");
            assertEquals(userId, league.readLong());
            assertEquals("NoNameYet", league.readString());
        } finally {
            server.close();
        }
    }

    @Test
    void clanMemberLoginPushesFullEntryStreamAndWarHistoryBeforeAvatarStreamAndHome() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        long userId = 4000L;
        String token = "token-clan-login";
        AccountStore seedPlayers = AccountStore.open(playersDir);
        seedPlayers.put(Account.starter(userId, token, "RU").withName("ClanMember")
                .withClanProfile(1L, "LoginClan", 777, Clan.ROLE_LEADER, 2));
        seedPlayers.savePlayerNow(seedPlayers.findPlayer(userId));
        ClanStore seedClans = ClanStore.open(clansDir);
        Clan clan = seedClans.create();
        clan.setName("LoginClan");
        clan.setDescription("Login description");
        clan.setBadgeId(777);
        clan.setLevel(2);
        clan.addMember(new Clan.Member(userId, "ClanMember", Clan.ROLE_LEADER, 1, 0, 0,
                0, 0, System.currentTimeMillis() / 1000L));
        seedClans.save(clan);

        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 9));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);

            byte[] fullEntry = client.decryptNextServerFrame(AllianceFullEntryMessage.ID);
            ByteReader fr = new ByteReader(fullEntry);
            assertEquals("Login description", fr.readString());
            assertEquals(0, fr.readInt());
            assertEquals(0, fr.readInt());
            assertEquals(0, fr.readByte());
            assertEquals(0, fr.readByte());
            assertEquals(0, fr.readInt());
            assertEquals(clan.id(), fr.readLong());

            byte[] stream = client.decryptNextServerFrame(AllianceStreamMessage.ID);
            ByteReader sr = new ByteReader(stream);
            assertEquals(0, sr.readInt());
            assertEquals(0, sr.readInt());

            byte[] warHistory = client.decryptNextServerFrame(AllianceWarHistoryMessage.ID);
            ByteReader wr = new ByteReader(warHistory);
            assertEquals(1, wr.readInt());
            assertEquals(clan.id(), wr.readLong());
            assertEquals("LoginClan", wr.readString());

            // Mandatory clan packets precede AvatarStream / OwnHomeData / Bookmark.
            client.decryptNextServerFrame(AvatarStreamMessage.ID);
            client.decryptNextServerFrame(OwnHomeDataMessage.ID);
            client.decryptNextServerFrame(BookmarkMessage.ID);
        } finally {
            server.close();
        }
    }
}
