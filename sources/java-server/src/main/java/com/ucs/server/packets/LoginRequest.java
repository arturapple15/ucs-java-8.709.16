package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ProtocolException;

import java.nio.charset.StandardCharsets;

/**
 * Decoded body of 10101 LoginMessage (the plaintext after the 48-byte crypto prefix).
 *
 * <p>Field order follows {@code LoginMessage.Decode()} in
 * {@code Packets/Messages/Client/Authentication/LoginMessage.cs}. Only the identity/version
 * prefix ({@code UserID}, {@code UserToken}, {@code MajorVersion}, {@code ContentVersion},
 * {@code MinorVersion}) is mandatory. The client may send a shortened 10101 on first login
 * without the trailing fields; as in the C# {@code Reader}, missing optional fields fall back
 * to {@code null}/{@code 0}/{@code false} instead of throwing {@code BufferUnderflowException}.</p>
 */
public record LoginRequest(
        long userId,
        String userToken,
        int majorVersion,
        int contentVersion,
        int minorVersion,
        String masterHash,
        String udid,
        String openUdid,
        String macAddress,
        String deviceModel,
        int localeKey,
        String region,
        String advertisingGuid,
        String osVersion,
        boolean android,
        String ignoredString,
        String androidDeviceId,
        String facebookDistributionId,
        String vendorGuid,
        long seed,
        int ignoredByte,
        String ignoredString1,
        String ignoredString2,
        String clientVersion) {

    public static final int ID = 10101;

    public static LoginRequest decode(byte[] payload) {
        ByteReader reader = new ByteReader(payload);

        long userId = reader.readLong();
        byte[] tokenBytes = reader.readByteArray();
        String userToken = decodeUserToken(tokenBytes);

        int majorVersion = reader.readInt();
        int contentVersion = reader.readInt();
        int minorVersion = reader.readInt();

        // Everything below is optional: a shortened 10101 may end here (or after any
        // following field). Check remaining() before every optional read, matching the
        // tolerant C# Reader which returns null/0 at end-of-stream.
        String masterHash = readOptionalString(reader);
        String udid = readOptionalString(reader);
        String openUdid = readOptionalString(reader);
        String macAddress = readOptionalString(reader);
        String deviceModel = readOptionalString(reader);
        int localeKey = readOptionalInt(reader);
        String region = readOptionalString(reader);
        String advertisingGuid = readOptionalString(reader);
        String osVersion = readOptionalString(reader);
        boolean android = readOptionalBoolean(reader);
        String ignoredString = readOptionalString(reader);
        String androidDeviceId = readOptionalString(reader);
        String facebookDistributionId = readOptionalString(reader);

        // The real 8.x client sends an extra advertisingTrackingEnabled boolean after
        // facebookDistributionId, while the C# reference skips it. Parse both tail layouts
        // when the bytes are present, and safely fall back to defaults on a truncated tail.
        Tail tail = parseTail(reader.readBytes(reader.remaining()));

        return new LoginRequest(
                userId, userToken, majorVersion, contentVersion, minorVersion,
                masterHash, udid, openUdid, macAddress, deviceModel, localeKey,
                region, advertisingGuid, osVersion, android, ignoredString,
                androidDeviceId, facebookDistributionId, tail.vendorGuid, tail.seed,
                tail.ignoredByte, tail.ignoredString1, tail.ignoredString2,
                tail.clientVersion);
    }

    private static String readOptionalString(ByteReader reader) {
        if (reader.remaining() <= 0) {
            return null;
        }
        if (reader.remaining() < Integer.BYTES) {
            skipRemaining(reader);
            return null;
        }
        int length = reader.readInt();
        if (length == -1) {
            return null;
        }
        if (length < -1 || length > reader.remaining()) {
            // C# ReadString returns null when the length is invalid/truncated.
            skipRemaining(reader);
            return null;
        }
        return new String(reader.readBytes(length), StandardCharsets.UTF_8);
    }

    private static int readOptionalInt(ByteReader reader) {
        if (reader.remaining() < Integer.BYTES) {
            skipRemaining(reader);
            return 0;
        }
        return reader.readInt();
    }

    private static boolean readOptionalBoolean(ByteReader reader) {
        if (reader.remaining() <= 0) {
            return false;
        }
        return reader.readByte() == 1;
    }

    private static void skipRemaining(ByteReader reader) {
        int remaining = reader.remaining();
        if (remaining > 0) {
            reader.skip(remaining);
        }
    }

    /**
     * Parses the fields after {@code FacebookDistributionID}: {@code VendorGUID}, {@code Seed},
     * ignored byte, two ignored strings and {@code ClientVersion}.
     *
     * <p>Two layouts exist in the wild: the C# reference layout starts directly with
     * {@code VendorGUID}, while the 8.x wire layout has a one-byte
     * {@code advertisingTrackingEnabled} boolean before it. Both candidates are tried; an
     * exact-to-end match wins, otherwise the candidate that consumes more bytes is used, and
     * a truncated/empty tail simply yields default values.</p>
     */
    private static Tail parseTail(byte[] bytes) {
        if (bytes.length == 0) {
            return new Tail();
        }
        TailCandidate withoutTrackingFlag = parseTailCandidate(bytes, false);
        TailCandidate withTrackingFlag = parseTailCandidate(bytes, true);
        if (withoutTrackingFlag.exact()) {
            return withoutTrackingFlag.tail();
        }
        if (withTrackingFlag.exact()) {
            return withTrackingFlag.tail();
        }
        return withTrackingFlag.consumed() > withoutTrackingFlag.consumed()
                ? withTrackingFlag.tail()
                : withoutTrackingFlag.tail();
    }

    private static TailCandidate parseTailCandidate(byte[] bytes, boolean hasTrackingFlag) {
        ByteReader reader = new ByteReader(bytes);
        Tail tail = new Tail();
        int consumed = 0;
        try {
            if (hasTrackingFlag) {
                reader.readBoolean();
                consumed = reader.position();
            }
            tail.vendorGuid = reader.readString();
            consumed = reader.position();
            tail.seed = reader.readUInt();
            consumed = reader.position();
            tail.ignoredByte = reader.readByte();
            consumed = reader.position();
            tail.ignoredString1 = reader.readString();
            consumed = reader.position();
            tail.ignoredString2 = reader.readString();
            consumed = reader.position();
            tail.clientVersion = reader.readString();
            consumed = reader.position();
            return new TailCandidate(tail, consumed, reader.remaining() == 0);
        } catch (RuntimeException ignored) {
            // Truncated or malformed optional tail: keep fields parsed so far.
            return new TailCandidate(tail, consumed, false);
        }
    }

    private static final class Tail {
        String vendorGuid;
        long seed;
        int ignoredByte;
        String ignoredString1;
        String ignoredString2;
        String clientVersion;
    }

    private record TailCandidate(Tail tail, int consumed, boolean exact) {
    }

    /**
     * C# reads UserToken as bytes and prints them as UTF-8, then, if the string contains
     * characters outside printable ASCII, reinterprets the first 8 bytes as a little-endian
     * unsigned 64-bit number ({@code BitConverter.ToUInt64(bytes, 0).ToString()}).
     */
    private static String decodeUserToken(byte[] tokenBytes) {
        if (tokenBytes == null) {
            return null;
        }
        if (isBinaryToken(tokenBytes)) {
            if (tokenBytes.length < Long.BYTES) {
                throw new ProtocolException("Binary user token is shorter than 8 bytes: " + tokenBytes.length);
            }
            long value = 0;
            for (int i = Long.BYTES - 1; i >= 0; i--) {
                value = (value << 8) | (tokenBytes[i] & 0xFFL);
            }
            return Long.toUnsignedString(value);
        }
        return new String(tokenBytes, StandardCharsets.UTF_8);
    }

    private static boolean isBinaryToken(byte[] bytes) {
        for (byte b : bytes) {
            int unsigned = b & 0xFF;
            if (unsigned < 0x20 || unsigned > 0x7E) {
                return true;
            }
        }
        return false;
    }
}
