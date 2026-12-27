package com.ucs.server.crypto;

/**
 * Thrown when cryptographic input is malformed or authentication fails
 * (for example, a tampered MAC or a too-short ciphertext).
 */
public final class CryptoException extends RuntimeException {

    public CryptoException(String message) {
        super(message);
    }

    public CryptoException(String message, Throwable cause) {
        super(message, cause);
    }
}
