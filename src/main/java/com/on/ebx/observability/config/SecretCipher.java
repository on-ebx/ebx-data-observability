package com.on.ebx.observability.config;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts and decrypts passwords written as {@code ENC(...)} in the properties file.
 * <p>
 * AES-256-GCM (authenticated: a changed character makes decryption fail instead of
 * returning garbage). The AES key is derived from the master key with
 * PBKDF2-HMAC-SHA256 and a random 16-byte salt per value; every value also has a
 * random 12-byte IV, so encrypting the same password twice gives two different texts.
 * <pre>
 *   ENC(v1:&lt;base64url( salt[16] | iv[12] | ciphertext+tag )&gt;)
 * </pre>
 * The master key never goes in the properties file: it is read from
 * {@code obs.secrets.master-key} (env:, file: or vault: reference).
 */
public final class SecretCipher {

    public static final String PREFIX = "ENC(";
    public static final String SUFFIX = ")";
    private static final String VERSION = "v1:";
    private static final int SALT = 16;
    private static final int IV = 12;
    private static final int TAG_BITS = 128;
    private static final int ITERATIONS = 310_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private SecretCipher() { }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX) && value.endsWith(SUFFIX) && value.length() > PREFIX.length() + SUFFIX.length();
    }

    /** A new random master key (32 bytes, base64url), for OBS_MASTER_KEY or a key file. */
    public static String generateKey() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** Short, non-reversible identifier of a master key, to check two hosts use the same one. */
    public static String fingerprint(String masterKey) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(("obs-fp:" + masterKey).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h, 0, 6);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String encrypt(String plain, String masterKey) {
        requireKey(masterKey);
        if (plain == null) {
            throw new IllegalArgumentException("Nothing to encrypt.");
        }
        try {
            byte[] salt = new byte[SALT];
            byte[] iv = new byte[IV];
            RANDOM.nextBytes(salt);
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key(masterKey, salt), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD(VERSION.getBytes(StandardCharsets.US_ASCII));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            ByteBuffer out = ByteBuffer.allocate(SALT + IV + ct.length).put(salt).put(iv).put(ct);
            return PREFIX + VERSION + Base64.getUrlEncoder().withoutPadding().encodeToString(out.array()) + SUFFIX;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed: " + e.getMessage(), e);
        }
    }

    /** Decrypts an ENC(...) value; throws IllegalArgumentException when the key is wrong or the text was changed. */
    public static String decrypt(String value, String masterKey) {
        requireKey(masterKey);
        if (!isEncrypted(value)) {
            throw new IllegalArgumentException("Not an ENC(...) value.");
        }
        String body = value.substring(PREFIX.length(), value.length() - SUFFIX.length()).trim();
        if (!body.startsWith(VERSION)) {
            throw new IllegalArgumentException("Unknown ENC format; expected ENC(v1:...).");
        }
        byte[] all;
        try {
            all = Base64.getUrlDecoder().decode(body.substring(VERSION.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("ENC value is not valid base64.");
        }
        if (all.length < SALT + IV + 16) {
            throw new IllegalArgumentException("ENC value is too short.");
        }
        try {
            byte[] salt = Arrays.copyOfRange(all, 0, SALT);
            byte[] iv = Arrays.copyOfRange(all, SALT, SALT + IV);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(masterKey, salt), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD(VERSION.getBytes(StandardCharsets.US_ASCII));
            return new String(c.doFinal(all, SALT + IV, all.length - SALT - IV), StandardCharsets.UTF_8);
        } catch (AEADBadTagException e) {
            throw new IllegalArgumentException("Cannot decrypt: wrong master key, or the ENC value was changed.");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Decryption failed: " + e.getMessage(), e);
        }
    }

    private static SecretKeySpec key(String masterKey, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(masterKey.toCharArray(), salt, ITERATIONS, 256);
        try {
            byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(k, "AES");
        } finally {
            spec.clearPassword();
        }
    }

    private static void requireKey(String masterKey) {
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalArgumentException("No master key: set OBS_MASTER_KEY or obs.secrets.master-key.");
        }
        if (masterKey.length() < 16) {
            throw new IllegalArgumentException("The master key must be at least 16 characters; use 'encrypt genkey' to create one.");
        }
    }
}
