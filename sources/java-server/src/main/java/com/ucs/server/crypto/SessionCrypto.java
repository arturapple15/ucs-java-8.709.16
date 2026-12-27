package com.ucs.server.crypto;

import java.util.Arrays;
import java.util.Objects;

/**
 * Per-connection cryptographic state, ported from C# {@code Packets/Crypto.cs},
 * {@code Packets/Message.cs} and the login encryption logic.
 *
 * <p>Lifecycle:</p>
 * <ol>
 *   <li>{@link #beginSession()}: DISCONNECTED -> SESSION (10100 constructor in C#).</li>
 *   <li>{@link #completeHandshake()}: SESSION -> SESSION_OK (20100 constructor in C#).</li>
 *   <li>{@link #decryptLogin(byte[])}: SESSION_OK -> LOGIN; derives RNonce and extracts SNonce/clientPub.</li>
 *   <li>{@link #encryptLoginOk(byte[])}: LOGIN -> LOGGED; {@link #encryptLoginFailed(byte[])} keeps LOGIN.</li>
 *   <li>{@link #encryptSession(byte[])} / {@link #decryptSession(byte[])}: require LOGGED.</li>
 * </ol>
 *
 * <p><b>LoginOk/LoginFailed format (C# parity):</b> the public-box nonce is
 * {@code blake2b24(SNonce || clientPub || serverPub)}, while the encrypted plaintext starts with
 * {@code RNonce (24) || clientPub (32) || data}. RNonce is the value derived in
 * {@link #decryptLogin(byte[])}; clientPub doubles as the post-login secretbox key.</p>
 *
 * <p><b>Session format:</b> before each outgoing packet RNonce is incremented by 2 (little-endian)
 * and the data is sealed with {@code crypto_secretbox} using clientPub as the symmetric key.
 * Before each incoming packet SNonce is incremented by 2 and the payload is opened the same way.
 * Both directions use separate nonce counters.</p>
 */
public final class SessionCrypto {

    /** Number of leading plaintext bytes skipped by LoginMessage: 24 ignored bytes + 24-byte SNonce. */
    public static final int LOGIN_PREFIX_BYTES = 48;
    private static final int S_NONCE_OFFSET = 24;
    private static final int MIN_LOGIN_PAYLOAD_BYTES =
            SodiumCrypto.PUBLIC_KEY_BYTES + SodiumCrypto.MAC_BYTES + LOGIN_PREFIX_BYTES;

    private final SodiumCrypto crypto;
    private final byte[] serverPrivateKey;
    private final byte[] serverPublicKey;

    private SessionState state = SessionState.DISCONNECTED;
    private byte[] clientPublicKey = new byte[SodiumCrypto.PUBLIC_KEY_BYTES];
    private byte[] sNonce = new byte[SodiumCrypto.NONCE_BYTES];
    private byte[] rNonce = new byte[SodiumCrypto.NONCE_BYTES];

    public SessionCrypto() {
        this(SodiumCrypto.getInstance());
    }

    public SessionCrypto(SodiumCrypto crypto) {
        this.crypto = Objects.requireNonNull(crypto, "crypto");
        this.serverPrivateKey = ServerKeys.privateKey();
        this.serverPublicKey = ServerKeys.publicKey();
    }

    public SessionState state() {
        return state;
    }

    /** Marks the connection as having received 10100 (C# State.SESSION). */
    public void beginSession() {
        requireState(SessionState.DISCONNECTED);
        state = SessionState.SESSION;
    }

    /** Marks the handshake as answered with 20100 (C# State.SESSION_OK). */
    public void completeHandshake() {
        requireState(SessionState.SESSION);
        state = SessionState.SESSION_OK;
    }

    /**
     * Decrypts the payload of 10101 LoginMessage and enters {@link SessionState#LOGIN}.
     *
     * <p>Layout of the incoming payload:</p>
     * <pre>
     *   clientPub       32 bytes
     *   crypto_box      remaining bytes (16-byte MAC + ciphertext)
     * </pre>
     * <p>The box nonce is {@code blake2b24(clientPub || serverPub)} and is stored as RNonce.
     * The decrypted plaintext is split as follows:</p>
     * <pre>
     *   bytes 0..23    ignored (not interpreted by C#)
     *   bytes 24..47   SNonce
     *   bytes 48..     login payload
     * </pre>
     *
     * @throws IllegalStateException if the session is not in {@link SessionState#SESSION_OK}
     * @throws CryptoException       if the payload is too short or the MAC does not verify
     */
    public DecryptedLogin decryptLogin(byte[] payload) {
        requireState(SessionState.SESSION_OK);
        Objects.requireNonNull(payload, "payload");
        if (payload.length < MIN_LOGIN_PAYLOAD_BYTES) {
            throw new CryptoException("Login payload is too short: " + payload.length
                    + " bytes, expected at least " + MIN_LOGIN_PAYLOAD_BYTES);
        }

        byte[] candidateClientPub = Arrays.copyOfRange(payload, 0, SodiumCrypto.PUBLIC_KEY_BYTES);
        byte[] candidateRNonce = crypto.blake2b24(concat(candidateClientPub, serverPublicKey));
        byte[] boxCiphertext = Arrays.copyOfRange(payload, SodiumCrypto.PUBLIC_KEY_BYTES, payload.length);

        // Sender = client (candidateClientPub), receiver = server (serverPrivateKey).
        byte[] plaintext = crypto.boxDecrypt(boxCiphertext, candidateRNonce, candidateClientPub, serverPrivateKey);
        if (plaintext.length < LOGIN_PREFIX_BYTES) {
            throw new CryptoException("Decrypted login payload is too short: " + plaintext.length
                    + " bytes, expected at least " + LOGIN_PREFIX_BYTES);
        }

        byte[] candidateSNonce = Arrays.copyOfRange(plaintext, S_NONCE_OFFSET, LOGIN_PREFIX_BYTES);
        byte[] loginPayload = Arrays.copyOfRange(plaintext, LOGIN_PREFIX_BYTES, plaintext.length);

        // Commit keys only after all checks succeeded.
        this.clientPublicKey = candidateClientPub;
        this.rNonce = candidateRNonce;
        this.sNonce = candidateSNonce;
        this.state = SessionState.LOGIN;

        return new DecryptedLogin(candidateClientPub, candidateSNonce, candidateRNonce, loginPayload);
    }

