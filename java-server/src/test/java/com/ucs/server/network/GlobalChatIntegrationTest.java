package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.json.Json;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import com.ucs.server.packets.GlobalChatLineMessage;
import com.ucs.server.packets.LoginFailedMessage;
import com.ucs.server.packets.SendGlobalChatLineMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.PacketTestSupport.LoginFailedInfo;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobalChatIntegrationTest {

    private record ChatLine(String message, String playerName, int playerLevel, int leagueId,
                            long homeId, long currentHomeId,
                            boolean hasAlliance, long allianceId, String allianceName,
                            int allianceIcon) {
    }

    @Test
    void globalChat14715Broadcasts24715ToAllLoggedInClientsAndSupportsAdminCommands() throws Exception {
        AccountStore store = new AccountStore();
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userA = 747_474L;
        long userB = 858_585L;
        try (TestClient a = new TestClient(port); TestClient b = new TestClient(port)) {
            a.handshake();
            b.handshake();
            a.sendLogin(userA, "token-chat-a", "ru-RU", sequence(24, 51));
            a.readLoginOk(userA, "token-chat-a", "RU", 8, 709, 16);
            a.readOwnHomeData(userA);
            b.sendLogin(userB, "token-chat-b", "en-US", sequence(24, 52));
            b.readLoginOk(userB, "token-chat-b", "EN", 8, 709, 16);
            b.readOwnHomeData(userB);

            a.sendEncryptedFrame(SendGlobalChatLineMessage.ID,
                    new ByteWriter().writeString("Hello LAN").toByteArray());

            ChatLine lineA = parseChatLine(a.decryptNextServerFrame(GlobalChatLineMessage.ID));
            ChatLine lineB = parseChatLine(b.decryptNextServerFrame(GlobalChatLineMessage.ID));
            assertEquals("Hello LAN", lineA.message());
            assertEquals("NoNameYet", lineA.playerName());
            assertEquals(1, lineA.playerLevel());
            assertEquals(0, lineA.leagueId());
            assertEquals(userA, lineA.homeId());
            assertEquals(userA, lineA.currentHomeId());
            assertFalse(lineA.hasAlliance());
            assertEquals(lineA, lineB, "both LAN clients receive the same chat line");

            // Admin commands reply only to the sender with the Server profile (league 22).
            a.sendEncryptedFrame(SendGlobalChatLineMessage.ID,
                    new ByteWriter().writeString("/help").toByteArray());
            ChatLine help = parseChatLine(a.decryptNextServerFrame(GlobalChatLineMessage.ID));
            assertEquals("Server", help.playerName());
            assertEquals(GlobalChatLineMessage.SERVER_LEAGUE_ID, help.leagueId());
            assertTrue(help.message().contains("/max"));
            assertTrue(help.message().contains("/th"));
            assertTrue(help.message().contains("/reset"));
            b.assertNoDataWithin(150);

            PlayerState stateA = store.findPlayer(userA);
            assertNotNull(stateA);
            a.sendEncryptedFrame(SendGlobalChatLineMessage.ID,
                    new ByteWriter().writeString("/max").toByteArray());
            ChatLine maxReply = parseChatLine(a.decryptNextServerFrame(GlobalChatLineMessage.ID));
            assertEquals("Resources and gems maxed.", maxReply.message());
            assertEquals(PlayerState.GOLD_CAP, stateA.account().gold());
            assertEquals(PlayerState.ELIXIR_CAP, stateA.account().elixir());
            assertEquals(PlayerState.DARK_ELIXIR_CAP, stateA.account().darkElixir());
            assertEquals(999_999, stateA.account().gems());

            a.sendEncryptedFrame(SendGlobalChatLineMessage.ID,
                    new ByteWriter().writeString("/th 5").toByteArray());
            ChatLine thReply = parseChatLine(a.decryptNextServerFrame(GlobalChatLineMessage.ID));
            assertEquals("Town Hall set to 5.", thReply.message());
            assertEquals(4, stateA.account().townHallLevel(), "displayed TH5 is internal level 4");
            assertTrue(stateA.village().buildings().stream()
                    .anyMatch(building -> building.data().isTownHall() && building.level() == 4));
        } finally {
            server.close();
        }
    }

    @Test
    void resetChatCommandDeletesProfileAndNextLoginCreatesCleanSave(@TempDir Path playersDir) throws Exception {
        AccountStore store = AccountStore.open(playersDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 919_191L;
        String token = "token-reset";
        Path file = playersDir.resolve(userId + ".json");
        try {
            try (TestClient client = new TestClient(port)) {
                client.handshake();
                client.sendLogin(userId, token, "ru-RU", sequence(24, 61));
                client.readLoginOk(userId, token, "RU", 8, 709, 16);
                client.readOwnHomeData(userId);

                // /max persists the modified profile, proving the file exists before /reset.
                client.sendEncryptedFrame(SendGlobalChatLineMessage.ID,
                        new ByteWriter().writeString("/max").toByteArray());
                ChatLine maxReply = parseChatLine(client.decryptNextServerFrame(GlobalChatLineMessage.ID));
                assertEquals("Resources and gems maxed.", maxReply.message());
                assertTrue(Files.isRegularFile(file), "profile file must exist before /reset");
                assertNotNull(store.findPlayer(userId));

                client.sendEncryptedFrame(SendGlobalChatLineMessage.ID,
                        new ByteWriter().writeString("/reset").toByteArray());
                LoginFailedInfo failure = client.readLoginFailed();
                assertEquals(LoginFailedMessage.ERROR_TIMEOUT_OR_FULL, failure.errorCode());
                assertTrue(failure.reason().contains("reset"), "reason mentions profile reset");
                assertFalse(Files.exists(file), "/reset must delete players/<userId>.json");
                assertNull(store.findPlayer(userId), "/reset must evict the in-memory player");
            }

            // A fresh 10101 login with the same user id creates a clean starter profile.
            try (TestClient fresh = new TestClient(port)) {
                fresh.handshake();
                fresh.sendLogin(userId, token, "ru-RU", sequence(24, 62));
                fresh.readLoginOk(userId, token, "RU", 8, 709, 16);
                OwnHomeInfo home = fresh.readOwnHomeData(userId);
                assertEquals(10_000, home.avatar().gold());
                assertEquals(10_000, home.avatar().elixir());
                assertEquals(1_000, home.avatar().gems());
                assertEquals(0, home.avatar().tutorialSteps());

                PlayerState state = store.findPlayer(userId);
                assertNotNull(state);
                assertEquals(10_000, state.account().gold());
                assertEquals(1_000, state.account().gems());

                // /help saves the new profile immediately.
                fresh.sendEncryptedFrame(SendGlobalChatLineMessage.ID,
                        new ByteWriter().writeString("/help").toByteArray());
                parseChatLine(fresh.decryptNextServerFrame(GlobalChatLineMessage.ID));
            }
            assertTrue(Files.isRegularFile(file), "fresh save must be written for the new profile");
            Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            Map<String, Object> account = Json.getObject(root, "account");
            assertEquals(userId, Json.getLong(account, "userId", -1L));
            assertEquals(10_000, Json.getInt(account, "gold", -1));
            assertEquals(10_000, Json.getInt(account, "elixir", -1));
            assertEquals(1_000, Json.getInt(account, "gems", -1));
        } finally {
            server.close();
        }
    }

    private static ChatLine parseChatLine(byte[] body) {
        ByteReader reader = new ByteReader(body);
        String message = reader.readString();
        String playerName = reader.readString();
        int playerLevel = reader.readInt();
        int leagueId = reader.readInt();
        long homeId = reader.readLong();
        long currentHomeId = reader.readLong();
        int hasAllianceFlag = reader.readByte();
        if (hasAllianceFlag == 1) {
            long allianceId = reader.readLong();
            String allianceName = reader.readString();
            int allianceIcon = reader.readInt();
            assertTrue(reader.endOfStream(), "24715 payload has unconsumed bytes");
            return new ChatLine(message, playerName, playerLevel, leagueId, homeId, currentHomeId,
                    true, allianceId, allianceName, allianceIcon);
        }
        assertEquals(0, hasAllianceFlag);
        assertTrue(reader.endOfStream(), "24715 payload has unconsumed bytes");
        return new ChatLine(message, playerName, playerLevel, leagueId, homeId, currentHomeId,
                false, 0L, null, 0);
    }
}
