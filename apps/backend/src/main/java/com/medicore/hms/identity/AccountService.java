package com.medicore.hms.identity;

import com.medicore.hms.access.AccessService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.platform.FieldCrypto;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/** Changes to a user's own credentials, and administrator resets of someone else's. */
@Service
class AccountService {

    record Enrolment(String secret, String otpauthUri) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int RECOVERY_CODES = 10;

    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final SecondFactor secondFactor;
    private final AuthService auth;
    private final PasswordEncoder encoder;
    private final AccessService access;
    private final FieldCrypto crypto;
    private final AuditSink audit;
    private final AuthProperties props;

    AccountService(UserRepository users, RefreshTokenRepository tokens, SecondFactor secondFactor, AuthService auth,
                   PasswordEncoder encoder, AccessService access, FieldCrypto crypto, AuditSink audit, AuthProperties props) {
        this.users = users;
        this.tokens = tokens;
        this.secondFactor = secondFactor;
        this.auth = auth;
        this.encoder = encoder;
        this.access = access;
        this.crypto = crypto;
        this.audit = audit;
        this.props = props;
    }

    // noRollbackFor on these: a wrong password or code is counted and audited even though the request fails.

    /** Ends every session of the user and starts a new one for the caller. */
    @Transactional(noRollbackFor = ApiException.class)
    public AuthService.Session changePassword(UUID userId, String current, String next) {
        Instant now = Instant.now();
        UserAccount user = confirmPassword(userId, current, now);
        if (current.equals(next)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PASSWORD_UNCHANGED", "The new password must be different");
        }
        user.setPassword(encoder.encode(next), false);
        tokens.revokeUser(userId, now);
        record(userId, "PASSWORD_CHANGE");
        return auth.newSession(user, now);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public Enrolment startTwoFactor(UUID userId, String password) {
        UserAccount user = confirmPassword(userId, password, Instant.now());
        if (user.isTotpEnabled()) {
            throw new ApiException(HttpStatus.CONFLICT, "MFA_ALREADY_ON", "Two-factor sign-in is already on");
        }
        String secret = Totp.newSecret();
        user.startTotp(crypto.encrypt(secret));
        String label = URLEncoder.encode("MediCore HMS:" + user.getUsername(), StandardCharsets.UTF_8).replace("+", "%20");
        return new Enrolment(secret, "otpauth://totp/" + label + "?secret=" + secret + "&issuer=MediCore%20HMS");
    }

    /** Turns two-factor on once the app's code proves it holds the secret. Other sessions end; this one stays. */
    @Transactional(noRollbackFor = ApiException.class)
    public List<String> enableTwoFactor(UUID userId, String code, String currentRefreshToken) {
        Instant now = Instant.now();
        UserAccount user = find(userId);
        if (user.isTotpEnabled() || user.getTotpSecretEnc() == null || user.isLocked(now)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Start two-factor setup again");
        }
        if (!secondFactor.acceptTotp(user, code, now)) {
            user.loginFailed(props.maxFailedLogins(), props.lockout(), now);
            throw SecondFactor.invalid(HttpStatus.BAD_REQUEST);
        }
        user.enableTotp();
        List<String> codes = secondFactor.replaceRecoveryCodes(userId, RECOVERY_CODES);
        auth.revokeOtherSessions(userId, currentRefreshToken, now);
        record(userId, "TWO_FACTOR_ENABLE");
        return codes;
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void disableTwoFactor(UUID userId, String password, String code) {
        Instant now = Instant.now();
        if (props.requireTwoFactorForPrivileged() && access.isPrivileged(userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "MFA_MANDATORY", "Two-factor sign-in is required for your role");
        }
        UserAccount user = confirmPassword(userId, password, now);
        if (!user.isTotpEnabled() || !secondFactor.accept(user, code, now)) {
            user.loginFailed(props.maxFailedLogins(), props.lockout(), now);
            throw SecondFactor.invalid(HttpStatus.BAD_REQUEST);
        }
        user.clearTotp();
        secondFactor.deleteRecoveryCodes(userId);
        record(userId, "TWO_FACTOR_DISABLE");
    }

    /** Returns a one-time password, shown to the administrator once; the user must replace it at the next sign-in. */
    @Transactional
    public String resetPassword(UUID targetId) {
        UserAccount user = resettable(targetId);
        byte[] bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        String temporary = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        user.setPassword(encoder.encode(temporary), true);
        user.unlock();
        tokens.revokeUser(targetId, Instant.now());
        audit.record(null, "PASSWORD_RESET", "UserAccount", targetId, "SUCCESS", null);
        return temporary;
    }

    /** For a lost authenticator. */
    @Transactional
    public void resetTwoFactor(UUID targetId) {
        UserAccount user = resettable(targetId);
        user.clearTotp();
        secondFactor.deleteRecoveryCodes(targetId);
        tokens.revokeUser(targetId, Instant.now());
        audit.record(null, "TWO_FACTOR_RESET", "UserAccount", targetId, "SUCCESS", null);
    }

    private UserAccount resettable(UUID targetId) {
        UserAccount user = find(targetId);
        if (CurrentUser.id().map(targetId::equals).orElse(false)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SELF_RESET", "Use My account to change your own sign-in details");
        }
        access.requireMayAdminister(targetId);
        return user;
    }

    private UserAccount confirmPassword(UUID userId, String password, Instant now) {
        UserAccount user = find(userId);
        boolean locked = user.isLocked(now);
        if (locked || !encoder.matches(password, user.getPasswordHash())) {
            if (!locked) user.loginFailed(props.maxFailedLogins(), props.lockout(), now);
            audit.record(userId, "PASSWORD_CHECK", "UserAccount", userId, "FAILURE", null);
            // 400, not 401: the web app treats 401 as an expired session and would silently retry.
            throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_PASSWORD", "Current password is incorrect");
        }
        return user;
    }

    private UserAccount find(UUID userId) {
        return users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
    }

    private void record(UUID userId, String action) {
        audit.record(userId, action, "UserAccount", userId, "SUCCESS", null);
    }
}
