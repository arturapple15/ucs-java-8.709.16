package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;

/**
 * 14715 SendGlobalChatLineMessage (C# {@code Packets/Messages/Client/SendGlobalChatLineMessage.cs}).
 *
 * <pre>
 *   string Message
 * </pre>
 */
public final class SendGlobalChatLineMessage {

    public static final int ID = 14_715;

    private SendGlobalChatLineMessage() {
    }

    public static String decode(byte[] payload) {
        return new ByteReader(payload).readString();
    }
}
