package com.ucs.server.packets;

import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.util.Map;
import java.util.Objects;

/**
 * 24101 OwnHomeDataMessage, ported from {@code Server/OwnHomeDataMessage.cs}
 * (the modern branch used when LoginMessage.MinorVersion >= 551).
 *
 * <pre>
 *   int32 0
 *   int32 -1
 *   int32 unix time
 *   ClientHome
 *   ClientAvatar
 *   int32 war mode (0)
 *   int32 0
 *   int64 0, int64 0, int64 0
 * </pre>
 *
 * <p>Unlike the C# method, which is {@code async void} and may be encrypted before
 * {@code Avatar.Encode()} completes, this encoder is fully synchronous: the returned payload is
 * complete before the caller encrypts it.</p>
 */
public final class OwnHomeDataMessage {

    public static final int ID = 24101;
    public static final int DEFAULT_SHIELD_TIME = 0;
    public static final int DEFAULT_PROTECTION_TIME = 0;
    public static final int DEFAULT_TIME_OUT = 7200;

    private OwnHomeDataMessage() {
    }

    public static byte[] encode(Account account, String villageJson, long unixTimeSeconds) {
        return encode(account, villageJson, unixTimeSeconds, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf());
    }

    public static byte[] encode(Account account, String villageJson, long unixTimeSeconds,
                                Map<Integer, Integer> units, Map<Integer, Integer> spells) {
        return encode(account, villageJson, unixTimeSeconds, units, spells, DEFAULT_TIME_OUT);
    }

    public static byte[] encode(Account account, String villageJson, long unixTimeSeconds,
                                Map<Integer, Integer> units, Map<Integer, Integer> spells,
                                int timeoutSeconds) {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(villageJson, "villageJson");

        ByteWriter data = new ByteWriter(1024 + villageJson.length() / 2);

        data.writeInt(0);
        data.writeInt(-1);
        data.writeInt(Math.toIntExact(unixTimeSeconds));

        data.writeBytes(ClientHome.encode(
                account.userId(),
                DEFAULT_SHIELD_TIME,
                DEFAULT_PROTECTION_TIME,
                timeoutSeconds,
                villageJson));

        data.writeBytes(ClientAvatarEncoder.encode(account, units, spells));

        data.writeInt(0); // PlayerState == WAR_MODE ? 1 : 0
        data.writeInt(0);
        data.writeLong(0);
        data.writeLong(0);
        data.writeLong(0);

        return data.toByteArray();
    }

    /** Encodes 24101 for a live player including army and goblin campaign stars. */
    public static byte[] encode(PlayerState player, long unixTimeSeconds) {
        return encode(player, unixTimeSeconds, DEFAULT_TIME_OUT);
    }

    /**
     * Same as {@link #encode(PlayerState, long)} with the personal-break timeout used by C#
     * {@code OwnHomeDataMessage}: {@code 7200 - (now - time_out_timestamp)}, where the timestamp
     * is captured on login ({@code LoginMessage.LogUser}).
     */
    public static byte[] encode(PlayerState player, long unixTimeSeconds, int timeoutSeconds) {
        Objects.requireNonNull(player, "player");
        String villageJson = Objects.requireNonNull(player.village().toJson(), "villageJson");
        ByteWriter data = new ByteWriter(1024 + villageJson.length() / 2);

        data.writeInt(0);
        data.writeInt(-1);
        data.writeInt(Math.toIntExact(unixTimeSeconds));

        int shieldTime;
        int protectionTime;
        synchronized (player) {
            player.refreshShieldTimes(unixTimeSeconds);
            shieldTime = player.shieldTime();
            protectionTime = player.protectionTime();
        }
        data.writeBytes(ClientHome.encode(
                player.account().userId(),
                shieldTime,
                protectionTime,
                timeoutSeconds,
                villageJson));

        data.writeBytes(ClientAvatarEncoder.encode(player));

        data.writeInt(0); // PlayerState == WAR_MODE ? 1 : 0
        data.writeInt(0);
        data.writeLong(0);
        data.writeLong(0);
        data.writeLong(0);

        return data.toByteArray();
    }
}
