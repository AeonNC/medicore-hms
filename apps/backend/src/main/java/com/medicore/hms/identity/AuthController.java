package com.medicore.hms.identity;

import com.medicore.hms.platform.ApiException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/** Access token in the body (kept in memory by clients); refresh token only in an HttpOnly cookie. */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication")
class AuthController {

    static final String REFRESH_COOKIE = "mc_refresh";

    record LoginRequest(@NotBlank @Size(max = 100) String username, @NotBlank @Size(max = 200) String password,
                        @Size(max = 40) String code) {}

    record PasswordChange(@NotBlank @Size(max = 200) String currentPassword, @NotBlank @Size(min = 12, max = 128) String newPassword) {}

    record PasswordConfirmation(@NotBlank @Size(max = 200) String password) {}

    record SecondFactorCode(@NotBlank @Size(max = 40) String code) {}

    record SecondFactorRemoval(@NotBlank @Size(max = 200) String password, @NotBlank @Size(max = 40) String code) {}

    record RecoveryCodes(List<String> recoveryCodes) {}

    record TokenResponse(String accessToken, String tokenType, long expiresIn) {}

    record Me(String id, String name, List<String> roles, List<String> permissions, String facilityId,
              String setupRequired, boolean twoFactorEnabled) {}

    private final AuthService auth;
    private final AuthProperties props;
    private final AccountService account;
    private final UserRepository users;

    AuthController(AuthService auth, AuthProperties props, AccountService account, UserRepository users) {
        this.account = account;
        this.users = users;
        this.auth = auth;
        this.props = props;
    }

    @PostMapping("/login")
    ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest req) {
        return respond(auth.login(req.username(), req.password(), req.code()));
    }

    @PostMapping("/refresh")
    ResponseEntity<TokenResponse> refresh(@CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        if (token == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "Session expired; sign in again");
        return respond(auth.refresh(token));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        if (token != null) auth.logout(token);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    Me me(@AuthenticationPrincipal Jwt jwt) {
        return new Me(jwt.getSubject(), jwt.getClaimAsString("name"), jwt.getClaimAsStringList("roles"),
                jwt.getClaimAsStringList("perms"), jwt.getClaimAsString("facilityId"), jwt.getClaimAsString("setup"),
                users.findById(UUID.fromString(jwt.getSubject())).map(UserAccount::isTotpEnabled).orElse(false));
    }

    @PostMapping("/password")
    @PreAuthorize("isAuthenticated()")
    ResponseEntity<TokenResponse> changePassword(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PasswordChange req) {
        return respond(account.changePassword(UUID.fromString(jwt.getSubject()), req.currentPassword(), req.newPassword()));
    }

    @PostMapping("/2fa/setup")
    @PreAuthorize("isAuthenticated()")
    AccountService.Enrolment setupTwoFactor(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PasswordConfirmation req) {
        return account.startTwoFactor(UUID.fromString(jwt.getSubject()), req.password());
    }

    @PostMapping("/2fa/enable")
    @PreAuthorize("isAuthenticated()")
    RecoveryCodes enableTwoFactor(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SecondFactorCode req,
                                  @CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        return new RecoveryCodes(account.enableTwoFactor(UUID.fromString(jwt.getSubject()), req.code(), token));
    }

    @PostMapping("/2fa/disable")
    @PreAuthorize("isAuthenticated()")
    ResponseEntity<Void> disableTwoFactor(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SecondFactorRemoval req) {
        account.disableTwoFactor(UUID.fromString(jwt.getSubject()), req.password(), req.code());
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<TokenResponse> respond(AuthService.Session s) {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie(s.refreshToken(), s.refreshTtl()).toString())
                .body(new TokenResponse(s.accessToken(), "Bearer", s.expiresIn()));
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true).secure(props.cookieSecure()).sameSite("Strict")
                .path("/api/v1/auth").maxAge(maxAge).build();
    }
}
