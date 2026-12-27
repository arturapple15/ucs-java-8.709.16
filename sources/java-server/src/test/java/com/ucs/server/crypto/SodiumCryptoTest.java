package com.ucs.server.crypto;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SodiumCryptoTest {

    private final SodiumCrypto crypto = SodiumCrypto.getInstance();

    @Test
    void nativeLibsodiumLoadsAndBlake2bMatchesKnownVectors() {
        // Vectors independently computed with Python hashlib.blake2b(digest_size=24).
        assertHex("56a17e38cc371a46b12c32f18e0c61de2a84e9c2555b114e",
                crypto.blake2b24("abc".getBytes(StandardCharsets.UTF_8)));
        assertHex("ab3b5331a7135ed50d0f182d026e60abdb3646fd51bcf8a3",
                crypto.blake2b24(new byte[0]));

        byte[] clientPublic = new byte[32];
        for (int i = 0; i < clientPublic.length; i++) {
            clientPublic[i] = (byte) i;
        }
        byte[] input = concat(clientPublic, ServerKeys.publicKey());
        assertHex("0ac244a1a9c4512f9e80c3ca23636c9ff6f3d90b6a637840", crypto.blake2b24(input));
    }

    @Test
    void serverKeysMatchCSharpSourceAndFormValidCurve25519Pair() {
        assertHex("1891D401FADB51D25D3A9174D472A9F691A45B974285D47729C45C6538070D85",
                ServerKeys.privateKey());
        assertHex("72F1A4A4C48E44DA0C42310F800E96624E6DC6A641A9D41C3B5039D8DFADC27E",
                ServerKeys.publicKey());

        byte[] nonceKey = ServerKeys.nonceKey();
        assertEquals(24, nonceKey.length);
        assertArrayEquals(new byte[24], nonceKey);

        // PublicKey in Key.cs is the X25519 public key for PrivateKey.
        assertArrayEquals(ServerKeys.publicKey(), crypto.scalarMultBase(ServerKeys.privateKey()));

        // Returned arrays are defensive copies.
        byte[] pub = ServerKeys.publicKey();
        pub[0] ^= 0x7F;
        assertArrayEquals(ServerKeys.publicKey(), crypto.scalarMultBase(ServerKeys.privateKey()));
    }

    @Test
    void boxEncryptDecryptRoundTripAndTamperRejection() {
        SodiumCrypto.BoxKeyPair alice = crypto.generateBoxKeyPair();
        SodiumCrypto.BoxKeyPair bob = crypto.generateBoxKeyPair();
        byte[] nonce = sequence(24, 1);
        byte[] plaintext = "Curve25519 + XSalsa20-Poly1305".getBytes(StandardCharsets.UTF_8);

        byte[] ciphertext = crypto.boxEncrypt(plaintext, nonce, bob.publicKey(), alice.privateKey());
        assertEquals(plaintext.length + SodiumCrypto.MAC_BYTES, ciphertext.length);
        assertFalse(Arrays.equals(plaintext, ciphertext));

        byte[] opened = crypto.boxDecrypt(ciphertext, nonce, alice.publicKey(), bob.privateKey());
        assertArrayEquals(plaintext, opened);

        byte[] tamperedMac = ciphertext.clone();
        tamperedMac[0] ^= 0x01;
        assertThrows(CryptoException.class,
                () -> crypto.boxDecrypt(tamperedMac, nonce, alice.publicKey(), bob.privateKey()));

        byte[] tamperedCiphertext = ciphertext.clone();
        tamperedCiphertext[tamperedCiphertext.length - 1] ^= 0x01;
        assertThrows(CryptoException.class,
                () -> crypto.boxDecrypt(tamperedCiphertext, nonce, alice.publicKey(), bob.privateKey()));

        byte[] wrongNonce = nonce.clone();
        wrongNonce[0] ^= 0x01;
        assertThrows(CryptoException.class,
                () -> crypto.boxDecrypt(ciphertext, wrongNonce, alice.publicKey(), bob.privateKey()));

        byte[] tooShort = new byte[SodiumCrypto.MAC_BYTES - 1];
        assertThrows(CryptoException.class,
                () -> crypto.boxDecrypt(tooShort, nonce, alice.publicKey(), bob.privateKey()));
    }

    @Test
    void secretBoxEncryptDecryptRoundTripAndTamperRejection() {
        byte[] key = sequence(32, 3);
        byte[] nonce = sequence(24, 5);
        byte[] plaintext = "XSalsa20-Poly1305 session packet".getBytes(StandardCharsets.UTF_8);

        byte[] ciphertext = crypto.secretBoxEncrypt(plaintext, nonce, key);
        assertEquals(plaintext.length + SodiumCrypto.MAC_BYTES, ciphertext.length);
        assertArrayEquals(plaintext, crypto.secretBoxDecrypt(ciphertext, nonce, key));

        byte[] tampered = ciphertext.clone();
        tampered[0] ^= 0x80;
        assertThrows(CryptoException.class, () -> crypto.secretBoxDecrypt(tampered, nonce, key));

        byte[] shortCiphertext = new byte[SodiumCrypto.MAC_BYTES - 1];
        assertThrows(CryptoException.class, () -> crypto.secretBoxDecrypt(shortCiphertext, nonce, key));
    }

    @Test
    void validatesKeyAndNonceLengths() {
        byte[] nonce = new byte[24];
        byte[] key = new byte[32];
        byte[] plaintext = {1, 2, 3};
        byte[] ciphertext = new byte[19];

        assertThrows(IllegalArgumentException.class,
                () -> crypto.boxEncrypt(plaintext, new byte[23], key, key));
        assertThrows(IllegalArgumentException.class,
                () -> crypto.boxEncrypt(plaintext, nonce, new byte[31], key));
        assertThrows(IllegalArgumentException.class,
                () -> crypto.boxEncrypt(plaintext, nonce, key, new byte[33]));
        assertThrows(IllegalArgumentException.class,
                () -> crypto.secretBoxEncrypt(plaintext, new byte[25], key));
        assertThrows(IllegalArgumentException.class,
                () -> crypto.secretBoxEncrypt(plaintext, nonce, new byte[16]));
        assertThrows(CryptoException.class,
                () -> crypto.secretBoxDecrypt(ciphertext, nonce, new byte[32]));
        assertThrows(IllegalArgumentException.class,
                () -> crypto.scalarMultBase(new byte[31]));
    }

    private static void assertHex(String expectedHex, byte[] actual) {
        assertEquals(expectedHex.toLowerCase(), HexFormat.of().formatHex(actual));
    }

    private static byte[] sequence(int length, int start) {
        byte[] result = new byte[length];
        for (int i = 0; i < length; i++) {
            result[i] = (byte) (start + i);
        }
        return result;
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] result = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }
}
