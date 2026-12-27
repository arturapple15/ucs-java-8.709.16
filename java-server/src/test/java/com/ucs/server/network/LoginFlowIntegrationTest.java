package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.crypto.Nonces;
import com.ucs.server.crypto.ServerKeys;
import com.ucs.server.crypto.SodiumCrypto;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.AskForAvatarProfileMessage;
import com.ucs.server.packets.AvatarNameChangeOkMessage;
import com.ucs.server.packets.AvatarProfileMessage;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.packets.BookmarkListMessage;
import com.ucs.server.packets.BookmarkMessage;
import com.ucs.server.packets.ChangeAvatarNameMessage;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.packets.GetDeviceTokenMessage;
import com.ucs.server.packets.HandshakeSuccessMessage;
import com.ucs.server.packets.KeepAliveMessage;
import com.ucs.server.packets.KeepAliveOkMessage;
import com.ucs.server.packets.LoginFailedMessage;
import com.ucs.server.packets.LoginOkMessage;
import com.ucs.server.packets.LoginRequest;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.packets.SessionRequest;
import com.ucs.server.packets.SetDeviceTokenMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.AvatarInfo;
import com.ucs.server.testsupport.PacketTestSupport.LoginFailedInfo;
import com.ucs.server.testsupport.PacketTestSupport.LoginOkInfo;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import com.ucs.server.testsupport.PacketTestSupport.Slot;
import org.junit.jupiter.api.Test;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end TCP tests with the real SessionCrypto implementation: a simulated 8.709.16 client
 * connects to NetworkServer, performs the handshake, logs in, decrypts LoginOk + OwnHomeData,
 * and exchanges encrypted keep-alives.
 */
class LoginFlowIntegrationTest {

    private static final long USER_ID = 424_242L;
    private static final String USER_TOKEN = "token-abc";

