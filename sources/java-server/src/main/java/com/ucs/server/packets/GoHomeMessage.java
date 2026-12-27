package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;

/**
 * 14101 GoHomeMessage (C# {@code Packets/Messages/Client/GoHomeMessage.cs}).
 *
 * <pre>
 *   int32 State  // 0 = end battle and return home, 1 = war mode
 * </pre>
 */
public final class GoHomeMessage {

    public static final int ID = 14_101;

    private GoHomeMessage() {
    }

    public static int decodeState(byte[] payload) {
        if (payload == null || payload.length < Integer.BYTES) {
            return 0;
        }
        return new ByteReader(payload).readInt();
    }
}