    /**
     * Encrypts the payload of 20104 LoginOkMessage and transitions LOGIN -> LOGGED.
     *
     * @param data encoded LoginOk body (after Encode(), before encryption)
     * @throws IllegalStateException if the session is not in {@link SessionState#LOGIN}
     */
    public byte[] encryptLoginOk(byte[] data) {
        requireState(SessionState.LOGIN);
        byte[] encrypted = encryptLoginPayload(data);
        state = SessionState.LOGGED;
        return encrypted;
    }

    /**
     * Encrypts the payload of 20103 LoginFailedMessage using the same public-box scheme as LoginOk.
     * C# {@code LoginFailedMessage.Encrypt} runs for every state {@code >= State.LOGIN}, so both
     * LOGIN (normal login failure) and LOGGED (for example /reset reconnection) are supported.
     * The session state is not changed.
     *
     * @throws IllegalStateException if the session is not in {@link SessionState#LOGIN}
     *                               or {@link SessionState#LOGGED}
     */
    public byte[] encryptLoginFailed(byte[] data) {
        if (state != SessionState.LOGIN && state != SessionState.LOGGED) {
            throw new IllegalStateException("Expected session state LOGIN or LOGGED but was " + state);
        }
        return encryptLoginPayload(data);
    }

    /**
     * Encrypts one post-login packet: increments RNonce by 2 in little-endian order,
     * then seals {@code data} with {@code crypto_secretbox} keyed by clientPub.
     *
     * @throws IllegalStateException if the session is not {@link SessionState#LOGGED}
     */
    public byte[] encryptSession(byte[] data) {
        requireState(SessionState.LOGGED);
        Objects.requireNonNull(data, "data");
        Nonces.incrementByTwo(rNonce);
        return crypto.secretBoxEncrypt(data, rNonce, clientPublicKey);
    }

    /**
     * Decrypts one post-login packet: increments SNonce by 2 in little-endian order,
     * then opens {@code payload} with {@code crypto_secretbox} keyed by clientPub.
     *
     * <p>As in C#, the nonce is incremented before authentication. If the MAC is invalid,
     * {@link CryptoException} is thrown and the incremented nonce is not rolled back
     * (the connection is expected to be terminated after such an error).</p>
     *
     * @throws IllegalStateException if the session is not {@link SessionState#LOGGED}
     * @throws CryptoException       if the payload is too short or the MAC does not verify
     */
    public byte[] decryptSession(byte[] payload) {
        requireState(SessionState.LOGGED);
        Objects.requireNonNull(payload, "payload");
        Nonces.incrementByTwo(sNonce);
        return crypto.secretBoxDecrypt(payload, sNonce, clientPublicKey);
    }

    /**
     * Consumes the nonce for one post-login incoming frame whose message id is not handled.
     *
     * <p>C# {@code Device.Process} calls {@code this.Keys.SNonce.Increment()} for every unknown
     * message id after login, and {@code Message.Decrypt()} increments SNonce before opening any
     * handled message. The client encrypts every post-login frame with SNonce + 2 regardless of
     * whether the server knows the message id, so skipping this increment would desynchronize all
     * following frames (the next one fails with invalid MAC/key/nonce).</p>
     *
     * @throws IllegalStateException if the session is not in {@link SessionState#LOGGED}
     */
    public void skipIncomingSessionPacket() {
        requireState(SessionState.LOGGED);
        Nonces.incrementByTwo(sNonce);
    }

    /** Returns a copy of the current client public key (all zeros before login). */
    public byte[] clientPublicKey() {
        return clientPublicKey.clone();
    }

    /** Returns a copy of the current SNonce (incremented before each incoming logged packet). */
    public byte[] sNonce() {
        return sNonce.clone();
    }

    /** Returns a copy of the current RNonce (incremented before each outgoing logged packet). */
    public byte[] rNonce() {
        return rNonce.clone();
    }

    private byte[] encryptLoginPayload(byte[] data) {
        Objects.requireNonNull(data, "data");

        byte[] loginNonce = crypto.blake2b24(concat(sNonce, clientPublicKey, serverPublicKey));
        byte[] plaintext = concat(rNonce, clientPublicKey, data);

        // Sender = server (serverPrivateKey), receiver = client (clientPublicKey).
        return crypto.boxEncrypt(plaintext, loginNonce, clientPublicKey, serverPrivateKey);
    }

    private void requireState(SessionState expected) {
        if (state != expected) {
            throw new IllegalStateException("Expected session state " + expected + " but was " + state);
        }
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length = Math.addExact(length, part.length);
        }
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }
}
