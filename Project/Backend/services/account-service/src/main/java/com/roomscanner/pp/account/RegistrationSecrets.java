package com.roomscanner.pp.account;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
final class RegistrationSecrets {
    private static final int NONCE_BYTES = 12;
    private final SecureRandom random = new SecureRandom();
    private final Pbkdf2PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final byte[] requestKey;
    private final SecretKeySpec mailKey;

    RegistrationSecrets(@Value("${account.registration.key:}") String encodedKey) {
        if (encodedKey.isBlank()) {
            requestKey = null;
            mailKey = null;
            return;
        }
        byte[] master = Base64.getDecoder().decode(encodedKey);
        if (master.length != 32) throw new IllegalArgumentException("Registration key must encode 32 bytes");
        requestKey = hmac(master, "registration-request");
        mailKey = new SecretKeySpec(hmac(master, "activation-mail"), "AES");
    }

    String fingerprint(RegistrationForm form) {
        requireConfigured();
        return HexFormat.of().formatHex(hmac(requestKey, String.join("\0", form.companyName(), form.address(),
                form.countryOfResidence(), form.email(), form.phone(), form.password())));
    }

    void requireConfigured() {
        if (mailKey == null) throw RegistrationFailure.unavailable();
    }

    String hashPassword(String password) {
        return passwords.encode(password);
    }

    String newToken() {
        byte[] token = new byte[32];
        random.nextBytes(token);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(token)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot hash registration token", e);
        }
    }

    static boolean matches(String stored, String candidate) {
        return stored != null && candidate != null && MessageDigest.isEqual(bytes(stored), bytes(hash(candidate)));
    }

    byte[] encrypt(UUID accountId, int version, String token) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, accountId, version, nonce, bytes(token));
        return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
    }

    String decrypt(UUID accountId, int version, byte[] payload) {
        byte[] nonce = Arrays.copyOf(payload, NONCE_BYTES);
        byte[] data = Arrays.copyOfRange(payload, NONCE_BYTES, payload.length);
        return new String(crypt(Cipher.DECRYPT_MODE, accountId, version, nonce, data), StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, UUID accountId, int version, byte[] nonce, byte[] data) {
        requireConfigured();
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, mailKey, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(bytes(accountId + ":" + version));
            return cipher.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot process activation mail token", e);
        }
    }

    private static byte[] hmac(byte[] key, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(bytes(value));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot authenticate registration request", e);
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
