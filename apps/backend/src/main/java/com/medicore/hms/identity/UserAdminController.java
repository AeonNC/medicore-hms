package com.medicore.hms.identity;

import com.medicore.hms.access.AccessService;
import com.medicore.hms.platform.ApiException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/users")
@Tag(name = "User administration")
class UserAdminController {

    record CreateUser(@NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{3,50}") String username,
                      @NotBlank @Size(max = 120) String displayName,
                      @NotBlank @Size(min = 12, max = 128) String password,
                      UUID facilityId,
                      @NotEmpty Set<@NotBlank String> roles) {}

    record TemporaryPassword(String temporaryPassword) {}

    record UserView(UUID id, String username, String displayName, UUID facilityId, boolean active, Instant lastLoginAt,
                    boolean twoFactorEnabled) {
        static UserView of(UserAccount u) {
            return new UserView(u.getId(), u.getUsername(), u.getDisplayName(), u.getFacilityId(), u.isActive(), u.getLastLoginAt(),
                    u.isTotpEnabled());
        }
    }

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final AccessService access;
    private final AccountService account;

    UserAdminController(UserRepository users, PasswordEncoder encoder, AccessService access, AccountService account) {
        this.account = account;
        this.users = users;
        this.encoder = encoder;
        this.access = access;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('user.read')")
    List<UserView> list(@RequestParam(defaultValue = "0") @Min(0) int page) {
        return users.findAll(PageRequest.of(page, 50, Sort.by("username"))).map(UserView::of).getContent();
    }

    @PostMapping("/{id}/reset-password")
    @PreAuthorize("hasAuthority('user.manage')")
    TemporaryPassword resetPassword(@PathVariable UUID id) {
        return new TemporaryPassword(account.resetPassword(id));
    }

    @PostMapping("/{id}/reset-2fa")
    @PreAuthorize("hasAuthority('user.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resetTwoFactor(@PathVariable UUID id) {
        account.resetTwoFactor(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('user.manage') and hasAuthority('role.assign')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    UserView create(@Valid @RequestBody CreateUser req) {
        if (users.existsByUsernameIgnoreCase(req.username())) {
            throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username already exists");
        }
        UserAccount user = users.save(new UserAccount(req.username(), req.displayName(), encoder.encode(req.password()), req.facilityId()));
        access.assignRoles(user.getId(), req.roles(), req.facilityId());
        return UserView.of(user);
    }
}
