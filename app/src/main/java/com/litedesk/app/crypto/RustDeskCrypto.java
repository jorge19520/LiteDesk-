package com.litedesk.app.crypto;

import com.iwebpp.crypto.TweetNaclFast;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Pure Java RustDesk cryptographic primitives (API 19+ compatible):
 *  - Password hash: SHA256(SHA256(password || salt) || challenge)
 *  - Ed25519 signature verification (SignedId / IdPk)
 *  - NaCl crypto_box key exchange (X25519 + XSalsa20-Poly1305)
 *  - NaCl crypto_secretbox framed stream encryption (kx_version 0 and 1 split keys)
 */
public final class RustDeskCrypto {

    public static final int KX_VERSION_LATEST = 1;
    private static final byte[] KX_SPLIT_CONTEXT = "rdkx-spl".getBytes(StandardCharsets.US_ASCII);
    private static final byte KX_SPLIT_INITIATOR = 1;
    private static final byte KX_SPLIT_RESPONDER = 2;

    private static final SecureRandom RNG = new SecureRandom();

    private RustDeskCrypto() {
    }

    public static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] p : parts) {
                if (p != null && p.length > 0) {
                    md.update(p);
                }
            }
            return md.digest();
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    /**
     * Computes RustDesk LoginRequest password bytes matching src/client.rs handle_hash:
     *   h1 = SHA256(password_utf8 || salt_utf8)
     *   out = SHA256(h1 || challenge_utf8)
     */
    public static byte[] hashPassword(String plainPassword, String salt, String challenge) {
        if (plainPassword == null || plainPassword.isEmpty()) {
            return new byte[0];
        }
        byte[] pwBytes = plainPassword.getBytes(StandardCharsets.UTF_8);
        byte[] saltBytes = (salt == null ? "" : salt).getBytes(StandardCharsets.UTF_8);
        byte[] chalBytes = (challenge == null ? "" : challenge).getBytes(StandardCharsets.UTF_8);
        byte[] h1 = sha256(pwBytes, saltBytes);
        return sha256(h1, chalBytes);
    }

    /**
     * Verifies a libsodium/Ed25519 combined signed message (64-byte sig || payload).
     * Returns the inner payload if valid, or null if verification fails.
     */
    public static byte[] verifySigned(byte[] signedMsg, byte[] ed25519PubKey) {
        if (signedMsg == null || ed25519PubKey == null || ed25519PubKey.length != 32) {
            return null;
        }
        TweetNaclFast.Signature sig = new TweetNaclFast.Signature(ed25519PubKey, null);
        return sig.open(signedMsg);
    }

    public static final class KeyExchangeResult {
        public final byte[] ourPublicKey;
        public final byte[] sealedSymmetricKey;
        public final byte[] symmetricKey;

        public KeyExchangeResult(byte[] ourPublicKey, byte[] sealedSymmetricKey, byte[] symmetricKey) {
            this.ourPublicKey = ourPublicKey;
            this.sealedSymmetricKey = sealedSymmetricKey;
            this.symmetricKey = symmetricKey;
        }
    }

    /**
     * Matches src/common.rs create_symmetric_key_msg(their_pk_b).
     */
    public static KeyExchangeResult createSymmetricKeyMsg(byte[] theirBoxPublicKey) {
        if (theirBoxPublicKey == null || theirBoxPublicKey.length != 32) {
            throw new IllegalArgumentException("Expected 32-byte X25519 public key");
        }
        TweetNaclFast.Box.KeyPair kp = TweetNaclFast.Box.keyPair();
        byte[] symKey = new byte[32];
        RNG.nextBytes(symKey);
        byte[] zeroNonce = new byte[24];
        TweetNaclFast.Box box = new TweetNaclFast.Box(theirBoxPublicKey, kp.getSecretKey());
        byte[] sealed = box.box(symKey, zeroNonce);
        return new KeyExchangeResult(kp.getPublicKey(), sealed, symKey);
    }

    public static int negotiateKxVersion(int advertised) {
        return Math.min(Math.max(advertised, 0), KX_VERSION_LATEST);
    }

    public static final class KxTranscript {
        public final byte[] initiatorPk;
        public final byte[] responderPk;
        public final int advertised;
        public final int picked;

        public KxTranscript(byte[] initiatorPk, byte[] responderPk, int advertised, int picked) {
            this.initiatorPk = initiatorPk;
            this.responderPk = responderPk;
            this.advertised = advertised;
            this.picked = picked;
        }
    }

    /**
     * Matches hbb_common/src/tcp.rs Encrypt (both kx_version=0 and kx_version=1).
     */
    public static final class StreamCipher {
        private final TweetNaclFast.SecretBox sendBox;
        private final TweetNaclFast.SecretBox recvBox;
        private long sendSeq = 0;
        private long recvSeq = 0;

        public StreamCipher(byte[] key) {
            this.sendBox = new TweetNaclFast.SecretBox(Arrays.copyOf(key, 32));
            this.recvBox = new TweetNaclFast.SecretBox(Arrays.copyOf(key, 32));
        }

        public static StreamCipher createNegotiated(byte[] baseKey, boolean isInitiator, KxTranscript t) {
            if (t == null || t.picked == 0) {
                return new StreamCipher(baseKey);
            }
            byte[] initKey = deriveSubkey(baseKey, KX_SPLIT_INITIATOR, t);
            byte[] respKey = deriveSubkey(baseKey, KX_SPLIT_RESPONDER, t);
            return isInitiator
                    ? new StreamCipher(initKey, respKey)
                    : new StreamCipher(respKey, initKey);
        }

        private StreamCipher(byte[] sendKey, byte[] recvKey) {
            this.sendBox = new TweetNaclFast.SecretBox(sendKey);
            this.recvBox = new TweetNaclFast.SecretBox(recvKey);
        }

        private static byte[] deriveSubkey(byte[] key, byte direction, KxTranscript t) {
            if (t.initiatorPk == null || t.initiatorPk.length != 32
                    || t.responderPk == null || t.responderPk.length != 32) {
                throw new IllegalArgumentException("Invalid transcript key length");
            }
            Blake2b b2 = new Blake2b(32, key);
            b2.update(KX_SPLIT_CONTEXT);
            b2.update(new byte[]{direction});
            b2.update(intToLE(t.advertised));
            b2.update(intToLE(t.picked));
            b2.update(t.initiatorPk);
            b2.update(t.responderPk);
            return b2.digest();
        }

        public synchronized byte[] encrypt(byte[] plaintext) {
            sendSeq++;
            byte[] nonce = seqToNonce(sendSeq);
            return sendBox.box(plaintext, nonce);
        }

        public synchronized byte[] decrypt(byte[] ciphertext) throws SecurityException {
            if (ciphertext.length <= 1) {
                return ciphertext;
            }
            recvSeq++;
            byte[] nonce = seqToNonce(recvSeq);
            byte[] plain = recvBox.open(ciphertext, nonce);
            if (plain == null) {
                throw new SecurityException("Decryption failed at seq " + recvSeq);
            }
            return plain;
        }

        private static byte[] seqToNonce(long seq) {
            byte[] nonce = new byte[24];
            for (int i = 0; i < 8; i++) {
                nonce[i] = (byte) ((seq >>> (8 * i)) & 0xFFL);
            }
            return nonce;
        }

        private static byte[] intToLE(int v) {
            return new byte[]{
                    (byte) (v & 0xFF),
                    (byte) ((v >>> 8) & 0xFF),
                    (byte) ((v >>> 16) & 0xFF),
                    (byte) ((v >>> 24) & 0xFF)
            };
        }
    }
}
