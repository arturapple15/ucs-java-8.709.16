package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.json.Json;
import com.ucs.server.model.AccountStore;
import com.ucs.server.packets.AvatarStreamEntryRemovedMessage;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarStreamIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void clanMail14312IsStoredSentAs24411AndDeletedBy14405() throws Exception {
        Path playersDir = tempDir.resolve("players");
        AccountStore store = AccountStore.open(playersDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 750_001L;
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, "token-stream", "ru-RU", sequence(24, 41));
            client.readLoginOk(userId, "token-stream", "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            client.sendEncryptedFrame(14_312,
                    new ByteWriter().writeString("clan mail body").writeInt(0).toByteArray());
            byte[] pushed = client.decryptNextServerFrame(AvatarStreamMessage.ID);
            ByteReader reader = new ByteReader(pushed);
            assertEquals(1, reader.readInt());
            assertEquals(PlayerStateTypes.MAIL, reader.readInt());
            long entryId = reader.readLong();
            assertEquals(1, reader.readByte());
            assertEquals(userId, reader.readLong());
            reader.readString(); // sender name
            reader.readInt(); // level
            reader.readInt(); // league
            assertTrue(reader.readInt() >= 0); // age
            assertEquals(2, reader.readByte());
            assertEquals("clan mail body", reader.readString());
            assertEquals(1, reader.readByte());
            assertEquals(userId, reader.readLong()); // sender user id
            reader.readLong(); // alliance id
            reader.readString(); // alliance name
            reader.readInt(); // badge

            Map<String, Object> saved = Json.parseObject(
                    Files.readString(playersDir.resolve(userId + ".json"), StandardCharsets.UTF_8));
            Map<String, Object> stream = Json.getObject(saved, "stream");
            assertNotNull(stream);
            assertEquals(1, Json.getArray(stream, "entries").size());
            Map<String, Object> entry = Json.asObject(Json.getArray(stream, "entries").get(0));
            assertEquals(PlayerStateTypes.MAIL, Json.getInt(entry, "type", -1));
            assertEquals("clan mail body", Json.getString(entry, "message", ""));

            // 14405 removes the entry by id and replies with 24418.
            client.sendEncryptedFrame(14_405, new ByteWriter().writeLong(entryId).toByteArray());
            byte[] removed = client.decryptNextServerFrame(AvatarStreamEntryRemovedMessage.ID);
            assertEquals(entryId, new ByteReader(removed).readLong());

            Map<String, Object> afterDelete = Json.parseObject(
                    Files.readString(playersDir.resolve(userId + ".json"), StandardCharsets.UTF_8));
            assertTrue(Json.getArray(Json.getObject(afterDelete, "stream"), "entries").isEmpty());
        } finally {
            server.close();
        }
    }

    private static final class PlayerStateTypes {
        static final int MAIL = 6;
    }
}
