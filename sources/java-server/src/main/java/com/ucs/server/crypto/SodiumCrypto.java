package com.ucs.server.crypto;

import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.bouncycastle.crypto.engines.Salsa20Engine;
import org.bouncycastle.crypto.macs.Poly1305;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;
import org.bouncycastle.math.ec.rfc7748.X25519;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Objects;

/**
 * Pure-Java implementation of the NaCl primitives used by the CoC protocol, backed by
 * BouncyCastle's lightweight API (X25519, Salsa20, Poly1305, Blake2b). No desktop JNA,
 * {@code libsodium.dll} or Android native {@code .so} is required.
 *
 * <ul>
 *   <li>{@code crypto_box_easy/open_easy} - Curve25519 + XSalsa20-Poly1305 (MAC + ciphertext, no zero prefix);</li>
 *   <li>{@code crypto_secretbox_easy/open_easy} - XSalsa20-Poly1305 session packets;</li>
 *   <li>{@code crypto_generichash} - unkeyed Blake2b with a 24-byte digest.</li>
 * </ul>
 *
 * <p>Every method returns fresh arrays and does not mutate caller-provided buffers.</p>
 */
public final class SodiumCrypto {

    public static final int PUBLIC_KEY_BYTES = 32;
    public static final int PRIVATE_KEY_BYTES = 32;
    public static final int NONCE_BYTES = 24;
    public static final int MAC_BYTES = 16;
    public static final int BLAKE2B24_BYTES = 24;

    private static final int KEY_BYTES = 32;
    private static final int ZERO_BLOCK_BYTES = 32;

    private static final SodiumCrypto INSTANCE = new SodiumCrypto();
    private static final SecureRandom RANDOM = new SecureRandom();

    private SodiumCrypto() {
    }

    public static SodiumCrypto getInstance() {
        return INSTANCE;
    }

    /** Unkeyed Blake2b with a 24-byte output, equivalent to C# {@code Blake2BHasher.Finish()}. */
    public byte[] blake2b24(byte[] input) {
        Objects.requireNonNull(input, "input");
        Blake2bDigest digest = new Blake2bDigest(null, BLAKE2B24_BYTES, null, null);
        digest.update(input, 0, input.length);
        byte[] output = new byte[BLAKE2B24_BYTES];
        digest.doFinal(output, 0);
        return output;
    }

    /**
     * Public-key authenticated encryption: {@code crypto_box_easy}.
     *
     * @param plaintext           message to encrypt
     * @param nonce               24-byte nonce
     * @param recipientPublicKey  32-byte public key of the receiver
     * @param senderPrivateKey    32-byte private key of the sender
     * @return 16-byte MAC followed by ciphertext ({@code plaintext.length + 16} bytes)
     */
    public byte[] boxEncrypt(byte[] plaintext, byte[] nonce, byte[] recipientPublicKey, byte[] senderPrivateKey) {
        Objects.requireNonNull(plaintext, "plaintext");
        requireLength(nonce, NONCE_BYTES, "nonce");
        requireLength(recipientPublicKey, PUBLIC_KEY_BYTES, "recipientPublicKey");
        requireLength(senderPrivateKey, PRIVATE_KEY_BYTES, "senderPrivateKey");

        byte[] sharedKey = boxSharedKey(senderPrivateKey, recipientPublicKey);
        return secretBoxEncrypt(plaintext, nonce, sharedKey);
    }

    /**
     * Opens a {@code crypto_box_easy} ciphertext (16-byte MAC + ciphertext).
     *
     * @param ciphertext            encrypted message, at least 16 bytes
     * @param nonce                 24-byte nonce
     * @param senderPublicKey       32-byte public key of the sender
     * @param recipientPrivateKey   32-byte private key of the receiver
     * @return decrypted plaintext
     * @throws CryptoException if the ciphertext is too short or the MAC does not verify
     */
    public byte[] boxDecrypt(byte[] ciphertext, byte[] nonce, byte[] senderPublicKey, byte[] recipientPrivateKey) {
        Objects.requireNonNull(ciphertext, "ciphertext");
        requireLength(nonce, NONCE_BYTES, "nonce");
        requireLength(senderPublicKey, PUBLIC_KEY_BYTES, "senderPublicKey");
        requireLength(recipientPrivateKey, PRIVATE_KEY_BYTES, "recipientPrivateKey");
        requireMinLength(ciphertext, MAC_BYTES, "ciphertext");

        byte[] sharedKey = boxSharedKey(recipientPrivateKey, senderPublicKey);
        return secretBoxDecrypt(ciphertext, nonce, sharedKey);
    }

