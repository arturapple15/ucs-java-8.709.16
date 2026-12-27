package com.ucs.server.packets;

import com.ucs.server.protocol.ByteReader;

/**
 * 14102 ExecuteCommandsMessage (C# {@code ExecuteCommandsMessage.cs}).
 *
 * <pre>
 *   int32 CTick
 *   int32 Checksum
 *   int32 Count
 *   byte[] commands  // Count subcommands: each starts with int32 CommandID
 * </pre>
 *
 * <p>An idle 5-second client tick carries {@code Count = 0} (or {@code -1}) and no subcommands.
 * The three header fields are read tolerantly so a short payload behaves as an empty tick
 * instead of throwing; subcommands are parsed sequentially by
 * {@link com.ucs.server.game.CommandDispatcher}.</p>
 */
public final class ExecuteCommandsMessage {

    public static final int ID = 14102;
    public static final int MIN_COMMAND_COUNT = -1;
    public static final int MAX_COMMAND_COUNT = 450;

    private ExecuteCommandsMessage() {
    }

    public record Decoded(int clientTick, int checksum, int count, byte[] commandsData) {
    }

    public static Decoded decode(byte[] payload) {
        ByteReader reader = new ByteReader(payload == null ? new byte[0] : payload);
        int clientTick = readOptionalInt(reader);
        int checksum = readOptionalInt(reader);
        int count = readOptionalInt(reader);
        byte[] commands = reader.readBytes(reader.remaining());
        return new Decoded(clientTick, checksum, count, commands);
    }

    /**
     * The C# BinaryReader-based helper returns zero-filled words at end of stream; here a
     * missing header field simply becomes 0 and consumes nothing further.
     */
    private static int readOptionalInt(ByteReader reader) {
        if (reader.remaining() <= 0) {
            return 0;
        }
        if (reader.remaining() < Integer.BYTES) {
            int remaining = reader.remaining();
            reader.skip(remaining);
            return 0;
        }
        return reader.readInt();
    }
}
