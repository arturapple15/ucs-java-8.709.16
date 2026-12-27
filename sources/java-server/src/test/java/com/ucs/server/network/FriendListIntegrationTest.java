package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.json.Json;
import com.ucs.server.model.AccountStore;
import com.ucs.server.packets.FriendListMessage;
import com.ucs.server.packets.FriendListUpdateMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FriendListIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void friendRequestAcceptListAndRemovePersistInPlayerJson() throws Exception {
        Path playersDir = tempDir.resolve("players");
        AccountStore store = AccountStore.open(playersDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long alice = 740_001L;
        long bob = 740_002L;
        try (TestClient a = new TestClient(port); TestClient b = new TestClient(port)) {
            login(a, alice, "token-alice", 21);
            login(b, bob, "token-bob", 31);

            // Empty friend list matches the C# 20105 stub (0, 0, empty slots).
            a.sendEncryptedFrame(10_504, new byte[0]);
            byte[] emptyList = a.decryptNextServerFrame(FriendListMessage.ID);
            assertEquals(12, emptyList.length);
            ByteReader er = new ByteReader(emptyList);
            assertEquals(0, er.readInt());
            assertEquals(0, er.readInt());
            assertEquals(0, er.readInt());
            assertTrue(er.endOfStream());

            // AddFriend -> request saved on both profiles + 20106 update.
            a.sendEncryptedFrame(10_502, new ByteWriter().writeLong(bob).toByteArray());
            ByteReader update = new ByteReader(a.decryptNextServerFrame(FriendListUpdateMessage.ID));
            assertEquals(bob, update.readLong());
            assertEquals(1, update.readByte());
            assertTrue(update.endOfStream());

            Map<String, Object> aliceJson = readJson(playersDir.resolve(alice + ".json"));
            Map<String, Object> bobJson = readJson(playersDir.resolve(bob + ".json"));
            assertTrue(Json.getArray(aliceJson, "friends").isEmpty());
            assertEquals(List.of(bob),
                    readIds(Json.getObject(aliceJson, "friendRequests"), "outgoing"));
            assertEquals(List.of(alice),
                    readIds(Json.getObject(bobJson, "friendRequests"), "incoming"));

            // AcceptFriend: both sides become friends and requests are cleared.
            b.sendEncryptedFrame(10_507, new ByteWriter().writeLong(alice).toByteArray());
            ByteReader accept = new ByteReader(b.decryptNextServerFrame(FriendListUpdateMessage.ID));
            assertEquals(alice, accept.readLong());
            assertEquals(1, accept.readByte());

            aliceJson = readJson(playersDir.resolve(alice + ".json"));
            bobJson = readJson(playersDir.resolve(bob + ".json"));
            assertEquals(List.of(bob), readIds(aliceJson, "friends"));
            assertEquals(List.of(alice), readIds(bobJson, "friends"));
            assertTrue(Json.getArray(Json.getObject(aliceJson, "friendRequests"), "outgoing").isEmpty());
            assertTrue(Json.getArray(Json.getObject(bobJson, "friendRequests"), "incoming").isEmpty());

            // FriendList returns the friend entry (id + profile fields).
            a.sendEncryptedFrame(10_504, new byte[0]);
            ByteReader list = new ByteReader(a.decryptNextServerFrame(FriendListMessage.ID));
            assertEquals(1, list.readInt());
            assertEquals(bob, list.readLong());
            assertEquals("NoNameYet", list.readString());
            list.readInt(); // avatar level
            list.readInt(); // league
            list.readInt(); // trophies
            list.readInt(); // war preference
            assertEquals(0, list.readInt(), "incoming requests");
            assertEquals(0, list.readInt(), "outgoing requests");
            assertTrue(list.endOfStream());

            // RemoveFriend clears both directions and emits a removal update.
            b.sendEncryptedFrame(10_506, new ByteWriter().writeLong(alice).toByteArray());
            ByteReader removed = new ByteReader(b.decryptNextServerFrame(FriendListUpdateMessage.ID));
            assertEquals(alice, removed.readLong());
            assertEquals(0, removed.readByte());
            assertTrue(removed.endOfStream());

            aliceJson = readJson(playersDir.resolve(alice + ".json"));
            bobJson = readJson(playersDir.resolve(bob + ".json"));
            assertTrue(Json.getArray(aliceJson, "friends").isEmpty());
            assertTrue(Json.getArray(bobJson, "friends").isEmpty());
        } finally {
            server.close();
        }

        // Persistence survives reopening the store.
        AccountStore reopened = AccountStore.open(playersDir);
        var aliceState = reopened.loginPlayer(alice, 0L, null, "EN");
        assertTrue(aliceState.friends().isEmpty());
    }

    private static void login(TestClient client, long userId, String token, int seqStart)
            throws Exception {
        client.handshake();
        client.sendLogin(userId, token, "ru-RU", sequence(24, seqStart));
        client.readLoginOk(userId, token, "RU", 8, 709, 16);
        client.readOwnHomeData(userId);
    }

    private static Map<String, Object> readJson(Path file) throws Exception {
        return Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static List<Long> readIds(Map<String, Object> map, String key) {
        return Json.getArray(map, key).stream()
                .map(v -> Json.longValue(v, 0L))
                .toList();
    }
}