    /**
     * Symmetric authenticated encryption: {@code crypto_secretbox_easy}.
     *
     * @return 16-byte MAC followed by ciphertext ({@code plaintext.length + 16} bytes)
     */
    public byte[] secretBoxEncrypt(byte[] plaintext, byte[] nonce, byte[] key) {
        Objects.requireNonNull(plaintext, "plaintext");
        requireLength(nonce, NONCE_BYTES, "nonce");
        requireLength(key, KEY_BYTES, "key");

        byte[] stream = xsalsa20Stream(key, nonce, Math.addExact(ZERO_BLOCK_BYTES, plaintext.length));
        byte[] polyKey = new byte[ZERO_BLOCK_BYTES];
        System.arraycopy(stream, 0, polyKey, 0, ZERO_BLOCK_BYTES);

        byte[] ciphertextData = new byte[plaintext.length];
        for (int i = 0; i < plaintext.length; i++) {
            ciphertextData[i] = (byte) (plaintext[i] ^ stream[ZERO_BLOCK_BYTES + i]);
        }
        byte[] tag = poly1305(ciphertextData, polyKey);

        byte[] output = new byte[Math.addExact(MAC_BYTES, plaintext.length)];
        System.arraycopy(tag, 0, output, 0, MAC_BYTES);
        System.arraycopy(ciphertextData, 0, output, MAC_BYTES, ciphertextData.length);
        return output;
    }

    /**
     * Opens a {@code crypto_secretbox_easy} ciphertext (16-byte MAC + ciphertext).
     *
     * @throws CryptoException if the ciphertext is too short or the MAC does not verify
     */
    public byte[] secretBoxDecrypt(byte[] ciphertext, byte[] nonce, byte[] key) {
        Objects.requireNonNull(ciphertext, "ciphertext");
        requireLength(nonce, NONCE_BYTES, "nonce");
        requireLength(key, KEY_BYTES, "key");
        requireMinLength(ciphertext, MAC_BYTES, "ciphertext");

        int dataLength = ciphertext.length - MAC_BYTES;
        byte[] expectedMac = new byte[MAC_BYTES];
        System.arraycopy(ciphertext, 0, expectedMac, 0, MAC_BYTES);
        byte[] ciphertextData = new byte[dataLength];
        System.arraycopy(ciphertext, MAC_BYTES, ciphertextData, 0, dataLength);

        byte[] stream = xsalsa20Stream(key, nonce, Math.addExact(ZERO_BLOCK_BYTES, dataLength));
        byte[] polyKey = new byte[ZERO_BLOCK_BYTES];
        System.arraycopy(stream, 0, polyKey, 0, ZERO_BLOCK_BYTES);
        byte[] actualMac = poly1305(ciphertextData, polyKey);
        if (!MessageDigest.isEqual(expectedMac, actualMac)) {
            throw new CryptoException("crypto_secretbox_open_easy failed: invalid MAC, key or nonce");
        }

        byte[] plaintext = new byte[dataLength];
        for (int i = 0; i < dataLength; i++) {
            plaintext[i] = (byte) (ciphertextData[i] ^ stream[ZERO_BLOCK_BYTES + i]);
        }
        return plaintext;
    }

    /** Generates a fresh Curve25519 key pair using the JVM's secure random source. */
    public BoxKeyPair generateBoxKeyPair() {
        byte[] privateKey = new byte[PRIVATE_KEY_BYTES];
        RANDOM.nextBytes(privateKey);
        byte[] publicKey = scalarMultBase(privateKey);
        return new BoxKeyPair(publicKey, privateKey);
    }

    /** Computes the Curve25519 public key for the given private key. */
    public byte[] scalarMultBase(byte[] privateKey) {
        requireLength(privateKey, PRIVATE_KEY_BYTES, "privateKey");
        byte[] publicKey = new byte[PUBLIC_KEY_BYTES];
        X25519.scalarMultBase(privateKey, 0, publicKey, 0);
        return publicKey;
    }

    private static byte[] boxSharedKey(byte[] privateKey, byte[] publicKey) {
        byte[] shared = new byte[PUBLIC_KEY_BYTES];
        if (!X25519.calculateAgreement(privateKey, 0, publicKey, 0, shared, 0)) {
            throw new CryptoException("crypto_box_beforenm failed: invalid Curve25519 public key");
        }
        return hsalsa20(shared, new byte[16]);
    }

    private static byte[] xsalsa20Stream(byte[] key, byte[] nonce, int length) {
        byte[] nonceHead = new byte[16];
        byte[] nonceTail = new byte[8];
        System.arraycopy(nonce, 0, nonceHead, 0, 16);
        System.arraycopy(nonce, 16, nonceTail, 0, 8);
        byte[] subkey = hsalsa20(key, nonceHead);

        Salsa20Engine salsa = new Salsa20Engine();
        salsa.init(true, new ParametersWithIV(new KeyParameter(subkey), nonceTail));
        byte[] output = new byte[length];
        byte[] zeros = new byte[length];
        salsa.processBytes(zeros, 0, length, output, 0);
        return output;
    }

