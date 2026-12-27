package com.ucs.server.crypto;

import java.util.Objects;

/**
 * Result of {@link SessionCrypto#decryptLogin(byte[])}.
 *
 * @param clientPublicKey 32-byte client public key (also used as the session secretbox key)
 * @param sNonce          24-byte client-to-server nonce taken from plaintext bytes 24..47
 * @param rNonce          24-byte Blake2b(clientPublicKey || serverPublicKey), used for LoginOk
 * @param payload         login payload after the 48-byte prefix (the data decoded by LoginMessage)
 */
public record DecryptedLogin(byte[] clientPublicKey, byte[] sNonce, byte[] rNonce, byte[] payload) {

    public DecryptedLogin {
        clientPublicKey = copyWithLength(clientPublicKey, SodiumCrypto.PUBLIC_KEY_BYTES, "clientPublicKey");
        sNonce = copyWithLength(sNonce, SodiumCrypto.NONCE_BYTES, "sNonce");
        rNonce = copyWithLength(rNonce, SodiumCrypto.NONCE_BYTES, "rNonce");
        Objects.requireNonNull(payload, "payload");
        payload = payload.clone();
    }

    @Override
    public byte[] clientPublicKey() {
        return clientPublicKey.clone();
    }

    @Override
    public byte[] sNonce() {
        return sNonce.clone();
    }

    @Override
    public byte[] rNonce() {
        return rNonce.clone();
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    private static byte[] copyWithLength(byte[] value, int expected, String name) {
        Objects.requireNonNull(value, name);
        if (value.length != expected) {
            throw new IllegalArgumentException(name + " must be " + expected + " bytes, got " + value.length);
        }
        return value.clone();
    }
}
