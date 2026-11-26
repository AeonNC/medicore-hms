package com.medicore.hms.identity;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.access.AccessService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.Uuid7;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

@Service
class AuthService {

    record Session(String accessToken, long expiresIn, String refreshToken, Duration refreshTtl) {}

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final PasswordEncoder encoder;
    private final JwtEncoder jwt;
    private final AccessService access;
    private final AuditSink audit;
    private final AuthProperties props;
    private final String dummyHash;

    AuthService(UserRepository users, RefreshTokenRepository tokens, PasswordEncoder encoder, JwtEncoder jwt,
                AccessService access, AuditSink audit, AuthProperties props) {
        this.users = users;
        this.tokens = tokens;
        this.encoder = encoder;
        this.jwt = jwt;
        this.access = access;
        this.audit = audit;
        this.props = props;
        this.dummyHash = encoder.encode("timing-equaliser"); // unknown users cost the same as wrong passwords
    }

    // noRollbackFor: failed-attempt counters and audit rows must be committed even though we throw.
    @Transactional(noRollbackFor = ApiException.class)
    public Session login(String username, String password) {
        Instant now = Instant.now();
        UserAccount user = users.findByUsernameIgnoreCase(username).orElse(null);
        if (user == null || !user.isActive()) {
            encoder.matches(password, dummyHash);
            audit.record(null, "LOGIN", "UserAccount", user == null ? null : user.getId(), "FAILURE",
                    Map.of("reason", user == null ? "UNKNOWN_USER" : "INACTIVE"));
            throw invalidCredentials();
        }
        if (user.isLocked(now)) {
            // Same answer as a wrong password, so a lock does not confirm that the username exists.
            encoder.matches(password, dummyHash);
            audit.record(user.getId(), "LOGIN", "UserAccount", user.getId(), "DENIED", Map.of("reason", "LOCKED"));
            throw invalidCredentials();
        }
        if (!encoder.matches(password, user.getPasswordHash())) {
            user.loginFailed(props.maxFailedLogins(), props.lockout(), now);
            audit.record(user.getId(), "LOGIN", "UserAccount", user.getId(), "FAILURE", Map.of("reason", "BAD_PASSWORD"));
            throw invalidCredentials();
        }
        user.loginSucceeded(now);
        audit.record(user.getId(), "LOGIN", "UserAccount", user.getId(), "SUCCESS", null);
        return issue(user, Uuid7.next(), now);
    }

    /** Rotates the refresh token. Re-use of a spent token means it was copied: the whole session family is revoked. */
    @Transactional(noRollbackFor = ApiException.class)
    public Session refresh(String rawToken) {
        Instant now = Instant.now();
        RefreshToken token = tokens.findByTokenHash(sha256(rawToken)).orElseThrow(AuthService::invalidSession);
        if (token.isSpent()) {
            tokens.revokeFamily(token.getFamilyId(), now);
            audit.record(token.getUserId(), "REFRESH_TOKEN_REUSE", "UserAccount", token.getUserId(), "DENIED", null);
            throw invalidSession();
        }
        if (token.isExpired(now)) throw invalidSession();
        UserAccount user = users.findById(token.getUserId())
                .filter(u -> u.isActive() && !u.isLocked(now))
                .orElseThrow(AuthService::invalidSession);
        token.markUsed(now);
        return issue(user, token.getFamilyId(), now);
    }

    @Transactional
    public void logout(String rawToken) {
        tokens.findByTokenHash(sha256(rawToken)).ifPresent(t -> {
            tokens.revokeFamily(t.getFamilyId(), Instant.now());
            audit.record(t.getUserId(), "LOGOUT", "UserAccount", t.getUserId(), "SUCCESS", null);
        });
    }

    private Session issue(UserAccount user, UUID familyId, Instant now) {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        tokens.save(new RefreshToken(user.getId(), familyId, sha256(refresh), now.plus(props.refreshTtl())));

        AccessService.Grants grants = access.grantsFor(user.getId());
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(props.issuer())
                .subject(user.getId().toString())
                .issuedAt(now)
                .expiresAt(now.plus(props.accessTtl()))
                .claim("name", user.getDisplayName())
                .claim("roles", grants.roles())
                .claim("perms", grants.permissions());
        if (user.getFacilityId() != null) claims.claim("facilityId", user.getFacilityId().toString());
        if (!grants.limits().isEmpty()) claims.claim(FacilityScope.CLAIM, grants.limits());
        String accessToken = jwt.encode(JwtEncoderParameters.from(claims.build())).getTokenValue();
        return new Session(accessToken, props.accessTtl().toSeconds(), refresh, props.refreshTtl());
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Incorrect username or password");
    }

    private static ApiException invalidSession() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "Session expired; sign in again");
    }
}