    private static byte[] poly1305(byte[] data, byte[] key) {
        Poly1305 mac = new Poly1305();
        mac.init(new KeyParameter(key));
        mac.update(data, 0, data.length);
        byte[] tag = new byte[MAC_BYTES];
        mac.doFinal(tag, 0);
        return tag;
    }

    /** HSalsa20: Salsa20 core without final feed-forward, returning 8 diagonal words. */
    private static byte[] hsalsa20(byte[] key, byte[] input16) {
        int[] x = new int[16];
        x[0] = 0x61707865;
        x[5] = 0x3320646e;
        x[10] = 0x79622d32;
        x[15] = 0x6b206574;
        for (int i = 0; i < 4; i++) {
            x[1 + i] = leInt(key, i * 4);
            x[11 + i] = leInt(key, 16 + i * 4);
            x[6 + i] = leInt(input16, i * 4);
        }

        for (int round = 0; round < 10; round++) {
            // Column rounds.
            x[4] ^= rotl(x[0] + x[12], 7);
            x[8] ^= rotl(x[4] + x[0], 9);
            x[12] ^= rotl(x[8] + x[4], 13);
            x[0] ^= rotl(x[12] + x[8], 18);

            x[9] ^= rotl(x[5] + x[1], 7);
            x[13] ^= rotl(x[9] + x[5], 9);
            x[1] ^= rotl(x[13] + x[9], 13);
            x[5] ^= rotl(x[1] + x[13], 18);

            x[14] ^= rotl(x[10] + x[6], 7);
            x[2] ^= rotl(x[14] + x[10], 9);
            x[6] ^= rotl(x[2] + x[14], 13);
            x[10] ^= rotl(x[6] + x[2], 18);

            x[3] ^= rotl(x[15] + x[11], 7);
            x[7] ^= rotl(x[3] + x[15], 9);
            x[11] ^= rotl(x[7] + x[3], 13);
            x[15] ^= rotl(x[11] + x[7], 18);

            // Row rounds.
            x[1] ^= rotl(x[0] + x[3], 7);
            x[2] ^= rotl(x[1] + x[0], 9);
            x[3] ^= rotl(x[2] + x[1], 13);
            x[0] ^= rotl(x[3] + x[2], 18);

            x[6] ^= rotl(x[5] + x[4], 7);
            x[7] ^= rotl(x[6] + x[5], 9);
            x[4] ^= rotl(x[7] + x[6], 13);
            x[5] ^= rotl(x[4] + x[7], 18);

            x[11] ^= rotl(x[10] + x[9], 7);
            x[8] ^= rotl(x[11] + x[10], 9);
            x[9] ^= rotl(x[8] + x[11], 13);
            x[10] ^= rotl(x[9] + x[8], 18);

            x[12] ^= rotl(x[15] + x[14], 7);
            x[13] ^= rotl(x[12] + x[15], 9);
            x[14] ^= rotl(x[13] + x[12], 13);
            x[15] ^= rotl(x[14] + x[13], 18);
        }

        int[] words = {
                x[0], x[5], x[10], x[15],
                x[6], x[7], x[8], x[9]
        };
        byte[] output = new byte[32];
        for (int i = 0; i < words.length; i++) {
            putLeInt(output, i * 4, words[i]);
        }
        return output;
    }

    private static int leInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF)
                | ((bytes[offset + 1] & 0xFF) << 8)
                | ((bytes[offset + 2] & 0xFF) << 16)
                | ((bytes[offset + 3] & 0xFF) << 24);
    }

    private static void putLeInt(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >>> 8);
        bytes[offset + 2] = (byte) (value >>> 16);
        bytes[offset + 3] = (byte) (value >>> 24);
    }

    private static int rotl(int value, int bits) {
        return (value << bits) | (value >>> (32 - bits));
    }

    private static void requireLength(byte[] value, int expected, String name) {
        Objects.requireNonNull(value, name);
        if (value.length != expected) {
            throw new IllegalArgumentException(name + " must be " + expected + " bytes, got " + value.length);
        }
    }

    private static void requireMinLength(byte[] value, int min, String name) {
        if (value.length < min) {
            throw new CryptoException(name + " is too short: " + value.length + " bytes, expected at least " + min);
        }
    }

    /** Immutable Curve25519 key pair used by tests and future client-simulation code. */
    public record BoxKeyPair(byte[] publicKey, byte[] privateKey) {

        public BoxKeyPair {
            Objects.requireNonNull(publicKey, "publicKey");
            Objects.requireNonNull(privateKey, "privateKey");
            publicKey = publicKey.clone();
            privateKey = privateKey.clone();
        }

        @Override
        public byte[] publicKey() {
            return publicKey.clone();
        }

        @Override
        public byte[] privateKey() {
            return privateKey.clone();
        }
    }
}
