package com.medicore.hms.portal;

import com.medicore.hms.integration.Payments;
import com.medicore.hms.portal.PortalRecords.*;
import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/**
 * A patient's own record. The patient is always the one in the token, checked again on every request; nothing here takes a
 * patient id from the request. Every view is written to the patient's access history.
 */
@RestController
@RequestMapping("/api/v1/portal")
@Tag(name = "Patient portal")
class PortalController {

    record PortalMe(String name, String mrn) {}

    record PortalConsent(UUID id, String purpose, boolean granted, boolean active, Instant at) {}

    record ConsentChange(@NotNull @Pattern(regexp = "ABDM_SHARING|RESEARCH|SMS_WHATSAPP|TELECONSULTATION") String purpose, boolean granted) {}

    record PaymentStarted(UUID intentId, BigDecimal amount) {}

    record PaymentOutcome(String status) {}

    private final PortalAccess access;
    private final PortalRecords records;
    private final JdbcClient jdbc;
    private final Payments payments;
    private final AuditSink audit;

    PortalController(PortalAccess access, PortalRecords records, JdbcClient jdbc, Payments payments, AuditSink audit) {
        this.access = access;
        this.records = records;
        this.jdbc = jdbc;
        this.payments = payments;
        this.audit = audit;
    }

    @GetMapping("/me")
    @PreAuthorize("hasAuthority('portal.patient')")
    PortalMe me(@AuthenticationPrincipal Jwt jwt) {
        UUID id = access.current(jwt.getSubject());
        return jdbc.sql("select given_name || coalesce(' ' || family_name, ''), mrn from patient.patient where id = ?").param(id)
                .query((rs, i) -> new PortalMe(rs.getString(1), rs.getString(2))).single();
    }

    @GetMapping("/appointments")
    @PreAuthorize("hasAuthority('portal.patient')")
    List<PortalAppointment> appointments(@AuthenticationPrincipal Jwt jwt) {
        return records.appointments(viewed(jwt, "PORTAL_VIEW_APPOINTMENTS"));
    }

    /** Only what a clinician has validated or signed. */
    @GetMapping("/reports")
    @PreAuthorize("hasAuthority('portal.patient')")
    List<PortalReport> reports(@AuthenticationPrincipal Jwt jwt) {
        return records.reports(viewed(jwt, "PORTAL_VIEW_REPORTS"));
    }

    @GetMapping("/bills")
    @PreAuthorize("hasAuthority('portal.patient')")
    List<PortalBill> bills(@AuthenticationPrincipal Jwt jwt) {
        return records.bills(viewed(jwt, "PORTAL_VIEW_BILLS"));
    }

    /** Starts a payment for what is still owed on one of the patient's own bills. */
    @PostMapping("/bills/{billId}/pay")
    @PreAuthorize("hasAuthority('portal.patient')")
    @Transactional
    PaymentStarted pay(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID billId) {
        UUID id = access.current(jwt.getSubject());
        var bill = jdbc.sql("select status, total - paid from billing.bill where id = ? and patient_id = ?").params(billId, id)
                .query((rs, i) -> new Object[]{rs.getString(1), rs.getBigDecimal(2)}).optional()
                .orElseThrow(() -> ApiException.notFound("Bill"));
        BigDecimal owed = (BigDecimal) bill[1];
        if (!bill[0].equals("FINAL") || owed.signum() <= 0) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTHING_TO_PAY", "There is nothing left to pay on this bill");
        }
        audit.recordPatient("PORTAL_PAYMENT_STARTED", id, "SUCCESS", null);
        return new PaymentStarted(payments.start(billId, id, owed), owed);
    }

    /** The stand-in payment page saying the money was paid. Refused unless demo payments are on. */
    @PostMapping("/payments/{intentId}/demo-confirm")
    @PreAuthorize("hasAuthority('portal.patient')")
    @Transactional
    PaymentOutcome demoConfirm(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID intentId) {
        UUID id = access.current(jwt.getSubject());
        jdbc.sql("select 1 from integration.payment_intent where id = ? and patient_id = ?").params(intentId, id).query(Integer.class).optional()
                .orElseThrow(() -> ApiException.notFound("Payment"));
        payments.demoConfirm(intentId);
        return new PaymentOutcome(jdbc.sql("select status from integration.payment_intent where id = ?").param(intentId).query(String.class).single());
    }

    @GetMapping("/consents")
    @PreAuthorize("hasAuthority('portal.patient')")
    List<PortalConsent> consents(@AuthenticationPrincipal Jwt jwt) {
        UUID id = viewed(jwt, "PORTAL_VIEW_CONSENTS");
        return jdbc.sql("""
                select id, purpose, granted, withdrawn_at, created_at from patient.consent
                where patient_id = ? and deleted_at is null order by created_at desc""").param(id)
                .query((rs, i) -> new PortalConsent(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3),
                        rs.getBoolean(3) && rs.getTimestamp(4) == null, rs.getTimestamp(5).toInstant())).list();
    }

    @PostMapping("/consents")
    @PreAuthorize("hasAuthority('portal.patient')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    PortalConsent consent(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ConsentChange req) {
        UUID id = access.current(jwt.getSubject());
        UUID consent = Uuid7.next();
        jdbc.sql("""
                insert into patient.consent (id, patient_id, purpose, granted, notice_version, evidence) values (?, ?, ?, ?, 'portal-1', 'Patient portal')""")
                .params(consent, id, req.purpose(), req.granted()).update();
        audit.recordPatient(req.granted() ? "PORTAL_CONSENT_GIVEN" : "PORTAL_CONSENT_REFUSED", id, "SUCCESS", Map.of("purpose", req.purpose()));
        return new PortalConsent(consent, req.purpose(), req.granted(), req.granted(), Instant.now());
    }

    @PostMapping("/consents/{consentId}/withdraw")
    @PreAuthorize("hasAuthority('portal.patient')")
    @Transactional
    PortalConsent withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID consentId) {
        UUID id = access.current(jwt.getSubject());
        int changed = jdbc.sql("update patient.consent set withdrawn_at = coalesce(withdrawn_at, now()) where id = ? and patient_id = ? and deleted_at is null")
                .params(consentId, id).update();
        if (changed == 0) throw ApiException.notFound("Consent");
        audit.recordPatient("PORTAL_CONSENT_WITHDRAWN", id, "SUCCESS", null);
        return jdbc.sql("select id, purpose, granted, withdrawn_at, created_at from patient.consent where id = ?").param(consentId)
                .query((rs, i) -> new PortalConsent(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3),
                        rs.getBoolean(3) && rs.getTimestamp(4) == null, rs.getTimestamp(5).toInstant())).single();
    }

    private UUID viewed(Jwt jwt, String action) {
        UUID id = access.current(jwt.getSubject());
        audit.recordPatient(action, id, "SUCCESS", null);
        return id;
    }
}
