package com.ucs.server.crypto;

/**
 * Session states matching the numeric values from C# {@code Logic/Enums/State.cs}.
 * Value 2 is intentionally absent, as in the original enum.
 */
public enum SessionState {
    DISCONNECTED(0),
    SESSION(1),
    SESSION_OK(3),
    LOGIN(4),
    LOGGED(5);

    private final int code;

    SessionState(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    /** Equivalent of C# {@code state >= other} comparisons. */
    public boolean atLeast(SessionState other) {
        return this.code >= other.code;
    }
}
