package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.Clan;
import com.ucs.server.model.ClanStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import com.ucs.server.packets.AllianceStreamEntryMessage;
import com.ucs.server.packets.AllianceStreamMessage;
import com.ucs.server.packets.AvailableServerCommandMessage;
import com.ucs.server.packets.ChangeAvatarNameMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.packets.OwnHomeDataMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two simultaneous profiles on one LAN server: separate saves, clan, chat, donations, leaderboards. */
class MultiProfileIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void twoProfilesLoginSimultaneouslyShareClanChatAndLeaderboards() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 20, false), accountStore, clanStore);
        server.start();
        long aliceId = 910_001L;
        long bobId = 910_002L;
        try (TestClient alice = new TestClient(port); TestClient bob = new TestClient(port)) {
            login(alice, aliceId, "token-alice", 24, 1);
            login(bob, bobId, "token-bob", 24, 31);

            PlayerState aliceState = accountStore.findPlayer(aliceId);
            PlayerState bobState = accountStore.findPlayer(bobId);
            assertTrue(aliceState != null && bobState != null && aliceState != bobState,
                    "each userId must have its own PlayerState");

            alice.sendEncryptedFrame(ChangeAvatarNameMessage.ID,
                    new ByteWriter().writeString("Alice").toByteArray());
            assertEquals("Alice", alice.readAvatarNameChangeOk());
            bob.sendEncryptedFrame(ChangeAvatarNameMessage.ID,
                    new ByteWriter().writeString("Bob").toByteArray());
            assertEquals("Bob", bob.readAvatarNameChangeOk());
            aliceState.setTrophies(474);
            bobState.setTrophies(460);
            accountStore.savePlayerNow(aliceState);
            accountStore.savePlayerNow(bobState);
            assertTrue(Files.isRegularFile(playersDir.resolve(aliceId + ".json")));
            assertTrue(Files.isRegularFile(playersDir.resolve(bobId + ".json")));
            assertEquals("Alice", accountStore.findPlayer(aliceId).account().name());
            assertEquals("Bob", accountStore.findPlayer(bobId).account().name());

            // Alice creates a clan, Bob joins: both member entries and join event on both sessions.
            alice.sendEncryptedFrame(14_301, new ByteWriter()
                    .writeString("LanClan").writeString("two profiles").writeInt(777)
                    .writeInt(0).writeInt(0).writeInt(1).writeInt(32_000_001)
                    .writeByte(0).toByteArray());
            ByteReader created = new ByteReader(
                    alice.decryptNextServerFrame(AvailableServerCommandMessage.ID));
            assertEquals(AvailableServerCommandMessage.CMD_JOINED_ALLIANCE, created.readInt());
            long clanId = created.readLong();
            alice.decryptNextServerFrame(AvailableServerCommandMessage.ID);

            bob.sendEncryptedFrame(14_305, new ByteWriter().writeLong(clanId).toByteArray());
            bob.decryptNextServerFrame(AvailableServerCommandMessage.ID); // joined
            bob.decryptNextServerFrame(AvailableServerCommandMessage.ID); // role update
            bob.decryptNextServerFrame(AllianceStreamMessage.ID); // 24311 stream
            assertJoinEvent(bob.decryptNextServerFrame(AllianceStreamEntryMessage.ID), bobId);
            assertJoinEvent(alice.decryptNextServerFrame(AllianceStreamEntryMessage.ID), bobId);

            Clan clan = clanStore.find(clanId).orElseThrow();
            assertEquals(2, clan.memberCount());
            assertTrue(clan.hasMember(aliceId) && clan.hasMember(bobId));
            assertEquals(934, clan.totalTrophies());
            assertTrue(Files.isRegularFile(clansDir.resolve(clanId + ".json")));

            // Bob's clan chat 14315 -> 24312 broadcast to both online members.
            bob.sendEncryptedFrame(14_315,
                    new ByteWriter().writeString("hello from Bob").toByteArray());
            assertChat(alice.decryptNextServerFrame(AllianceStreamEntryMessage.ID), bobId, "hello from Bob");
            assertChat(bob.decryptNextServerFrame(AllianceStreamEntryMessage.ID), bobId, "hello from Bob");

            // Global player leaderboard 14403 -> 24403 contains both profiles.
            alice.sendEncryptedFrame(14_403, new byte[0]);
            ByteReader global = new ByteReader(alice.decryptNextServerFrame(24_403));
            assertEquals(2, global.readInt());
            assertEquals(aliceId, global.readLong());
            assertEquals("Alice", global.readString());
            assertEquals(1, global.readInt());
            assertEquals(474, global.readInt());

            // Local player leaderboard 14404 -> 24404 also contains both (RU region).
            bob.sendEncryptedFrame(14_404, new byte[0]);
            ByteReader local = new ByteReader(bob.decryptNextServerFrame(24_404));
            assertEquals(2, local.readInt());
            assertEquals(aliceId, local.readLong());
            assertEquals("Alice", local.readString());
            assertEquals(1, local.readInt());
            assertEquals(474, local.readInt());

            // League leaderboard 14503 -> 24503: both are Bronze3 (league 1) from 474/460 trophies.
            alice.sendEncryptedFrame(14_503, new byte[0]);
            ByteReader league = new ByteReader(alice.decryptNextServerFrame(24_503));
            assertTrue(league.readInt() > 0, "UTC season remaining");
            assertEquals(2, league.readInt());
            assertEquals(aliceId, league.readLong());
            assertEquals("Alice", league.readString());
            assertEquals(1, league.readInt());
            assertEquals(474, league.readInt());

            // Alliance leaderboard 14401 -> 24401 includes the shared clan with both members' trophies.
            alice.sendEncryptedFrame(14_401, new ByteWriter().writeLong(0L).toByteArray());
            ByteReader alliances = new ByteReader(alice.decryptNextServerFrame(24_401));
            assertEquals(1, alliances.readInt());
            assertEquals(clanId, alliances.readLong());
            assertEquals("LanClan", alliances.readString());
            assertEquals(1, alliances.readInt());
            assertEquals(934, alliances.readInt());

            // Both encrypted sessions remain independent and alive after all broadcasts.
            alice.sendKeepAliveAndExpectOk();
            bob.sendKeepAliveAndExpectOk();
            assertFalse(accountStore.findPlayer(aliceId) == accountStore.findPlayer(bobId));
        } finally {
            server.close();
        }

        AccountStore reopened = AccountStore.open(playersDir);
        PlayerState aliceReloaded = reopened.loginPlayer(aliceId, 0L, null, "RU");
        PlayerState bobReloaded = reopened.loginPlayer(bobId, 0L, null, "RU");
        assertNotSame(aliceReloaded, bobReloaded);
        assertEquals("Alice", aliceReloaded.account().name());
        assertEquals("Bob", bobReloaded.account().name());
        assertEquals(474, aliceReloaded.account().trophies());
        assertEquals(460, bobReloaded.account().trophies());
        assertEquals(clanIdOf(clansDir), aliceReloaded.account().clanId());
        assertEquals(clanIdOf(clansDir), bobReloaded.account().clanId());
        Clan reloadedClan = ClanStore.open(clansDir).find(clanIdOf(clansDir)).orElseThrow();
        assertEquals(2, reloadedClan.memberCount());
    }

    private static long clanIdOf(Path clansDir) throws Exception {
        try (var stream = Files.list(clansDir)) {
            Path file = stream.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow();
            String name = file.getFileName().toString();
            return Long.parseLong(name.substring(0, name.length() - 5));
        }
    }

    private static void login(TestClient client, long userId, String token, int seqLen, int seqStart)
            throws Exception {
        client.handshake();
        client.sendLogin(userId, token, "ru-RU", sequence(seqLen, seqStart));
        client.readLoginOk(userId, token, "RU", 8, 709, 16);
        client.readOwnHomeData(userId);
    }

    private static void assertJoinEvent(byte[] body, long memberId) {
        ByteReader r = new ByteReader(body);
        assertEquals(Clan.STREAM_EVENT, r.readInt());
        assertEquals(0, r.readInt());
        r.readInt(); // id
        assertEquals(3, r.readByte());
        assertEquals(memberId, r.readLong()); // senderId
        r.readLong(); // homeId
        r.readString(); // senderName
        r.readInt(); // level
        r.readInt(); // league
        r.readInt(); // role
        r.readInt(); // age
        assertEquals(Clan.EVENT_JOIN, r.readInt());
        assertEquals(memberId, r.readLong());
        r.readString();
    }

    private static void assertChat(byte[] body, long senderId, String message) {
        ByteReader r = new ByteReader(body);
        assertEquals(Clan.STREAM_CHAT, r.readInt());
        assertEquals(0, r.readInt());
        r.readInt(); // id
        assertEquals(3, r.readByte());
        assertEquals(senderId, r.readLong());
        r.readLong(); // homeId
        r.readString(); // senderName
        r.readInt(); // level
        r.readInt(); // league
        r.readInt(); // role
        r.readInt(); // age
        assertEquals(message, r.readString());
    }
}
