package com.ucs.server.packets;

/**
 * 20108 KeepAliveOkMessage, ported from {@code Server/KeepAliveOkMessage.cs}.
 * The decoded body is empty; after LOGGED it is still wrapped into a secretbox by the session layer.
 */
public final class KeepAliveOkMessage {

    public static final int ID = 20108;

    private KeepAliveOkMessage() {
    }

    public static byte[] encode() {
        return new byte[0];
    }
}
