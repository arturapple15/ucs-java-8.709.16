package com.ucs.server.crypto;

import java.util.Objects;

/**
 * Helper for the CoC-style 24-byte nonce arithmetic.
 *
 * <p>The original C# code calls {@code Increment()} with {@code timesToIncrease = 2},
 * which adds 2 to the unsigned 192-bit value stored in little-endian byte order.
 * Carry propagates from byte 0 towards byte 23; an overflow beyond 24 bytes wraps
 * modulo 2^192, exactly like the C# loop that drops the final carry.</p>
 */
public final class Nonces {

    public static final int NONCE_BYTES = 24;
    public static final int INCREMENT = 2;

    private Nonces() {
    }

    /** Adds 2 to the little-endian unsigned nonce in place. */
    public static void incrementByTwo(byte[] nonce) {
        Objects.requireNonNull(nonce, "nonce");
        incrementLittleEndian(nonce, INCREMENT);
    }

    /**
     * Adds {@code amount} to the little-endian unsigned integer stored in {@code nonce}, in place.
     */
    public static void incrementLittleEndian(byte[] nonce, int amount) {
        Objects.requireNonNull(nonce, "nonce");
        if (nonce.length == 0) {
            throw new IllegalArgumentException("nonce must not be empty");
        }
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be non-negative, got " + amount);
        }

        long carry = amount;
        for (int i = 0; i < nonce.length && carry != 0; i++) {
            long sum = (nonce[i] & 0xFFL) + carry;
            nonce[i] = (byte) sum;
            carry = sum >>> 8;
        }
    }
}
