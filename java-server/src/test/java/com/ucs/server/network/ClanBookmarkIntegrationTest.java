package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.json.Json;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.Clan;
import com.ucs.server.model.ClanStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import com.ucs.server.packets.AddToBookmarkMessage;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.packets.BookmarkListMessage;
import com.ucs.server.packets.BookmarkMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.packets.RemoveFromBookmarkMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Clan bookmark add/list/remove/persistence over the real encrypted protocol. */
class ClanBookmarkIntegrationTest {

    private static final long USER_ID = 810_001L;
    private static final String TOKEN = "token-bookmark";

    @TempDir
    Path tempDir;

    @Test
    void bookmarkAddListReloadAndRemoveSurviveLoginWithoutDisconnect() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        ClanStore seedClans = ClanStore.open(clansDir);
        Clan seeded = seedClans.create();
        seeded.setName("BookmarkedClan");
        seeded.setDescription("saved clan");
        seeded.setBadgeId(4242);
        seedClans.save(seeded);
        long clanId = seeded.id();

        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 20, false),
                AccountStore.open(playersDir), ClanStore.open(clansDir));
        server.start();
        try (TestClient client = new TestClient(port)) {
            loginAndReadBookmarks(client, 24, 1, List.of());

            // 14343 AddToBookmark -> 24343 ack byte 1, persisted immediately.
            client.sendEncryptedFrame(14_343, new ByteWriter().writeLong(clanId).toByteArray());
            byte[] ack = client.decryptNextServerFrame(AddToBookmarkMessage.RESPONSE_ID);
            assertEquals(1, new ByteReader(ack).readByte());
            assertTrue(playerJson(playersDir).contains("\"bookmark\":[{\"id\":" + clanId + "}]"));

            // 14341 AskForBookmark -> 24341 count + full clan entry.
            client.sendEncryptedFrame(14_341, new byte[0]);
            ByteReader list = new ByteReader(client.decryptNextServerFrame(BookmarkListMessage.ID));
            assertEquals(1, list.readInt());
            readFullEntry(list, clanId, "BookmarkedClan", 4242);
            assertTrue(list.endOfStream());

            // A missing clan id is accepted as ack but pruned from the list and save.
            client.sendEncryptedFrame(14_343, new ByteWriter().writeLong(999_999L).toByteArray());
            client.decryptNextServerFrame(AddToBookmarkMessage.RESPONSE_ID);
            client.sendEncryptedFrame(14_341, new byte[0]);
            ByteReader pruned = new ByteReader(client.decryptNextServerFrame(BookmarkListMessage.ID));
            assertEquals(1, pruned.readInt());
            readFullEntry(pruned, clanId, "BookmarkedClan", 4242);
            assertTrue(pruned.endOfStream());

            client.sendKeepAliveAndExpectOk();
            client.sendKeepAliveAndExpectOk();
        }

        // Fresh stores/server: bookmark is restored from players/<id>.json on next login.
        int port2 = findFreePort();
        NetworkServer server2 = new NetworkServer(
                new ServerConfig(port2, "8.709.16", 20, false),
                AccountStore.open(playersDir), ClanStore.open(clansDir));
        server2.start();
        try (TestClient client = new TestClient(port2)) {
            loginAndReadBookmarks(client, 24, 7, List.of(clanId));
            client.sendEncryptedFrame(14_341, new byte[0]);
            ByteReader list = new ByteReader(client.decryptNextServerFrame(BookmarkListMessage.ID));
            assertEquals(1, list.readInt());
            readFullEntry(list, clanId, "BookmarkedClan", 4242);

            // 14344 RemoveFromBookmark -> 24344 ack byte 1.
            client.sendEncryptedFrame(14_344, new ByteWriter().writeLong(clanId).toByteArray());
            byte[] ack = client.decryptNextServerFrame(RemoveFromBookmarkMessage.RESPONSE_ID);
            assertEquals(1, new ByteReader(ack).readByte());
            client.sendEncryptedFrame(14_341, new byte[0]);
            assertEquals(0, new ByteReader(client.decryptNextServerFrame(BookmarkListMessage.ID)).readInt());
            assertTrue(playerJson(playersDir).contains("\"bookmark\":[]"));
            client.sendKeepAliveAndExpectOk();
        } finally {
            server2.close();
        }

        // Reconnect after removal: login bookmark payload is empty again.
        int port3 = findFreePort();
        NetworkServer server3 = new NetworkServer(
                new ServerConfig(port3, "8.709.16", 20, false),
                AccountStore.open(playersDir), ClanStore.open(clansDir));
        server3.start();
        try (TestClient client = new TestClient(port3)) {
            loginAndReadBookmarks(client, 24, 13, List.of());
            client.sendEncryptedFrame(14_341, new byte[0]);
            assertEquals(0, new ByteReader(client.decryptNextServerFrame(BookmarkListMessage.ID)).readInt());
        } finally {
            server3.close();
        }
    }

    private static String playerJson(Path playersDir) throws Exception {
        Path file = playersDir.resolve(USER_ID + ".json");
        assertTrue(Files.isRegularFile(file), "players/<userId>.json must exist");
        Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        assertNotNull(root);
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static void loginAndReadBookmarks(TestClient client, int seqLen, int seqStart,
                                              List<Long> expected) throws Exception {
        client.handshake();
        client.sendLogin(USER_ID, TOKEN, "ru-RU", sequence(seqLen, seqStart));
        client.readLoginOk(USER_ID, TOKEN, "RU", 8, 709, 16);
        client.decryptNextServerFrame(AvatarStreamMessage.ID);
        client.decryptNextServerFrame(OwnHomeDataMessage.ID);
        ByteReader bookmark = new ByteReader(client.decryptNextServerFrame(BookmarkMessage.ID));
        assertEquals(expected.size(), bookmark.readInt());
        for (Long id : expected) {
            assertEquals(id.longValue(), bookmark.readLong());
        }
        assertTrue(bookmark.endOfStream());
    }

    private static void readFullEntry(ByteReader r, long clanId, String name, int badge) {
        assertEquals(clanId, r.readLong());
        assertEquals(name, r.readString());
        assertEquals(badge, r.readInt());
        r.readInt(); // type
        r.readInt(); // memberCount
        r.readInt(); // totalTrophies
        r.readInt(); // requiredTrophies
        r.readInt(); // wonWars
        r.readInt(); // lostWars
        r.readInt(); // drawWars
        assertEquals(20_000_001, r.readInt());
        r.readInt(); // warFrequency
        r.readInt(); // origin
        r.readInt(); // exp
        r.readInt(); // level
        r.readInt(); // unknown 0
        r.readInt(); // unknown 0
        r.readByte(); // warLogPublic
        r.readByte(); // friendlyWar
    }
}
