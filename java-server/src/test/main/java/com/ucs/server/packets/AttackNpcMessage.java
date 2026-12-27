package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;

/**
 * 14134 AttackNpcMessage (C# {@code Packets/Messages/Client/AttackNpcMessage.cs}).
 *
 * <pre>
 *   int32 LevelId  // goblin mission id, e.g. 17000000 + mission index
 * </pre>
 */
public final class AttackNpcMessage {

    public static final int ID = 14_134;

    private AttackNpcMessage() {
    }

    public static int decode(byte[] payload) {
        return new ByteReader(payload).readInt();
    }
}
