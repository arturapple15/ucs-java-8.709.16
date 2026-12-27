package com.ucs.server.crypto;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NoncesTest {

    @Test
    void incrementsZeroNonceByTwoLittleEndian() {
        byte[] nonce = new byte[24];

        Nonces.incrementByTwo(nonce);
        assertNonceEquals(2, 0, nonce);

        Nonces.incrementByTwo(nonce);
        assertNonceEquals(4, 0, nonce);

        Nonces.incrementByTwo(nonce);
        assertNonceEquals(6, 0, nonce);
    }

    @Test
    void carriesThrough0xFFBytes() {
        byte[] nonce = new byte[24];
        nonce[0] = (byte) 0xFE;
        nonce[1] = (byte) 0xFF;
        nonce[2] = (byte) 0xFF;
        nonce[3] = 0x00;
        nonce[23] = 0x7A;

        Nonces.incrementByTwo(nonce);

        byte[] expected = new byte[24];
        expected[3] = 0x01;
        expected[23] = 0x7A;
        assertArrayEquals(expected, nonce);
    }

    @Test
    void carriesThroughTwoConsecutive0xFFBytes() {
        // 0x0000FFFF + 2 = 0x00010001 -> little-endian [01, 00, 01, 00...]
        byte[] nonce = new byte[24];
        nonce[0] = (byte) 0xFF;
        nonce[1] = (byte) 0xFF;

        Nonces.incrementByTwo(nonce);

        byte[] expected = new byte[24];
        expected[0] = 0x01;
        expected[2] = 0x01;
        assertArrayEquals(expected, nonce);
    }

    @Test
    void wrapsModulo2Pow192WhenAllBytesAreFF() {
        byte[] nonce = new byte[24];
        Arrays.fill(nonce, (byte) 0xFF);

        Nonces.incrementByTwo(nonce);

        byte[] expected = new byte[24];
        expected[0] = 0x01;
        assertArrayEquals(expected, nonce);
    }

    @Test
    void matchesTwoSingleIncrementsAcrossBoundaries() {
        byte[] byTwo = new byte[24];
        byte[] byOneTwice = new byte[24];
        byTwo[0] = (byte) 0xFD;
        byOneTwice[0] = (byte) 0xFD;

        for (int step = 0; step < 600; step++) {
            Nonces.incrementByTwo(byTwo);
            Nonces.incrementLittleEndian(byOneTwice, 1);
            Nonces.incrementLittleEndian(byOneTwice, 1);
            assertArrayEquals(byOneTwice, byTwo, "mismatch at step " + step);
        }
    }

    @Test
    void supportsArbitraryNonNegativeAmountAndRejectsInvalidInput() {
        byte[] nonce = new byte[24];
        Nonces.incrementLittleEndian(nonce, 0x100);
        assertEquals(0x00, nonce[0] & 0xFF);
        assertEquals(0x01, nonce[1] & 0xFF);
        for (int i = 2; i < nonce.length; i++) {
            assertEquals(0, nonce[i]);
        }

        assertThrows(IllegalArgumentException.class, () -> Nonces.incrementLittleEndian(new byte[24], -1));
        assertThrows(IllegalArgumentException.class, () -> Nonces.incrementByTwo(new byte[0]));
        assertThrows(NullPointerException.class, () -> Nonces.incrementByTwo(null));
    }

    private static void assertNonceEquals(int expectedLowByte, int expectedSecondByte, byte[] nonce) {
        assertEquals(expectedLowByte, nonce[0] & 0xFF);
        assertEquals(expectedSecondByte, nonce[1] & 0xFF);
        for (int i = 2; i < nonce.length; i++) {
            assertEquals(0, nonce[i], "nonce byte " + i + " must stay zero");
        }
    }
}
