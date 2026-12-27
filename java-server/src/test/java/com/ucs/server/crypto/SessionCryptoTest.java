package com.ucs.server.crypto;

import com.ucs.server.protocol.Frame;
import com.ucs.server.protocol.FrameDecoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionCryptoTest {

    private final SodiumCrypto crypto = SodiumCrypto.getInstance();

    @Test
    void sessionStateValuesMatchCSharpEnum() {
        assertEquals(0, SessionState.DISCONNECTED.code());
        assertEquals(1, SessionState.SESSION.code());
        assertEquals(3, SessionState.SESSION_OK.code());
        assertEquals(4, SessionState.LOGIN.code());
        assertEquals(5, SessionState.LOGGED.code());

        assertEquals(5, SessionState.values().length);

        assertEquals(true, SessionState.LOGGED.atLeast(SessionState.LOGIN));
        assertEquals(true, SessionState.SESSION_OK.atLeast(SessionState.SESSION));
        assertEquals(false, SessionState.LOGIN.atLeast(SessionState.LOGGED));
    }

    @Test
    void fullLoginAndSessionRoundTrip() {
        SessionCrypto session = new SessionCrypto(crypto);
        SodiumCrypto.BoxKeyPair client = crypto.generateBoxKeyPair();
        byte[] clientPub = client.publicKey();
        byte[] clientPriv = client.privateKey();
        byte[] serverPub = ServerKeys.publicKey();

        // SNonce starts just below a carry boundary: +2 must carry through three bytes.
        byte[] sNonce = boundarySNonce();
        byte[] ignoredPrefix = sequence(24, 100);
        byte[] loginData = sequence(180, 1);
        byte[] expectedRNonce = crypto.blake2b24(concat(clientPub, serverPub));

        byte[] loginPlaintext = concat(ignoredPrefix, sNonce, loginData);
        byte[] clientBox = crypto.boxEncrypt(loginPlaintext, expectedRNonce, serverPub, clientPriv);
        byte[] incomingLoginPayload = concat(clientPub, clientBox);

        assertEquals(SessionState.DISCONNECTED, session.state());
        session.beginSession();
        assertEquals(SessionState.SESSION, session.state());
        session.completeHandshake();
        assertEquals(SessionState.SESSION_OK, session.state());

        DecryptedLogin login = session.decryptLogin(incomingLoginPayload);

        assertEquals(SessionState.LOGIN, session.state());
        assertArrayEquals(clientPub, login.clientPublicKey());
        assertArrayEquals(sNonce, login.sNonce());
        assertArrayEquals(expectedRNonce, login.rNonce());
        assertArrayEquals(loginData, login.payload());
        assertArrayEquals(clientPub, session.clientPublicKey());
        assertArrayEquals(sNonce, session.sNonce());
        assertArrayEquals(expectedRNonce, session.rNonce());

        // LoginOk: nonce = blake2b24(SNonce || clientPub || serverPub);
        // plaintext = RNonce || clientPub || data.
        byte[] loginOkBody = sequence(200, 9);
        byte[] loginOkCipher = session.encryptLoginOk(loginOkBody);

        assertEquals(SessionState.LOGGED, session.state());
        assertEquals(loginOkBody.length + 24 + 32 + 16, loginOkCipher.length);

        byte[] loginOkNonce = crypto.blake2b24(concat(sNonce, clientPub, serverPub));
        byte[] openedLoginOk = crypto.boxDecrypt(loginOkCipher, loginOkNonce, serverPub, clientPriv);
        assertArrayEquals(concat(expectedRNonce, clientPub, loginOkBody), openedLoginOk);

        // A flipped bit in the LoginOk ciphertext must be rejected by the client side.
        byte[] tamperedLoginOk = loginOkCipher.clone();
        tamperedLoginOk[0] ^= 0x01;
        assertThrows(CryptoException.class,
                () -> crypto.boxDecrypt(tamperedLoginOk, loginOkNonce, serverPub, clientPriv));

        // Server -> client session packet #1: RNonce + 2, secretbox keyed by clientPub.
        byte[] expectedR1 = expectedRNonce.clone();
        Nonces.incrementByTwo(expectedR1);
        byte[] serverMessage1 = "server -> client #1".getBytes(StandardCharsets.UTF_8);
        byte[] serverCipher1 = session.encryptSession(serverMessage1);
        assertArrayEquals(expectedR1, session.rNonce());
        assertEquals(serverMessage1.length + 16, serverCipher1.length);
        assertArrayEquals(serverMessage1, crypto.secretBoxDecrypt(serverCipher1, expectedR1, clientPub));

        // Client -> server session packet #1: SNonce + 2 crosses FE FF FF -> 00 00 00 01.
        byte[] expectedS1 = sNonce.clone();
        Nonces.incrementByTwo(expectedS1);
        assertEquals(0x00, expectedS1[0] & 0xFF);
        assertEquals(0x00, expectedS1[1] & 0xFF);
        assertEquals(0x00, expectedS1[2] & 0xFF);
        assertEquals(0x01, expectedS1[3] & 0xFF);

        byte[] clientMessage1 = "client -> server #1".getBytes(StandardCharsets.UTF_8);
        byte[] clientCipher1 = crypto.secretBoxEncrypt(clientMessage1, expectedS1, clientPub);
        assertArrayEquals(clientMessage1, session.decryptSession(clientCipher1));
        assertArrayEquals(expectedS1, session.sNonce());

        // Second packet in each direction advances only its own nonce by another +2.
        byte[] expectedR2 = expectedR1.clone();
        Nonces.incrementByTwo(expectedR2);
        byte[] serverCipher2 = session.encryptSession(new byte[0]);
        assertEquals(16, serverCipher2.length);
        assertArrayEquals(expectedR2, session.rNonce());
        assertArrayEquals(new byte[0], crypto.secretBoxDecrypt(serverCipher2, expectedR2, clientPub));

        byte[] expectedS2 = expectedS1.clone();
        Nonces.incrementByTwo(expectedS2);
        byte[] clientMessage2 = sequence(257, 7);
        byte[] clientCipher2 = crypto.secretBoxEncrypt(clientMessage2, expectedS2, clientPub);
        assertArrayEquals(clientMessage2, session.decryptSession(clientCipher2));
        assertArrayEquals(expectedS2, session.sNonce());

        // RNonce was not touched by incoming packets and SNonce was not touched by outgoing ones.
        assertArrayEquals(expectedR2, session.rNonce());
        assertArrayEquals(expectedS2, session.sNonce());
    }

    @Test
    void loginFailedUsesSamePublicBoxSchemeAndKeepsLoginState() {
        SessionCrypto session = preparedSession();
        SodiumCrypto.BoxKeyPair client = crypto.generateBoxKeyPair();
        byte[] clientPub = client.publicKey();
        byte[] clientPriv = client.privateKey();
        byte[] serverPub = ServerKeys.publicKey();
        byte[] sNonce = sequence(24, 40);
        byte[] rNonce = crypto.blake2b24(concat(clientPub, serverPub));
        byte[] loginPayload = loginPayload(clientPub, clientPriv, sNonce, utf8("login-request"));

        session.decryptLogin(loginPayload);
        assertEquals(SessionState.LOGIN, session.state());

        byte[] failureBody = utf8("{\"error\":12,\"reason\":\"test\"}");
        byte[] failureCipher = session.encryptLoginFailed(failureBody);

        assertEquals(SessionState.LOGIN, session.state(), "LoginFailed must not transition to LOGGED");
        assertEquals(failureBody.length + 24 + 32 + 16, failureCipher.length);

        byte[] nonce = crypto.blake2b24(concat(sNonce, clientPub, serverPub));
        byte[] opened = crypto.boxDecrypt(failureCipher, nonce, serverPub, clientPriv);
        assertArrayEquals(concat(rNonce, clientPub, failureBody), opened);

        // The session is still in LOGIN and can produce LoginOk afterwards.
        byte[] loginOkCipher = session.encryptLoginOk(utf8("ok"));
        assertEquals(SessionState.LOGGED, session.state());
        assertArrayEquals(concat(rNonce, clientPub, utf8("ok")),
                crypto.boxDecrypt(loginOkCipher, nonce, serverPub, clientPriv));
    }

    @Test
    void rejectsTamperedOrShortLoginPayloadWithoutChangingState() {
        SessionCrypto session = preparedSession();
        SodiumCrypto.BoxKeyPair client = crypto.generateBoxKeyPair();
        byte[] sNonce = sequence(24, 10);
        byte[] validPayload = loginPayload(client.publicKey(), client.privateKey(), sNonce, utf8("valid-login"));

        // Tampered MAC.
        byte[] tampered = validPayload.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(CryptoException.class, () -> session.decryptLogin(tampered));
        assertEquals(SessionState.SESSION_OK, session.state());
        assertArrayEquals(new byte[32], session.clientPublicKey());

        // Short payloads: empty, missing ciphertext, shorter than 48-byte plaintext prefix.
        int[] shortLengths = {0, 1, 31, 32, 33, 47, 48, 63, 64, 95};
        for (int length : shortLengths) {
            byte[] shortPayload = new byte[length];
            if (length >= 32) {
                System.arraycopy(client.publicKey(), 0, shortPayload, 0, 32);
            }
            assertThrows(CryptoException.class, () -> session.decryptLogin(shortPayload),
                    "payload length " + length + " must be rejected");
            assertEquals(SessionState.SESSION_OK, session.state());
        }

        // The same session still accepts the valid login after the failed attempts.
        DecryptedLogin login = session.decryptLogin(validPayload);
        assertEquals(SessionState.LOGIN, session.state());
        assertArrayEquals(utf8("valid-login"), login.payload());
    }

    @Test
    void rejectsTamperedOrShortSessionPayload() {
        // Tampered client -> server packet.
        Fixture first = loggedInFixture(sequence(24, 1));
        byte[] nonce = first.sNonce().clone();
        Nonces.incrementByTwo(nonce);
        byte[] cipher = crypto.secretBoxEncrypt(utf8("hello"), nonce, first.client().publicKey());
        byte[] tampered = cipher.clone();
        tampered[0] ^= 0x01;

        assertThrows(CryptoException.class, () -> first.session().decryptSession(tampered));
        assertEquals(SessionState.LOGGED, first.session().state());

        // Short client -> server packet on a fresh session (15 bytes is below the 16-byte MAC).
        Fixture second = loggedInFixture(sequence(24, 2));
        assertThrows(CryptoException.class, () -> second.session().decryptSession(new byte[15]));
        assertThrows(CryptoException.class, () -> second.session().decryptSession(new byte[0]));

        // Server -> client packet with a tampered MAC is rejected by the client open.
        Fixture third = loggedInFixture(sequence(24, 3));
        byte[] serverCipher = third.session().encryptSession(utf8("server"));
        byte[] tamperedServerCipher = serverCipher.clone();
        tamperedServerCipher[tamperedServerCipher.length - 1] ^= 0x01;
        byte[] rNonce = third.rNonce().clone();
        Nonces.incrementByTwo(rNonce);
        assertThrows(CryptoException.class,
                () -> crypto.secretBoxDecrypt(tamperedServerCipher, rNonce, third.client().publicKey()));
    }

    @Test
    void stateMachineRejectsCallsInWrongState() {
        SessionCrypto session = new SessionCrypto(crypto);
        byte[] empty = new byte[0];

        assertEquals(SessionState.DISCONNECTED, session.state());
        assertThrows(IllegalStateException.class, () -> session.decryptLogin(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptLoginOk(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptLoginFailed(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptSession(empty));
        assertThrows(IllegalStateException.class, () -> session.decryptSession(empty));
        assertThrows(IllegalStateException.class, session::completeHandshake);

        session.beginSession();
        assertEquals(SessionState.SESSION, session.state());
        assertThrows(IllegalStateException.class, session::beginSession);
        assertThrows(IllegalStateException.class, () -> session.decryptLogin(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptLoginOk(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptLoginFailed(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptSession(empty));
        assertThrows(IllegalStateException.class, () -> session.decryptSession(empty));

        session.completeHandshake();
        assertEquals(SessionState.SESSION_OK, session.state());
        assertThrows(IllegalStateException.class, session::completeHandshake);
        assertThrows(IllegalStateException.class, () -> session.encryptLoginOk(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptLoginFailed(empty));
        assertThrows(IllegalStateException.class, () -> session.encryptSession(empty));
        assertThrows(IllegalStateException.class, () -> session.decryptSession(empty));
    }

    @Test
    void gettersReturnDefensiveCopies() {
        Fixture fixture = loggedInFixture(sequence(24, 5));
        byte[] clientPub = fixture.session().clientPublicKey();
        byte[] sNonce = fixture.session().sNonce();
        byte[] rNonce = fixture.session().rNonce();

        clientPub[0] ^= 0x01;
        sNonce[0] ^= 0x01;
        rNonce[0] ^= 0x01;

        assertArrayEquals(fixture.client().publicKey(), fixture.session().clientPublicKey());
        assertArrayEquals(fixture.sNonce(), fixture.session().sNonce());
        assertArrayEquals(fixture.rNonce(), fixture.session().rNonce());
    }

    @Test
    void skipIncomingSessionPacketConsumesOneSNonceIncrementOnly() {
        Fixture fixture = loggedInFixture(sequence(24, 7));
        byte[] rNonceBefore = fixture.session().rNonce();
        byte[] expectedS = fixture.sNonce().clone();

        fixture.session().skipIncomingSessionPacket();
        Nonces.incrementByTwo(expectedS);
        assertArrayEquals(expectedS, fixture.session().sNonce());
        assertArrayEquals(rNonceBefore, fixture.session().rNonce(), "skipping an incoming frame must not touch RNonce");

        // The next real packet is encrypted with the following increment (+2 again).
        byte[] nextNonce = expectedS.clone();
        Nonces.incrementByTwo(nextNonce);
        byte[] cipher = crypto.secretBoxEncrypt(utf8("after-skipped-frame"), nextNonce, fixture.client().publicKey());
        assertArrayEquals(utf8("after-skipped-frame"), fixture.session().decryptSession(cipher));
        assertArrayEquals(nextNonce, fixture.session().sNonce());
    }

    @Test
    void decryptsSequentialEncryptedFramesEmittedFromOneCoalescedByteBuf() {
        Fixture fixture = loggedInFixture(sequence(24, 8));
        byte[] plaintext1 = utf8("first encrypted packet");
        byte[] plaintext2 = utf8("second encrypted packet");

        byte[] nonce1 = fixture.sNonce().clone();
        Nonces.incrementByTwo(nonce1);
        byte[] cipher1 = crypto.secretBoxEncrypt(plaintext1, nonce1, fixture.client().publicKey());

        byte[] nonce2 = nonce1.clone();
        Nonces.incrementByTwo(nonce2);
        byte[] cipher2 = crypto.secretBoxEncrypt(plaintext2, nonce2, fixture.client().publicKey());

        byte[] wire = concat(frameBytes(14102, 0, cipher1), frameBytes(10108, 0, cipher2));
        EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder());
        try {
            // Two complete encrypted frames in a single ByteBuf.
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(wire)));
            Frame decoded1 = channel.readInbound();
            Frame decoded2 = channel.readInbound();
            assertNotNull(decoded1);
            assertNotNull(decoded2);
            assertNull(channel.readInbound());
            assertEquals(14102, decoded1.messageId());
            assertEquals(10108, decoded2.messageId());

            // SNonce advances exactly once per frame, not once per TCP read/buffer.
            assertArrayEquals(plaintext1, fixture.session().decryptSession(decoded1.payload()));
            assertArrayEquals(plaintext2, fixture.session().decryptSession(decoded2.payload()));
            assertArrayEquals(nonce2, fixture.session().sNonce());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static byte[] frameBytes(int messageId, int version, byte[] payload) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(7 + payload.length);
        output.write((messageId >>> 8) & 0xFF);
        output.write(messageId & 0xFF);
        output.write((payload.length >>> 16) & 0xFF);
        output.write((payload.length >>> 8) & 0xFF);
        output.write(payload.length & 0xFF);
        output.write((version >>> 8) & 0xFF);
        output.write(version & 0xFF);
        output.writeBytes(payload);
        return output.toByteArray();
    }

    private SessionCrypto preparedSession() {
        SessionCrypto session = new SessionCrypto(crypto);
        session.beginSession();
        session.completeHandshake();
        return session;
    }

    private Fixture loggedInFixture(byte[] sNonce) {
        SessionCrypto session = preparedSession();
        SodiumCrypto.BoxKeyPair client = crypto.generateBoxKeyPair();
        byte[] clientPub = client.publicKey();
        byte[] clientPriv = client.privateKey();
        byte[] rNonce = crypto.blake2b24(concat(clientPub, ServerKeys.publicKey()));
        byte[] loginPayload = loginPayload(clientPub, clientPriv, sNonce, utf8("login"));

        session.decryptLogin(loginPayload);
        session.encryptLoginOk(utf8("ok"));
        assertEquals(SessionState.LOGGED, session.state());

        return new Fixture(session, client, sNonce.clone(), rNonce);
    }

    private byte[] loginPayload(byte[] clientPub, byte[] clientPriv, byte[] sNonce, byte[] loginData) {
        byte[] rNonce = crypto.blake2b24(concat(clientPub, ServerKeys.publicKey()));
        byte[] plaintext = concat(new byte[24], sNonce, loginData);
        byte[] box = crypto.boxEncrypt(plaintext, rNonce, ServerKeys.publicKey(), clientPriv);
        return concat(clientPub, box);
    }

    private record Fixture(SessionCrypto session, SodiumCrypto.BoxKeyPair client, byte[] sNonce, byte[] rNonce) {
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

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] sequence(int length, int start) {
        byte[] result = new byte[length];
        for (int i = 0; i < length; i++) {
            result[i] = (byte) (start + i);
        }
        return result;
    }

    private static byte[] concat(byte[]... parts) {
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
