package com.medicore.hms.platform;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Field-level protection for identifiers: AES-256-GCM for storage and an HMAC-SHA256 "blind index"
 * for exact-match search. Two sub-keys are derived from one master key (PII_ENCRYPTION_KEY).
 */
@Component
public class FieldCrypto {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec encryptionKey;
    private final SecretKeySpec indexKey;

    FieldCrypto(@Value("${medicore.pii-key:}") String masterKey) throws GeneralSecurityException {
        if (masterKey.isBlank()) {
            throw new IllegalStateException("PII_ENCRYPTION_KEY is not set (generate one with tools/hms.py keygen)");
        }
        byte[] master = Base64.getDecoder().decode(masterKey);
        if (master.length != 32) throw new IllegalStateException("PII_ENCRYPTION_KEY must be 32 bytes, base64-encoded");
        encryptionKey = new SecretKeySpec(hmac(master, "enc"), "AES");
        indexKey = new SecretKeySpec(hmac(master, "idx"), "HmacSHA256");
    }

    public String encrypt(String plain) {
        if (plain == null) return null;
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(128, iv));
            byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "v1:" + Base64.getEncoder().encodeToString(ByteBuffer.allocate(12 + sealed.length).put(iv).put(sealed).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("encryption failed", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null) return null;
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(3));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(128, all, 0, 12));
            return new String(cipher.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("decryption failed", e);
        }
    }

    /** Deterministic keyed hash of an already-normalised value (e.g. digits only). */
    public String blindIndex(String normalized) {
        if (normalized == null || normalized.isBlank()) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(indexKey);
            return HexFormat.of().formatHex(mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String digits(String value) {
        return value == null ? null : value.replaceAll("\\D", "");
    }

    public static String mask(String value) {
        return value == null || value.length() <= 4 ? "****" : "*".repeat(value.length() - 4) + value.substring(value.length() - 4);
    }

    private static byte[] hmac(byte[] key, String label) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
    }

    /** JPA converter: annotate a String column with {@code @Convert(converter = FieldCrypto.Encrypted.class)}. */
    @Converter
    public static class Encrypted implements AttributeConverter<String, String> {
        private final FieldCrypto crypto;

        public Encrypted(FieldCrypto crypto) { this.crypto = crypto; }

        @Override public String convertToDatabaseColumn(String value) { return crypto.encrypt(value); }
        @Override public String convertToEntityAttribute(String value) { return crypto.decrypt(value); }
    }
}
