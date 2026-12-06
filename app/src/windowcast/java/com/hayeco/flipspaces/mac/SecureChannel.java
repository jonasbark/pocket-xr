package com.hayeco.flipspaces.mac;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pairing and encryption with the Mac agent (WindowCast's PROTOCOL.md, "Pairing and encryption"; the agent's Auth.swift).
 * The phone and the agent swap fresh P-256 keys and sign what was said with their lasting identity keys (the phone's
 * stays in the Android Keystore). The first time, both show the same six digits and someone at the Mac clicks Allow;
 * the phone committed to its random number before it saw the Mac's, so a stranger in between can't make the codes
 * agree. After that every message, and every UDP video packet, is AES-GCM sealed.
 */
final class SecureChannel {
    static final int AUTH_START = 0x20, AUTH_PROOF = 0x21, AUTH_REPLY = 0xA0, AUTH_OK = 0xA1, AUTH_DENIED = 0xA2;
    static final int VERSION = 1;
    private static final String IDENTITY_ALIAS = "windowcast-identity";
    private static final SecureRandom RANDOM = new SecureRandom();

    private SecureChannel() { }

    // ---- keys ----

    /** The phone's lasting identity key, made once in the Android Keystore (never leaves it). */
    static KeyPair identity() throws GeneralSecurityException {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(IDENTITY_ALIAS)) {
                KeyStore.PrivateKeyEntry e = (KeyStore.PrivateKeyEntry) ks.getEntry(IDENTITY_ALIAS, null);
                return new KeyPair(e.getCertificate().getPublicKey(), e.getPrivateKey());
            }
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(IDENTITY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build());
            return g.generateKeyPair();
        } catch (java.io.IOException e) {
            throw new GeneralSecurityException(e);
        }
    }

    /** 0x04 | x | y, as CryptoKit's x963Representation. */
    static byte[] x963(PublicKey key) {
        ECPoint w = ((ECPublicKey) key).getW();
        byte[] out = new byte[65];
        out[0] = 4;
        put32(w.getAffineX(), out, 1);
        put32(w.getAffineY(), out, 33);
        return out;
    }

    private static void put32(BigInteger v, byte[] out, int off) {
        byte[] b = v.toByteArray();
        int n = Math.min(b.length, 32);
        System.arraycopy(b, b.length - n, out, off + 32 - n, n);
    }

    private static PublicKey fromX963(byte[] b, ECParameterSpec params) throws GeneralSecurityException {
        if (b.length != 65 || b[0] != 4) throw new GeneralSecurityException("not an uncompressed P-256 key");
        ECPoint w = new ECPoint(new BigInteger(1, Arrays.copyOfRange(b, 1, 33)), new BigInteger(1, Arrays.copyOfRange(b, 33, 65)));
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, params));
    }

    static byte[] sha256(byte[]... parts) throws GeneralSecurityException {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        for (byte[] p : parts) d.update(p);
        return d.digest();
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }

    /** HKDF-SHA256 (RFC 5869) for one 32-byte key, as CryptoKit's hkdfDerivedSymmetricKey. */
    private static byte[] hkdf(byte[] ikm, byte[] salt, String info) throws GeneralSecurityException {
        byte[] prk = hmac(salt, ikm);
        byte[] i = info.getBytes(StandardCharsets.UTF_8);
        byte[] t = Arrays.copyOf(i, i.length + 1);
        t[i.length] = 1;
        return hmac(prk, t);
    }

    // ---- the handshake (the phone's side) ----

    /** One connection's handshake: [start], then [reply] with the agent's answer, [proof], and [finish] with AUTH_OK. */
    static final class Pairing {
        private final KeyPair identity;
        private final KeyPair ephemeral;
        private final byte[] ephPub, idPub, nonce = new byte[16], commit;
        private final byte[] name;
        /** 1: the phone doesn't know this Mac yet, so the Mac asks for Allow and the code is compared, whatever it knows. */
        private final byte flags;
        private byte[] macEph, macId, macNonce;
        /** From the reply: false if the Mac knows this phone, true if someone has to click Allow on it. */
        boolean needsApproval;

        Pairing(String phoneName, boolean macKnown) throws GeneralSecurityException {
            flags = (byte) (macKnown ? 0 : 1);
            identity = identity();
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            ephemeral = g.generateKeyPair();
            ephPub = x963(ephemeral.getPublic());
            idPub = x963(identity.getPublic());
            RANDOM.nextBytes(nonce);
            commit = sha256(ephPub, nonce);
            byte[] n = phoneName.getBytes(StandardCharsets.UTF_8);
            name = n.length > 80 ? Arrays.copyOf(n, 80) : n;
        }

        byte[] start() {
            return ByteBuffer.allocate(1 + 65 + 65 + 32 + 1 + name.length).put((byte) VERSION).put(ephPub).put(idPub).put(commit).put(flags).put(name).array();
        }

        /** The Mac's identity key, once [reply] has read it. */
        byte[] macIdentity() { return macId; }

        void reply(byte[] p) throws GeneralSecurityException {
            if (p.length < 1 + 65 + 65 + 16 + 1 || (p[0] & 0xFF) != VERSION) throw new GeneralSecurityException("the agent speaks another pairing version");
            macEph = Arrays.copyOfRange(p, 1, 66);
            macId = Arrays.copyOfRange(p, 66, 131);
            macNonce = Arrays.copyOfRange(p, 131, 147);
            needsApproval = p[147] != 0;
        }

        private byte[] transcript() throws GeneralSecurityException {
            return sha256("windowcast-pair-v1".getBytes(StandardCharsets.UTF_8), ephPub, idPub, commit, new byte[]{flags}, name, macEph, macId, macNonce, nonce);
        }

        byte[] proof() throws GeneralSecurityException {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(identity.getPrivate());
            s.update(transcript());
            byte[] sig = s.sign();
            return ByteBuffer.allocate(16 + sig.length).put(nonce).put(sig).array();
        }

        /** The six digits the Mac shows too, for a first pairing: "123 456". */
        String code() throws GeneralSecurityException {
            byte[] d = sha256("windowcast-code".getBytes(StandardCharsets.UTF_8), transcript());
            long n = (((d[0] & 0xFFL) << 24) | ((d[1] & 0xFFL) << 16) | ((d[2] & 0xFFL) << 8) | (d[3] & 0xFFL)) % 1_000_000L;
            String s = String.format(Locale.ROOT, "%06d", n);
            return s.substring(0, 3) + " " + s.substring(3);
        }

        /** AUTH_OK: the Mac's signature checked, the connection's keys. */
        Keys finish(byte[] signature) throws GeneralSecurityException {
            ECParameterSpec params = ((ECPublicKey) ephemeral.getPublic()).getParams();
            byte[] th = transcript();
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(fromX963(macId, params));
            v.update(th);
            if (!v.verify(signature)) throw new GeneralSecurityException("the Mac failed to prove its identity");
            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(ephemeral.getPrivate());
            ka.doPhase(fromX963(macEph, params), true);
            byte[] shared = ka.generateSecret();
            return new Keys(hkdf(shared, th, "c2s"), hkdf(shared, th, "s2c"), hkdf(shared, th, "udp"));
        }
    }

    // ---- the sealed connection ----

    /** TCP records (u32 length | ciphertext | tag) with counters for nonces, and the UDP video packets. */
    static final class Keys {
        private final SecretKeySpec send, receive, udp;
        private final Cipher sealer, opener, udpOpener;
        private long sendCounter, receiveCounter;

        Keys(byte[] c2s, byte[] s2c, byte[] udpKey) throws GeneralSecurityException {
            send = new SecretKeySpec(c2s, "AES");
            receive = new SecretKeySpec(s2c, "AES");
            udp = new SecretKeySpec(udpKey, "AES");
            sealer = Cipher.getInstance("AES/GCM/NoPadding");
            opener = Cipher.getInstance("AES/GCM/NoPadding");
            udpOpener = Cipher.getInstance("AES/GCM/NoPadding");
        }

        private static byte[] nonce(long counter) {
            return ByteBuffer.allocate(12).putInt(0).putLong(counter).array();
        }

        /** A whole plaintext message (type | length | payload) sealed: ciphertext and tag. The writer thread only. */
        byte[] seal(byte[] message) throws GeneralSecurityException {
            sealer.init(Cipher.ENCRYPT_MODE, send, new GCMParameterSpec(128, nonce(sendCounter++)));
            return sealer.doFinal(message);
        }

        /** A record's body opened, or an exception if it was tampered with. The reader thread only. */
        byte[] open(byte[] body) throws GeneralSecurityException {
            opener.init(Cipher.DECRYPT_MODE, receive, new GCMParameterSpec(128, nonce(receiveCounter)));
            byte[] plain = opener.doFinal(body);
            receiveCounter++;
            return plain;
        }

        /**
         * A video packet opened into [out]: its first 5 bytes (kind, packet sequence) were clear and authenticated, the
         * rest sealed with the packet sequence as nonce. The plaintext packet's length, or -1 if it doesn't check out.
         * The UDP thread only.
         */
        int openPacket(byte[] in, int len, byte[] out) {
            if (len < 5 + 16) return -1;
            try {
                byte[] iv = new byte[12];
                System.arraycopy(in, 1, iv, 8, 4);
                udpOpener.init(Cipher.DECRYPT_MODE, udp, new GCMParameterSpec(128, iv));
                udpOpener.updateAAD(in, 0, 5);
                System.arraycopy(in, 0, out, 0, 5);
                return 5 + udpOpener.doFinal(in, 5, len - 5, out, 5);
            } catch (GeneralSecurityException e) {
                return -1;
            }
        }
    }
}
