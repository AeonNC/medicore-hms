package com.medicore.hms.identity;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.FieldCrypto;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Checks authenticator and recovery codes. Callers own the transaction and the lockout counting. */
@Component
class SecondFactor {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final FieldCrypto crypto;
    private final JdbcClient jdbc;

    SecondFactor(FieldCrypto crypto, JdbcClient jdbc) {
        this.crypto = crypto;
        this.jdbc = jdbc;
    }

    static ApiException invalid(HttpStatus status) {
        return new ApiException(status, "MFA_INVALID", "That code is not valid");
    }

    /** An authenticator code or an unused recovery code; either is spent by this call. */
    boolean accept(UserAccount user, String code, Instant now) {
        String value = code.trim();
        if (value.matches("\\d{6}")) return acceptTotp(user, value, now);
        return jdbc.sql("update iam.recovery_code set used_at = now() where user_id = ? and code_hash = ? and used_at is null")
                .params(user.getId(), sha256(value.toUpperCase(Locale.ROOT))).update() == 1;
    }

    boolean acceptTotp(UserAccount user, String code, Instant now) {
        Long step = Totp.match(crypto.decrypt(user.getTotpSecretEnc()), code.trim(),
                now.getEpochSecond() / Totp.STEP_SECONDS, user.getTotpLastStep());
        if (step == null) return false;
        user.totpStepUsed(step); // the account's @Version makes a concurrent second use fail
        return true;
    }

    List<String> replaceRecoveryCodes(UUID userId, int count) {
        deleteRecoveryCodes(userId);
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            byte[] bytes = new byte[10];
            RANDOM.nextBytes(bytes);
            String code = Totp.base32(bytes); // 80 bits, 16 characters
            jdbc.sql("insert into iam.recovery_code (user_id, code_hash) values (?, ?)").params(userId, sha256(code)).update();
            codes.add(code);
        }
        return codes;
    }

    void deleteRecoveryCodes(UUID userId) {
        jdbc.sql("delete from iam.recovery_code where user_id = ?").param(userId).update();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
