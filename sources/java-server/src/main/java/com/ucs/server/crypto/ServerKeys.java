package com.ucs.server.crypto;

/**
 * Static server keys ported from {@code Core/Crypto/Key.cs}.
 *
 * <p>Only the Curve25519 key pair and the 24-byte zero {@code NonceKey} are ported.
 * The RC4 tables from the legacy, inactive client implementation are intentionally omitted.</p>
 */
public final class ServerKeys {

    public static final int KEY_BYTES = 32;
    public static final int NONCE_KEY_BYTES = 24;

    // Core/Crypto/Key.cs -> PrivateKey
    private static final byte[] PRIVATE_KEY = hex(
            "1891D401FADB51D25D3A9174D472A9F691A45B974285D47729C45C6538070D85");

    // Core/Crypto/Key.cs -> PublicKey
    private static final byte[] PUBLIC_KEY = hex(
            "72F1A4A4C48E44DA0C42310F800E96624E6DC6A641A9D41C3B5039D8DFADC27E");

    // Core/Crypto/Key.cs -> NonceKey: 24 zero bytes, used by HandshakeSuccess (20100).
    private static final byte[] NONCE_KEY = new byte[NONCE_KEY_BYTES];

    private ServerKeys() {
    }

    public static byte[] privateKey() {
        return PRIVATE_KEY.clone();
    }

    public static byte[] publicKey() {
        return PUBLIC_KEY.clone();
    }

    public static byte[] nonceKey() {
        return NONCE_KEY.clone();
    }

    private static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }
}
