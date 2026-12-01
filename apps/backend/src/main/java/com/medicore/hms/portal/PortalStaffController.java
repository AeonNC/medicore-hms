package com.medicore.hms.portal;

import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

/** Reception's side: after checking who the person is, give them a code, or switch their access off. */
@RestController
@RequestMapping("/api/v1/patients/{id}/portal")
@Tag(name = "Patient portal access")
class PortalStaffController {

    record PortalStatus(boolean eligible, String reason, boolean enabled, boolean hasPassword, Instant lastSignIn) {}

    private final PortalAccess access;
    private final PatientService patients;
    private final JdbcClient jdbc;
    private final AuditSink audit;

    PortalStaffController(PortalAccess access, PatientService patients, JdbcClient jdbc, AuditSink audit) {
        this.access = access;
        this.patients = patients;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('portal.invite')")
    @Transactional
    PortalStatus status(@PathVariable UUID id) {
        allow(id, "PORTAL_STATUS");
        var eligibility = access.eligibility(id);
        var account = access.status(id);
        return new PortalStatus(eligibility.ok(), eligibility.reason(), account.map(a -> (boolean) a[0]).orElse(false),
                account.map(a -> (boolean) a[1]).orElse(false), account.map(a -> (Instant) a[2]).orElse(null));
    }

    @PostMapping("/invite")
    @PreAuthorize("hasAuthority('portal.invite')")
    @Transactional
    PortalAccess.Invite invite(@PathVariable UUID id) {
        allow(id, "PORTAL_INVITE");
        var invite = access.invite(id);
        audit.recordPatient("PORTAL_INVITED", id, "SUCCESS", null);
        return invite;
    }

    @PostMapping("/disable")
    @PreAuthorize("hasAuthority('portal.invite')")
    @Transactional
    PortalStatus disable(@PathVariable UUID id) {
        allow(id, "PORTAL_DISABLE");
        access.disable(id);
        audit.recordPatient("PORTAL_DISABLED", id, "SUCCESS", null);
        return status(id);
    }

    private void allow(UUID id, String action) {
        UUID facility = jdbc.sql("select facility_id from patient.patient where id = ? and deleted_at is null").param(id)
                .query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("Patient"));
        FacilityScope.require(facility, "portal.invite");
        patients.assertAccess(id, action);
    }
}
