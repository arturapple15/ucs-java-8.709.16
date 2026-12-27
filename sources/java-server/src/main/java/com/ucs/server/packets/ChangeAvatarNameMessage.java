package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;

/**
 * 10212 ChangeAvatarNameMessage: {@code string PlayerName}.
 */
public final class ChangeAvatarNameMessage {

    public static final int ID = 10212;
    public static final int MAX_NAME_LENGTH = 15;

    private ChangeAvatarNameMessage() {
    }

    public static String decode(byte[] payload) {
        return new ByteReader(payload).readString();
    }

    public static boolean isValidName(String name) {
        return name != null && !name.isEmpty() && name.length() <= MAX_NAME_LENGTH;
    }
}
