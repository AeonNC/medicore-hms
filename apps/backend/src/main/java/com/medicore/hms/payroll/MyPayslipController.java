package com.medicore.hms.payroll;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** One's own finalised payslips. The staff member comes from the session, never from the request. */
@RestController
@RequestMapping("/api/v1/my-work/payslips")
@Tag(name = "My work")
class MyPayslipController {

    private final PayrollRules rules;
    private final Payslips payslips;

    MyPayslipController(PayrollRules rules, Payslips payslips) {
        this.rules = rules;
        this.payslips = payslips;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    List<Payslips.PayslipView> mine(@AuthenticationPrincipal Jwt jwt) {
        // A token with set-up pending carries no permissions; it must not work here either.
        if (jwt.getClaimAsString("setup") != null) throw new AccessDeniedException("Finish setting up your sign-in first");
        return rules.own().map(payslips::finalisedOf).orElse(List.of());
    }
}
