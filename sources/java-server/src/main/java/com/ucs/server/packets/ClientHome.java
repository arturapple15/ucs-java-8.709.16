package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

import java.util.Objects;

/**
 * Minimal ClientHome encoder, ported from {@code Logic/ClientHome.cs}.
 */
public final class ClientHome {

    public static final String EMPTY_EVENTS_JSON = "{\"event\":[]}";

    private ClientHome() {
    }

    public static byte[] encode(long id, int shieldTime, int protectionTime, int timeOut, String villageJson) {
        Objects.requireNonNull(villageJson, "villageJson");
        return new ByteWriter(Math.max(256, villageJson.length() / 2))
                .writeLong(id)
                .writeInt(shieldTime)
                .writeInt(protectionTime)
                .writeInt(timeOut)
                .writeCompressed(villageJson)
                .writeCompressed(EMPTY_EVENTS_JSON)
                .toByteArray();
    }
}
