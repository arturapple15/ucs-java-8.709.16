package com.ucs.server.packets;

import com.ucs.server.protocol.ByteWriter;

/**
 * 20113 SetDeviceTokenMessage, sent in response to 10113 GetDeviceTokenMessage
 * (C# {@code SetDeviceTokenMessage.Encode}: {@code AddString(Avatar.UserToken)}).
 */
public final class SetDeviceTokenMessage {

    public static final int ID = 20113;

    private SetDeviceTokenMessage() {
    }

    public static byte[] encode(String userToken) {
        return new ByteWriter(64).writeString(userToken).toByteArray();
    }
}
