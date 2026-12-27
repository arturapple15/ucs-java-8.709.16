package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

/**
 * 20103 LoginFailedMessage, ported from {@code Server/LoginFailedMessage.cs}.
 * The original constructor sets the header {@code Version = 9}.
 */
public final class LoginFailedMessage {

    public static final int ID = 20103;
    public static final int HEADER_VERSION = 9;

    public static final int ERROR_UPDATE = 8;
    public static final int ERROR_MAINTENANCE = 10;
    public static final int ERROR_BANNED = 11;
    public static final int ERROR_TIMEOUT_OR_FULL = 12;
    public static final int ERROR_LOCKED = 13;

    public static final String REASON_SERVER_FULL =
            "Sorry the Server is currently full! \n\nPlease try again in a few Minutes.\n";

    private LoginFailedMessage() {
    }

    /**
     * Encodes the body before encryption.
     *
     * @param errorCode     one of the {@code ERROR_*} constants
     * @param reason        optional human-readable reason
     * @param remainingTime maintenance time left, 0 otherwise
     */
    public static byte[] encode(int errorCode, String reason, int remainingTime) {
        return new ByteWriter(128)
                .writeInt(errorCode)
                .writeString(null) // ResourceFingerprintData
                .writeString(null) // RedirectDomain
                .writeString(null) // ContentUrl
                .writeString(null) // UpdateUrl
                .writeString(reason)
                .writeInt(remainingTime)
                .writeInt(-1)
                .writeByte(0)
                .writeInt(-1)
                .writeInt(-1)
                .writeInt(-1)
                .writeInt(-1)
                .toByteArray();
    }

    public static byte[] encode(int errorCode, String reason) {
        return encode(errorCode, reason, 0);
    }
}
