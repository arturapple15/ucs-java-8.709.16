package com.ucs.server.protocol;

/**
 * Thrown when a packet contains a malformed value (for example, a boolean other than 0/1
 * or an impossible length prefix).
 */
public final class ProtocolException extends RuntimeException {

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
