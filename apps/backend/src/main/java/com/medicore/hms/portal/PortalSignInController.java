package com.medicore.hms.portal;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import com.medicore.hms.platform.RateLimit;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

/** The ways in. No sign-in needed to call them; every failure looks the same. */
@RestController
@RequestMapping("/api/v1/portal")
@Tag(name = "Patient portal sign-in")
class PortalSignInController {

    record ActivateRequest(@NotBlank @Size(max = 30) String mrn, @NotBlank @Size(max = 20) String code,
                           @NotBlank @Size(min = 10, max = 100) String password) {}

    record SignInRequest(@NotBlank @Size(max = 30) String mrn, @NotBlank @Size(max = 100) String password) {}

    record SmsCodeRequest(@NotBlank @Size(max = 30) String mrn, @NotBlank @Size(max = 20) String phone) {}

    record SmsSignInRequest(@NotBlank @Size(max = 30) String mrn, @NotBlank @Size(max = 10) String code,
                            @Size(min = 10, max = 100) String password) {}

    private final PortalAccess access;
    private final RateLimit attempts = new RateLimit(20, Duration.ofMinutes(10));
    private final RateLimit smsRequests = new RateLimit(10, Duration.ofMinutes(10));

    PortalSignInController(PortalAccess access) {
        this.access = access;
    }

    @PostMapping("/activate")
    PortalAccess.SignedIn activate(@Valid @RequestBody ActivateRequest req, HttpServletRequest http) {
        attempts.take(http.getRemoteAddr());
        return access.activate(req.mrn(), req.code(), req.password());
    }

    @PostMapping("/sign-in")
    PortalAccess.SignedIn signIn(@Valid @RequestBody SignInRequest req, HttpServletRequest http) {
        attempts.take(http.getRemoteAddr());
        return access.signIn(req.mrn(), req.password());
    }

    @PostMapping("/sms-code")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void smsCode(@Valid @RequestBody SmsCodeRequest req, HttpServletRequest http) {
        smsRequests.take(http.getRemoteAddr());
        access.sendSmsCode(req.mrn(), req.phone());
    }

    @PostMapping("/sms-sign-in")
    PortalAccess.SignedIn smsSignIn(@Valid @RequestBody SmsSignInRequest req, HttpServletRequest http) {
        attempts.take(http.getRemoteAddr());
        return access.smsSignIn(req.mrn(), req.code(), req.password());
    }
}
