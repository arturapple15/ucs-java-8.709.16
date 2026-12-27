package com.ucs.server.packets;

/**
 * 10113 GetDeviceTokenMessage marker. Its payload is ignored, as in C#
 * ({@code GetDeviceTokenMessage} does not override Decode).
 */
public final class GetDeviceTokenMessage {

    public static final int ID = 10113;

    private GetDeviceTokenMessage() {
    }
}
