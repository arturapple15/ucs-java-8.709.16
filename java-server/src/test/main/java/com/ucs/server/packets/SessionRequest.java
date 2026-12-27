package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;

/**
 * 10100 SessionRequest payload, ported from
 * {@code Packets/Messages/Client/Authentication/SessionRequest.cs}.
 */
public record SessionRequest(
        int protocol,
        int keyVersion,
        int majorVersion,
        int unknown,
        int minorVersion,
        String hash,
        int deviceSo,
        int store) {

    public static final int ID = 10100;

    public static SessionRequest decode(byte[] payload) {
        ByteReader reader = new ByteReader(payload);
        int protocol = reader.readInt();
        int keyVersion = reader.readInt();
        int majorVersion = reader.readInt();
        int unknown = reader.readInt();
        int minorVersion = reader.readInt();
        String hash = reader.readString();
        int deviceSo = reader.readInt();
        int store = reader.readInt();
        return new SessionRequest(protocol, keyVersion, majorVersion, unknown, minorVersion, hash, deviceSo, store);
    }
}
