package com.ucs.server.packets;

import com.ucs.server.config.ServerVersion;
import com.ucs.server.model.Account;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.LoginFailedInfo;
import com.ucs.server.testsupport.PacketTestSupport.LoginOkInfo;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginPacketsTest {

    private static final byte[] PRINTABLE_TOKEN = "token-abc".getBytes(StandardCharsets.UTF_8);

    @Test
    void parsesServerVersionFromConfigString() {
        ServerVersion version = ServerVersion.parse("8.709.16");
        assertEquals(8, version.major());
        assertEquals(709, version.build());
        assertEquals(16, version.content());
        assertEquals("8.709.16", version.toString());

        assertThrows(IllegalArgumentException.class, () -> ServerVersion.parse("8.709"));
        assertThrows(IllegalArgumentException.class, () -> ServerVersion.parse("8.x.16"));
    }

    @Test
    void decodesSessionRequest10100() {
        byte[] payload = new ByteWriter()
                .writeInt(1)       // Protocol
                .writeInt(2)       // KeyVersion
                .writeInt(8)       // MajorVersion
                .writeInt(0)       // Unknown
                .writeInt(709)     // MinorVersion
                .writeString("fingerprint-hash")
                .writeInt(10)      // DeviceSo
                .writeInt(2)       // Store
                .toByteArray();

        SessionRequest request = SessionRequest.decode(payload);

        assertEquals(SessionRequest.ID, 10100);
        assertEquals(1, request.protocol());
        assertEquals(2, request.keyVersion());
        assertEquals(8, request.majorVersion());
        assertEquals(0, request.unknown());
        assertEquals(709, request.minorVersion());
        assertEquals("fingerprint-hash", request.hash());
        assertEquals(10, request.deviceSo());
        assertEquals(2, request.store());
    }

    @Test
    void decodesLoginRequest10101WithPrintableToken() {
        byte[] payload = loginPayload(424_242L, PRINTABLE_TOKEN, 0x1234ABCDL, "ru-RU", true, "8.709.16");

        LoginRequest request = LoginRequest.decode(payload);

        assertEquals(LoginRequest.ID, 10101);
        assertEquals(424_242L, request.userId());
        assertEquals("token-abc", request.userToken());
        assertEquals(8, request.majorVersion());
        assertEquals(16, request.contentVersion());
        assertEquals(709, request.minorVersion());
        assertEquals("master-hash", request.masterHash());
        assertEquals("udid-1", request.udid());
        assertEquals("openudid-1", request.openUdid());
        assertEquals("00:00:00:00:00:00", request.macAddress());
        assertEquals("Pixel", request.deviceModel());
        assertEquals(0, request.localeKey());
        assertEquals("ru-RU", request.region());
        assertEquals("adv-guid", request.advertisingGuid());
        assertEquals("14", request.osVersion());
        assertTrue(request.android());
        assertNull(request.ignoredString());
        assertEquals("android-device-id", request.androidDeviceId());
        assertEquals("facebook-dist-id", request.facebookDistributionId());
        assertEquals("vendor-guid", request.vendorGuid());
        assertEquals(0x1234ABCDL, request.seed());
        assertEquals(0, request.ignoredByte());
        assertNull(request.ignoredString1());
        assertNull(request.ignoredString2());
        assertEquals("8.709.16", request.clientVersion());
    }

    @Test
    void decodesLoginRequest10101WithBinaryTokenLikeCSharp() {
        long tokenValue = 0x1122334455667788L;
        byte[] binaryToken = {
                (byte) 0x88, 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11
        };
        byte[] payload = loginPayload(0L, binaryToken, 99L, "en-US", false, "8.709.16");

        LoginRequest request = LoginRequest.decode(payload);

        assertEquals(Long.toUnsignedString(tokenValue), request.userToken());
        assertEquals(0L, request.userId());
        assertEquals(99L, request.seed());
        assertEquals(false, request.android());
        assertEquals("en-US", request.region());
    }

    @Test
    void decodesNullTokenAsNull() {
        byte[] payload = loginPayload(0L, null, 1L, "en-US", true, "8.709.16");
        assertNull(LoginRequest.decode(payload).userToken());
    }

    @Test
    void decodesShortenedLoginRequestAfterVersions() {
        byte[] payload = new ByteWriter(64)
                .writeLong(0L)
                .writeByteArray(new byte[0])
                .writeInt(8)      // MajorVersion
                .writeInt(16)     // ContentVersion
                .writeInt(709)    // MinorVersion
                .toByteArray();

        LoginRequest request = assertDoesNotThrow(() -> LoginRequest.decode(payload));

        assertEquals(0L, request.userId());
        assertEquals("", request.userToken());
        assertEquals(8, request.majorVersion());
        assertEquals(16, request.contentVersion());
        assertEquals(709, request.minorVersion());
        assertNull(request.masterHash());
        assertNull(request.udid());
        assertNull(request.openUdid());
        assertNull(request.region());
        assertEquals(0, request.localeKey());
        assertEquals(false, request.android());
        assertNull(request.androidDeviceId());
        assertNull(request.vendorGuid());
        assertEquals(0L, request.seed());
        assertEquals(0, request.ignoredByte());
        assertNull(request.clientVersion());
    }

    @Test
    void decodesShortenedLoginRequestAfterMasterHashAndUdid() {
        byte[] payload = new ByteWriter(128)
                .writeLong(424_242L)
                .writeByteArray(PRINTABLE_TOKEN)
                .writeInt(8)
                .writeInt(16)
                .writeInt(709)
                .writeString("master-hash")
                .writeString("udid-1")
                .toByteArray();

        LoginRequest request = assertDoesNotThrow(() -> LoginRequest.decode(payload));

        assertEquals(424_242L, request.userId());
        assertEquals("token-abc", request.userToken());
        assertEquals("master-hash", request.masterHash());
        assertEquals("udid-1", request.udid());
        assertNull(request.openUdid());
        assertNull(request.region());
        assertEquals(false, request.android());
        assertEquals(0L, request.seed());
        assertNull(request.clientVersion());
    }

    @Test
    void neverThrowsWhenFullLoginPayloadIsTruncatedAfterVersionPrefix() {
        byte[] fullPayload = loginPayload(424_242L, PRINTABLE_TOKEN, 0x1234ABCDL, "ru-RU", true, "8.709.16");
        int corePrefixLength = Long.BYTES + Integer.BYTES + PRINTABLE_TOKEN.length + 3 * Integer.BYTES;
        for (int length = corePrefixLength; length <= fullPayload.length; length++) {
            byte[] truncated = Arrays.copyOf(fullPayload, length);
            LoginRequest request = assertDoesNotThrow(() -> LoginRequest.decode(truncated),
                    "truncated payload of " + length + " bytes must decode safely");
            assertEquals(424_242L, request.userId());
            assertEquals(8, request.majorVersion());
            assertEquals(16, request.contentVersion());
            assertEquals(709, request.minorVersion());
        }
    }

    @Test
    void decodesWireLayoutWithAdvertisingTrackingFlagBeforeVendorGuid() {
        byte[] payload = new ByteWriter(256)
                .writeLong(0L)
                .writeByteArray(new byte[0])
                .writeInt(8)
                .writeInt(16)
                .writeInt(709)
                .writeString("master-hash")
                .writeString("udid-1")
                .writeString("openudid-1")
                .writeString("00:00:00:00:00:00")
                .writeString("Pixel")
                .writeInt(0)
                .writeString("ru-RU")
                .writeString("adv-guid")
                .writeString("14")
                .writeBoolean(true)
                .writeString(null)
                .writeString("android-device-id")
                .writeString("facebook-dist-id")
                .writeBoolean(true) // advertisingTrackingEnabled, skipped by C# Decode
                .writeString("vendor-guid")
                .writeUInt(0x1234ABCDL)
                .writeByte(2)
                .writeString("ignored-1")
                .writeString(null)
                .writeString("8.709.16")
                .toByteArray();

        LoginRequest request = assertDoesNotThrow(() -> LoginRequest.decode(payload));

        assertEquals("ru-RU", request.region());
        assertTrue(request.android());
        assertEquals("android-device-id", request.androidDeviceId());
        assertEquals("facebook-dist-id", request.facebookDistributionId());
        assertEquals("vendor-guid", request.vendorGuid());
        assertEquals(0x1234ABCDL, request.seed());
        assertEquals(2, request.ignoredByte());
        assertEquals("ignored-1", request.ignoredString1());
        assertNull(request.ignoredString2());
        assertEquals("8.709.16", request.clientVersion());
    }

    @Test
    void encodesHandshakeSuccess20100() {
        byte[] expected = new ByteWriter().writeInt(24).writeBytes(new byte[24]).toByteArray();
        assertEquals(28, expected.length);
        assertEquals(HandshakeSuccessMessage.ID, 20100);
        assertArrayEquals(expected, HandshakeSuccessMessage.encode());
        assertArrayEquals(HexFormat.of().parseHex("00000018" + "00".repeat(24)), HandshakeSuccessMessage.encode());
    }

    @Test
    void encodesLoginOk20104Body() {
        Account account = Account.starter(424_242L, "token-abc", "ru");
        ServerVersion version = ServerVersion.parse("8.709.16");

        byte[] body = LoginOkMessage.encode(account, version);
        LoginOkInfo info = PacketTestSupport.parseLoginOkBody(body, 424_242L, "token-abc", "RU", 8, 709, 16);

        assertEquals(LoginOkMessage.ID, 20104);
        assertEquals(424_242L, info.userId());
        assertEquals("RU", info.region());
        assertEquals(16, info.content());
    }

    @Test
    void encodesLoginFailed20103BodyAndConstants() {
        byte[] body = LoginFailedMessage.encode(LoginFailedMessage.ERROR_TIMEOUT_OR_FULL, "full", 30);
        LoginFailedInfo info = PacketTestSupport.parseLoginFailedBody(body);

        assertEquals(LoginFailedMessage.ID, 20103);
        assertEquals(LoginFailedMessage.HEADER_VERSION, 9);
        assertEquals(12, info.errorCode());
        assertEquals("full", info.reason());
        assertEquals(30, info.remainingTime());
        assertNull(info.updateUrl());
    }

    @Test
    void encodesKeepAliveIdsAndEmptyOkBody() {
        assertEquals(10108, KeepAliveMessage.ID);
        assertEquals(20108, KeepAliveOkMessage.ID);
        assertEquals(0, KeepAliveOkMessage.encode().length);
    }

    private static byte[] loginPayload(long userId, byte[] tokenBytes, long seed, String region,
                                       boolean android, String clientVersion) {
        return new ByteWriter(256)
                .writeLong(userId)
                .writeByteArray(tokenBytes)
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
                .writeBoolean(android)
                .writeString(null) // ignored
                .writeString("android-device-id")
                .writeString("facebook-dist-id")
                .writeString("vendor-guid")
                .writeUInt(seed)
                .writeByte(0)     // ignored
                .writeString(null) // ignored
                .writeString(null) // ignored
                .writeString(clientVersion)
                .toByteArray();
    }
}
