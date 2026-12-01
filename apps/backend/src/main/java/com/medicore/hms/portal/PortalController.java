package com.medicore.hms.portal;

import com.medicore.hms.integration.Payments;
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

    record PortalAppointment(UUID id, Instant at, String doctor, String type, String status) {}

    record ReportLine(String label, String value, String note) {}

    record PortalReport(String kind, String title, String reference, Instant date, List<ReportLine> lines) {}

    record PortalBillLine(String description, int quantity, BigDecimal amount) {}

    record Receipt(String number, BigDecimal amount, String mode, Instant at) {}

    record PortalBill(UUID id, String number, Instant date, BigDecimal total, BigDecimal paid, String status, List<PortalBillLine> lines,
                      List<Receipt> receipts) {}

    record PortalConsent(UUID id, String purpose, boolean granted, boolean active, Instant at) {}

    record ConsentChange(@NotNull @Pattern(regexp = "ABDM_SHARING|RESEARCH|SMS_WHATSAPP|TELECONSULTATION") String purpose, boolean granted) {}

    record PaymentStarted(UUID intentId, BigDecimal amount) {}

    record PaymentOutcome(String status) {}

    private final PortalAccess access;
    private final JdbcClient jdbc;
    private final Payments payments;
    private final AuditSink audit;

    PortalController(PortalAccess access, JdbcClient jdbc, Payments payments, AuditSink audit) {
        this.access = access;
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
        UUID id = viewed(jwt, "PORTAL_VIEW_APPOINTMENTS");
        return jdbc.sql("""
                select a.id, a.start_at, s.full_name, a.type, a.status from sched.appointment a join hr.staff s on s.id = a.doctor_id
                where a.patient_id = ? order by a.start_at desc limit 100""").param(id)
                .query((rs, i) -> new PortalAppointment(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getString(3),
                        rs.getString(4), rs.getString(5))).list();
    }

    /** Only what a clinician has validated or signed. */
    @GetMapping("/reports")
    @PreAuthorize("hasAuthority('portal.patient')")
    List<PortalReport> reports(@AuthenticationPrincipal Jwt jwt) {
        UUID id = viewed(jwt, "PORTAL_VIEW_REPORTS");
        List<PortalReport> out = new ArrayList<>();
        jdbc.sql("select id, order_number from lab.lab_order where patient_id = ? and status = 'VALIDATED'").param(id).query(rs -> {
            UUID order = rs.getObject(1, UUID.class);
            List<ReportLine> lines = new ArrayList<>();
            Instant[] latest = {Instant.EPOCH};
            jdbc.sql("""
                    select i.name, r.value, i.unit, r.flag, i.ref_low, i.ref_high, r.validated_at from lab.order_item i
                    join lab.result r on r.item_id = i.id
                    where i.order_id = ? and r.validated_at is not null
                      and not exists (select 1 from lab.result n where n.supersedes_id = r.id and n.validated_at is not null)
                    order by i.name""").param(order).query(line -> {
                String unit = line.getString(3) == null ? "" : " " + line.getString(3);
                String flag = line.getString(4) == null || line.getString(4).equals("NORMAL") ? null : line.getString(4).toLowerCase();
                String range = line.getBigDecimal(5) != null && line.getBigDecimal(6) != null
                        ? "Normal range " + line.getBigDecimal(5).stripTrailingZeros().toPlainString() + " to "
                        + line.getBigDecimal(6).stripTrailingZeros().toPlainString() : null;
                lines.add(new ReportLine(line.getString(1), line.getString(2) + unit,
                        flag == null ? range : range == null ? "Result is " + flag : range + ". Result is " + flag));
                Instant at = line.getTimestamp(7).toInstant();
                if (at.isAfter(latest[0])) latest[0] = at;
            });
            out.add(new PortalReport("LAB", "Laboratory report", rs.getString(2), latest[0], lines));
        });
        jdbc.sql("""
                select o.order_number, o.procedure_name, r.signed_at, r.findings, r.impression from radiology.report r
                join radiology.imaging_order o on o.id = r.order_id
                where o.patient_id = ? and r.signed_at is not null
                  and not exists (select 1 from radiology.report n where n.supersedes_id = r.id and n.signed_at is not null)""").param(id).query(rs -> {
            out.add(new PortalReport("IMAGING", rs.getString(2), rs.getString(1), rs.getTimestamp(3).toInstant(),
                    List.of(new ReportLine("Findings", rs.getString(4), null), new ReportLine("Impression", rs.getString(5), null))));
        });
        jdbc.sql("""
                select a.admission_number, s.signed_at, s.diagnosis_summary, s.course_in_hospital, s.condition_at_discharge, s.advice, s.follow_up_on
                from inpatient.discharge_summary s join inpatient.admission a on a.id = s.admission_id
                where a.patient_id = ? and s.signed_at is not null and s.deleted_at is null""").param(id).query(rs -> {
            List<ReportLine> lines = new ArrayList<>(List.of(new ReportLine("Diagnosis", rs.getString(3), null),
                    new ReportLine("Course in hospital", rs.getString(4), null), new ReportLine("Condition at discharge", rs.getString(5), null)));
            if (rs.getString(6) != null) lines.add(new ReportLine("Advice", rs.getString(6), null));
            if (rs.getString(7) != null) lines.add(new ReportLine("Follow-up on", rs.getString(7), null));
            out.add(new PortalReport("DISCHARGE", "Discharge summary", rs.getString(1), rs.getTimestamp(2).toInstant(), lines));
        });
        out.sort(Comparator.comparing(PortalReport::date).reversed());
        return out;
    }

    @GetMapping("/bills")
    @PreAuthorize("hasAuthority('portal.patient')")
    List<PortalBill> bills(@AuthenticationPrincipal Jwt jwt) {
        UUID id = viewed(jwt, "PORTAL_VIEW_BILLS");
        return jdbc.sql("""
                select id, bill_number, finalized_at, total, paid, status from billing.bill
                where patient_id = ? and status in ('FINAL', 'PAID') order by finalized_at desc limit 100""").param(id)
                .query((rs, i) -> {
                    UUID bill = rs.getObject(1, UUID.class);
                    return new PortalBill(bill, rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getString(6),
                            jdbc.sql("select description, quantity, amount from billing.bill_item where bill_id = ? order by line_no").param(bill)
                                    .query((l, n) -> new PortalBillLine(l.getString(1), l.getInt(2), l.getBigDecimal(3))).list(),
                            jdbc.sql("select receipt_number, amount, mode, received_at from billing.payment where bill_id = ? order by received_at").param(bill)
                                    .query((l, n) -> new Receipt(l.getString(1), l.getBigDecimal(2), l.getString(3), l.getTimestamp(4).toInstant())).list());
                }).list();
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
