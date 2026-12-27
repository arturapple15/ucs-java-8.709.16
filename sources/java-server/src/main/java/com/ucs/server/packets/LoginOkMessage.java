package com.ucs.server.packets;

import com.ucs.server.config.ServerVersion;
import com.ucs.server.model.Account;
import com.ucs.server.protocol.ByteWriter;

import java.util.Locale;

/**
 * 20104 LoginOkMessage, ported from {@code Server/LoginOkMessage.cs}.
 */
public final class LoginOkMessage {

    public static final int ID = 20104;
    public static final String FACEBOOK_APPLICATION_ID = "766523513498250";
    public static final String CLIENT_TIMESTAMP_1 = "1482970881296";
    public static final String CLIENT_TIMESTAMP_2 = "1482952262000";

    private LoginOkMessage() {
    }

    public static byte[] encode(Account account, ServerVersion version) {
        return new ByteWriter(192)
                .writeLong(account.userId())
                .writeLong(account.userId())
                .writeString(account.userToken())
                .writeString(null)
                .writeString(null)
                .writeInt(version.major())
                .writeInt(version.build())
                .writeInt(version.content())
                .writeString("prod")
                .writeInt(3)   // session count
                .writeInt(490) // playtime seconds
                .writeInt(0)
                .writeString(FACEBOOK_APPLICATION_ID)
                .writeString(CLIENT_TIMESTAMP_1)
                .writeString(CLIENT_TIMESTAMP_2)
                .writeInt(0)
                .writeString(null)
                .writeString(account.region().toUpperCase(Locale.ROOT))
                .writeString(null)
                .writeInt(1)
                .toByteArray();
    }
}