    @Test
    void fullLoginFlowOverTcpWithRealEncryption() throws Exception {
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false));
        server.start();
        try (TestClient client = new TestClient(port)) {
            client.handshake();

            byte[] sNonce = boundarySNonce();
            client.sendLogin(USER_ID, USER_TOKEN, "ru-RU", sNonce);

            LoginOkInfo loginOk = client.readLoginOk(USER_ID, USER_TOKEN, "RU", 8, 709, 16);
            assertEquals(USER_ID, loginOk.userId());
            assertEquals("RU", loginOk.region());

            long beforeHome = System.currentTimeMillis() / 1000L;
            OwnHomeInfo home = client.readOwnHomeData(USER_ID);
            assertEquals(OwnHomeDataMessage.ID, 24101);
            assertTrue(home.unixTime() >= beforeHome - 2 && home.unixTime() <= beforeHome + 10,
                    "OwnHomeData timestamp should be current Unix time");
            assertTrue(home.villageJson().contains("\"active_layout\":0"),
                    "village JSON is serialized from the starting_home_with_obstacles.json template");
            assertTrue(home.villageJson().contains("\"data\":1000001"));
            assertTrue(home.villageJson().contains("\"lvl\":0"), "clean starter Town Hall has lvl=0 (TH1)");
            assertEquals("{\"event\":[]}", home.eventsJson());
            assertEquals(USER_ID, home.avatar().userId());
            assertEquals(0, home.avatar().townHallLevel());
            assertEquals("NoNameYet", home.avatar().name());
            assertEquals(0, home.avatar().tutorialSteps());
            // C# SaveToJSONforPlayer fields must be present for the tutorial/shop/news UI.
            // TH1 per-row shop limits (index 15 = Builder's Hut 1000015 limit 5), not the broken C# 1000s.
            assertTrue(home.villageJson().contains("\"newShopBuildings\":[1,0,1,1,1,1,1,0,2,0,0,0,0,0,1,5,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]"),
                    "TH1 newShopBuildings matches townhall_levels.csv per-row limits");
            assertTrue(home.villageJson().contains("\"last_news_seen\":999"));
            assertTrue(home.villageJson().contains("\"edit_mode_shown\":true"));
            assertTrue(home.villageJson().contains("\"war_tutorials_seen\":1"));
            assertTrue(home.villageJson().contains("\"war_base\":true"));
            assertTrue(home.villageJson().contains("\"help_opened\":true"));
            assertTrue(home.villageJson().contains("\"last_season_seen\":1"));
            assertTrue(home.villageJson().contains("\"cooldowns\":[]"));
            assertFalse(home.villageJson().contains("\"tutorials\""),
                    "tutorial steps are encoded in ClientAvatar, not in the village JSON");

            // Two encrypted keep-alives verify both nonce counters and the +2 carry behavior.
            client.sendKeepAliveAndExpectOk();
            client.sendKeepAliveAndExpectOk();
        } finally {
            server.close();
        }
    }

    @Test
    void tamperedLoginPayloadIsRejectedAndConnectionClosed() throws Exception {
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false));
        server.start();
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendTamperedLogin(USER_ID, USER_TOKEN, "ru-RU", sequence(24, 3));

            // Server cannot decrypt the box, sends no 20103, and closes the channel.
            assertEquals(-1, client.readByteOrEof(), "connection must be closed without a response");
        } finally {
            server.close();
        }
    }

    @Test
    void loginFailed20103IsEncryptedWhenServerIsFull() throws Exception {
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 1, false));
        server.start();
        try (TestClient first = new TestClient(port); TestClient second = new TestClient(port)) {
            first.handshake();
            first.sendLogin(111_111L, "token-1", "ru-RU", sequence(24, 1));
            first.readLoginOk(111_111L, "token-1", "RU", 8, 709, 16);
            first.readOwnHomeData(111_111L);

            second.handshake();
            second.sendLogin(222_222L, "token-2", "en-US", sequence(24, 2));

            LoginFailedInfo failure = second.readLoginFailed();
            assertEquals(12, failure.errorCode());
            assertEquals(LoginFailedMessage.REASON_SERVER_FULL, failure.reason());
            assertEquals(0, failure.remainingTime());
            second.assertNoDataWithin(250);
        } finally {
            server.close();
        }
    }

    @Test
    void coalescedEncryptedFramesWithCommand539AreDecryptedAndDispatched() throws Exception {
        int port = findFreePort();
        AccountStore store = new AccountStore();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 515_151L;
        String token = "token-batch";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 4));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            byte[] commands = new ByteWriter()
                    .writeInt(539) // NewsSeen (previously unsupported, first command of 2)
                    .writeInt(123).writeInt(456)
                    .writeInt(501) // MoveBuilding TH 500000000 -> (11, 12)
                    .writeInt(11).writeInt(12).writeInt(500_000_000).writeUInt(0)
                    .toByteArray();
            byte[] executePayload = new ByteWriter()
                    .writeInt(777)   // CTick
                    .writeInt(1)     // Checksum
                    .writeInt(2)     // Count
                    .writeBytes(commands)
                    .toByteArray();
            byte[] renamePayload = new ByteWriter().writeString("BatchUser").toByteArray();

            byte[] firstFrame = client.encryptedFrameBytes(ExecuteCommandsMessage.ID, 0, executePayload);
            byte[] secondFrame = client.encryptedFrameBytes(ChangeAvatarNameMessage.ID, 0, renamePayload);

            // Both encrypted frames arrive coalesced in one TCP write (one ByteBuf / one read).
            client.sendRawBytes(concat(firstFrame, secondFrame));

            assertEquals("BatchUser", client.readAvatarNameChangeOk());
            PlayerState player = store.findPlayer(userId);
            assertNotNull(player);
            assertEquals("BatchUser", player.account().name());
            int x = -1;
            int y = -1;
            for (var building : player.village().buildings()) {
                if (building.id() == 500_000_000) {
                    x = building.x();
                    y = building.y();
                }
            }
            assertEquals(11, x, "second command (2/2) after 539 NewsSeen must be executed");
            assertEquals(12, y);
        } finally {
            server.close();
        }
    }

    @Test
    void unhandledEncryptedFrameAdvancesSNonceAndKeepsFollowingFramesDecryptable() throws Exception {
        int port = findFreePort();
        AccountStore store = new AccountStore();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 525_252L;
        String token = "token-nonce";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 5));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            byte[] commands = new ByteWriter()
                    .writeInt(539).writeInt(1).writeInt(2)
                    .writeInt(501).writeInt(6).writeInt(7).writeInt(500_000_001).writeUInt(0)
                    .toByteArray();
            byte[] executePayload = new ByteWriter()
                    .writeInt(100).writeInt(0).writeInt(2).writeBytes(commands).toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload);

            // Unknown message id encrypted by the client with the next SNonce; the server must
            // consume that nonce even though it does not decode the payload.
            client.sendEncryptedFrame(14_444, sequence(24, 9));

            byte[] renamePayload = new ByteWriter().writeString("AfterSkip").toByteArray();
            client.sendEncryptedFrame(ChangeAvatarNameMessage.ID, renamePayload);

            assertEquals("AfterSkip", client.readAvatarNameChangeOk());
            PlayerState player = store.findPlayer(userId);
            assertNotNull(player);
            assertEquals("AfterSkip", player.account().name());
            int x = -1;
            int y = -1;
            for (var building : player.village().buildings()) {
                if (building.id() == 500_000_001) {
                    x = building.x();
                    y = building.y();
                }
            }
            assertEquals(6, x);
            assertEquals(7, y);
        } finally {
            server.close();
        }
    }

    @Test
    void encryptedKeepAliveBetweenPacketsAdvancesSNonceAndKeepsStreamInSync() throws Exception {
        int port = findFreePort();
        AccountStore store = new AccountStore();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 545_454L;
        String token = "token-keepalive";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 10));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            byte[] commands = new ByteWriter()
                    .writeInt(539).writeInt(1).writeInt(2)
                    .writeInt(501).writeInt(9).writeInt(10).writeInt(500_000_002).writeUInt(0)
                    .toByteArray();
            byte[] executePayload = new ByteWriter()
                    .writeInt(50).writeInt(0).writeInt(2).writeBytes(commands).toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload);

            // Client keepalive is encrypted with the next SNonce; server must consume it.
            client.sendKeepAliveAndExpectOk();

            byte[] renamePayload = new ByteWriter().writeString("AfterPing").toByteArray();
            client.sendEncryptedFrame(ChangeAvatarNameMessage.ID, renamePayload);

            assertEquals("AfterPing", client.readAvatarNameChangeOk());
            PlayerState player = store.findPlayer(userId);
            assertNotNull(player);
            assertEquals("AfterPing", player.account().name());
            int x = -1;
            int y = -1;
            for (var building : player.village().buildings()) {
                if (building.id() == 500_000_002) {
                    x = building.x();
                    y = building.y();
                }
            }
            assertEquals(9, x);
            assertEquals(10, y);
        } finally {
            server.close();
        }
    }

    @Test
    void askForAvatarProfile14325ReturnsAvatarProfile24334WithStatsAndArmy() throws Exception {
        int port = findFreePort();
        AccountStore store = new AccountStore();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 565_656L;
        String token = "token-profile";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 11));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            PlayerState state = store.findPlayer(userId);
            assertNotNull(state);
            state.addTroop(4_000_000, 2);

            byte[] request = new ByteWriter().writeLong(userId).writeBoolean(false).toByteArray();
            client.sendEncryptedFrame(AskForAvatarProfileMessage.ID, request);

            byte[] plaintext = client.decryptNextServerFrame(AvatarProfileMessage.ID);
            ByteReader reader = new ByteReader(plaintext);
            AvatarInfo avatar = PacketTestSupport.parseAvatar(reader, state.account(),
                    List.of(new Slot(4_000_000, 2)), List.of());
            assertEquals("NoNameYet", avatar.name());
            assertEquals(0, avatar.townHallLevel());
            assertEquals(List.of(new Slot(4_000_000, 2)), avatar.units());

            String villageJson = PacketTestSupport.readCompressedString(reader, false);
            assertTrue(villageJson.contains("\"active_layout\":0"));
            assertTrue(villageJson.contains("\"data\":1000001"));
            assertEquals(0, reader.readInt());
            assertEquals(0, reader.readInt());
            assertEquals(0, reader.readInt());
            assertEquals(0, reader.readInt());
            assertEquals(0, reader.readByte());
            assertTrue(reader.endOfStream());
        } finally {
            server.close();
        }
    }

    @Test
    void deviceTokenAndBookmarkRequestsReceiveReferenceResponses() throws Exception {
        int port = findFreePort();
        AccountStore store = new AccountStore();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false), store);
        server.start();
        long userId = 535_353L;
        String token = "token-device";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 6));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            byte[] first = client.encryptedFrameBytes(GetDeviceTokenMessage.ID, 0, new byte[0]);
            byte[] second = client.encryptedFrameBytes(14341, 0, new byte[0]);
            client.sendRawBytes(concat(first, second));

            assertEquals(token, client.readSetDeviceToken());
            assertEquals(0, client.readBookmarkListCount());
        } finally {
            server.close();
        }
    }

    private static byte[] boundarySNonce() {
        byte[] nonce = new byte[24];
        nonce[0] = (byte) 0xFE;
        nonce[1] = (byte) 0xFF;
        nonce[2] = (byte) 0xFF;
        nonce[3] = 0x00;
        nonce[23] = 0x7F;
        return nonce;
    }

    static byte[] sequence(int length, int start) {
        byte[] value = new byte[length];
        for (int i = 0; i < length; i++) {
            value[i] = (byte) (start + i);
        }
        return value;
    }

    static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private record WireFrame(int messageId, int version, byte[] payload) {
    }

    /**
     * Minimal 8.709.16 client simulator: performs real Curve25519/Blake2b/secretbox operations
     * and exchanges raw 7-byte-header frames over TCP.
     */
    static final class TestClient implements AutoCloseable {

        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;
        private final SodiumCrypto crypto;
        private final byte[] clientPub;
        private final byte[] clientPriv;

        private byte[] sNonce;
        private byte[] rNonce;
        private byte[] serverRNonce;

        TestClient(int port) throws IOException {
            this.crypto = SodiumCrypto.getInstance();
            SodiumCrypto.BoxKeyPair keys = crypto.generateBoxKeyPair();
            this.clientPub = keys.publicKey();
            this.clientPriv = keys.privateKey();

            this.socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 3_000);
            socket.setSoTimeout(5_000);
            socket.setTcpNoDelay(true);
            this.in = socket.getInputStream();
            this.out = socket.getOutputStream();
        }

        void handshake() throws IOException {
            byte[] payload = new ByteWriter()
                    .writeInt(1)
                    .writeInt(2)
                    .writeInt(8)
                    .writeInt(0)
                    .writeInt(709)
                    .writeString("fingerprint-hash")
                    .writeInt(10)
                    .writeInt(2)
                    .toByteArray();

            sendFrame(SessionRequest.ID, 0, payload);
            WireFrame response = readFrame();
            assertEquals(HandshakeSuccessMessage.ID, response.messageId());
            assertEquals(0, response.version());
            assertArrayEquals(HandshakeSuccessMessage.encode(), response.payload());
        }

        void sendLogin(long userId, String token, String region, byte[] initialSNonce) throws IOException {
            sendFrame(LoginRequest.ID, 0, buildLoginFramePayload(userId, token, region, initialSNonce, false));
        }

        void sendTamperedLogin(long userId, String token, String region, byte[] initialSNonce) throws IOException {
            sendFrame(LoginRequest.ID, 0, buildLoginFramePayload(userId, token, region, initialSNonce, true));
        }

        private byte[] buildLoginFramePayload(long userId, String token, String region,
                                              byte[] initialSNonce, boolean tamper) {
            byte[] loginBody = buildLoginBody(userId, token, region);
            this.sNonce = initialSNonce.clone();
            this.rNonce = crypto.blake2b24(concat(clientPub, ServerKeys.publicKey()));

            byte[] plaintext = concat(new byte[24], sNonce, loginBody);
            byte[] box = crypto.boxEncrypt(plaintext, rNonce, ServerKeys.publicKey(), clientPriv);
            if (tamper) {
                box[box.length - 1] ^= 0x01;
            }
            return concat(clientPub, box);
        }

        private static byte[] buildLoginBody(long userId, String token, String region) {
            return new ByteWriter(256)
                    .writeLong(userId)
                    .writeByteArray(token == null ? null : token.getBytes(StandardCharsets.UTF_8))
                    .writeInt(8)      // MajorVersion
                    .writeInt(16)     // ContentVersion
                    .writeInt(709)    // MinorVersion
                    .writeString("master-hash")
                    .writeString("udid-1")
                    .writeString("openudid-1")
                    .writeString("00:00:00:00:00:00")
                    .writeString("Pixel")
                    .writeInt(0)      // LocaleKey
                    .writeString(region)
                    .writeString("adv-guid")
                    .writeString("14")
                    .writeBoolean(true) // Android
                    .writeString(null)
                    .writeString("android-device-id")
                    .writeString("facebook-dist-id")
                    .writeString("vendor-guid")
                    .writeUInt(0x12345678L)
                    .writeByte(0)
                    .writeString(null)
                    .writeString(null)
                    .writeString("8.709.16")
                    .toByteArray();
        }

        LoginOkInfo readLoginOk(long expectedUserId, String expectedToken, String expectedRegion,
                                int expectedMajor, int expectedBuild, int expectedContent) throws IOException {
            WireFrame frame = readFrame();
            assertEquals(LoginOkMessage.ID, frame.messageId());
            assertEquals(0, frame.version());

            byte[] nonce = crypto.blake2b24(concat(sNonce, clientPub, ServerKeys.publicKey()));
            byte[] opened = crypto.boxDecrypt(frame.payload(), nonce, ServerKeys.publicKey(), clientPriv);

            assertArrayEquals(rNonce, Arrays.copyOfRange(opened, 0, 24), "LoginOk plaintext prefix RNonce");
            assertArrayEquals(clientPub, Arrays.copyOfRange(opened, 24, 56), "LoginOk plaintext prefix clientPub");

            this.serverRNonce = rNonce.clone();
            byte[] body = Arrays.copyOfRange(opened, 56, opened.length);
            return PacketTestSupport.parseLoginOkBody(body, expectedUserId, expectedToken, expectedRegion,
                    expectedMajor, expectedBuild, expectedContent);
        }

        byte[] decryptNextServerFrame(int expectedMessageId) throws IOException {
            WireFrame frame = readFrame();
            assertEquals(expectedMessageId, frame.messageId());
            assertEquals(0, frame.version());
            Nonces.incrementByTwo(serverRNonce);
            return crypto.secretBoxDecrypt(frame.payload(), serverRNonce, clientPub);
        }

        OwnHomeInfo readOwnHomeData(long expectedUserId) throws IOException {
            // C# login push order after LoginOk: AvatarStream(update=true), OwnHomeData, Bookmark.
            byte[] avatarStream = decryptNextServerFrame(AvatarStreamMessage.ID);
            assertEquals(0, new ByteReader(avatarStream).readInt());
            assertEquals(4, avatarStream.length);

            byte[] plaintext = decryptNextServerFrame(OwnHomeDataMessage.ID);
            Account expectedAccount = Account.starter(expectedUserId, "unused-token", "RU");
            OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(plaintext, expectedAccount);

            byte[] bookmark = decryptNextServerFrame(BookmarkMessage.ID);
            assertEquals(0, new ByteReader(bookmark).readInt());
            assertEquals(4, bookmark.length);
            return home;
        }

        byte[] encryptedClientPayload(byte[] plaintext) {
            Nonces.incrementByTwo(sNonce);
            return crypto.secretBoxEncrypt(plaintext, sNonce, clientPub);
        }

        byte[] encryptedFrameBytes(int messageId, int version, byte[] plaintext) {
            return buildFrameBytes(messageId, version, encryptedClientPayload(plaintext));
        }

        void sendRawBytes(byte[] bytes) throws IOException {
            out.write(bytes);
            out.flush();
        }

        void sendEncryptedFrame(int messageId, byte[] plaintext) throws IOException {
            sendRawBytes(encryptedFrameBytes(messageId, 0, plaintext));
        }

        String readAvatarNameChangeOk() throws IOException {
            byte[] plaintext = decryptNextServerFrame(AvatarNameChangeOkMessage.ID);
            ByteReader reader = new ByteReader(plaintext);
            assertEquals(3, reader.readInt());
            String name = reader.readString();
            assertEquals(1, reader.readInt());
            assertEquals(-1, reader.readInt());
            assertTrue(reader.endOfStream());
            return name;
        }

        String readSetDeviceToken() throws IOException {
            byte[] plaintext = decryptNextServerFrame(SetDeviceTokenMessage.ID);
            ByteReader reader = new ByteReader(plaintext);
            String token = reader.readString();
            assertTrue(reader.endOfStream());
            return token;
        }

        int readBookmarkListCount() throws IOException {
            byte[] plaintext = decryptNextServerFrame(BookmarkListMessage.ID);
            ByteReader reader = new ByteReader(plaintext);
            int count = reader.readInt();
            assertTrue(reader.endOfStream());
            return count;
        }

        void sendKeepAliveAndExpectOk() throws IOException {
            Nonces.incrementByTwo(sNonce);
            byte[] encryptedRequest = crypto.secretBoxEncrypt(new byte[0], sNonce, clientPub);
            sendFrame(KeepAliveMessage.ID, 0, encryptedRequest);

            WireFrame frame = readFrame();
            assertEquals(KeepAliveOkMessage.ID, frame.messageId());
            assertEquals(0, frame.version());

            Nonces.incrementByTwo(serverRNonce);
            byte[] plaintext = crypto.secretBoxDecrypt(frame.payload(), serverRNonce, clientPub);
            assertEquals(0, plaintext.length);
        }

        LoginFailedInfo readLoginFailed() throws IOException {
            WireFrame frame = readFrame();
            assertEquals(LoginFailedMessage.ID, frame.messageId());
            assertEquals(LoginFailedMessage.HEADER_VERSION, frame.version());

            byte[] nonce = crypto.blake2b24(concat(sNonce, clientPub, ServerKeys.publicKey()));
            byte[] opened = crypto.boxDecrypt(frame.payload(), nonce, ServerKeys.publicKey(), clientPriv);
            byte[] expectedRNonce = serverRNonce != null ? serverRNonce : rNonce;
            assertArrayEquals(expectedRNonce, Arrays.copyOfRange(opened, 0, 24),
                    "LoginFailed plaintext prefix RNonce");
            assertArrayEquals(clientPub, Arrays.copyOfRange(opened, 24, 56), "LoginFailed plaintext prefix clientPub");

            byte[] body = Arrays.copyOfRange(opened, 56, opened.length);
            return PacketTestSupport.parseLoginFailedBody(body);
        }

        void assertNoDataWithin(int millis) {
            int oldTimeout = 0;
            try {
                oldTimeout = socket.getSoTimeout();
                socket.setSoTimeout(millis);
                assertThrows(SocketTimeoutException.class, in::read, "no further packet should be sent");
            } catch (IOException e) {
                throw new AssertionError("Failed to adjust socket timeout", e);
            } finally {
                try {
                    socket.setSoTimeout(oldTimeout);
                } catch (IOException ignored) {
                    // socket is closing anyway
                }
            }
        }

        int readByteOrEof() throws IOException {
            return in.read();
        }

        void sendFrame(int messageId, int version, byte[] payload) throws IOException {
            sendRawBytes(buildFrameBytes(messageId, version, payload));
        }

        byte[] buildFrameBytes(int messageId, int version, byte[] payload) {
            if (payload.length > 0xFF_FFFF) {
                throw new IllegalArgumentException("Payload is too large for a 24-bit length: " + payload.length);
            }
            byte[] header = {
                    (byte) (messageId >>> 8),
                    (byte) messageId,
                    (byte) (payload.length >>> 16),
                    (byte) (payload.length >>> 8),
                    (byte) payload.length,
                    (byte) (version >>> 8),
                    (byte) version
            };
            byte[] frame = new byte[header.length + payload.length];
            System.arraycopy(header, 0, frame, 0, header.length);
            System.arraycopy(payload, 0, frame, header.length, payload.length);
            return frame;
        }

        WireFrame readFrame() throws IOException {
            byte[] header = in.readNBytes(7);
            if (header.length != 7) {
                throw new EOFException("Connection closed before a 7-byte frame header was received");
            }
            int messageId = ((header[0] & 0xFF) << 8) | (header[1] & 0xFF);
            int length = ((header[2] & 0xFF) << 16) | ((header[3] & 0xFF) << 8) | (header[4] & 0xFF);
            int version = ((header[5] & 0xFF) << 8) | (header[6] & 0xFF);
            byte[] payload = in.readNBytes(length);
            if (payload.length != length) {
                throw new EOFException("Connection closed inside frame payload: got " + payload.length
                        + " of " + length + " bytes");
            }
            return new WireFrame(messageId, version, payload);
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] result = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }
}
