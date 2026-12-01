package com.medicore.hms.privacy;

import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import com.medicore.hms.portal.PortalRecords;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Patients' requests about their data: see it, correct it, erase it, withdraw consent, or complain. The officer logs and
 * handles each by hand; this keeps the due date and does the two things that are worth automating.
 */
@RestController
@RequestMapping("/api/v1/privacy/requests")
@Tag(name = "Privacy requests")
class PrivacyRequestController {

    record PrivacyRequestInput(UUID patientId, @NotNull @Pattern(regexp = "ACCESS|CORRECTION|ERASURE|WITHDRAWAL|COMPLAINT") String kind,
                               LocalDate receivedOn, @Size(max = 1000) String details) {}

    record PrivacyStatusInput(@NotNull @Pattern(regexp = "IN_PROGRESS|COMPLETED|REFUSED") String status, @Size(max = 1000) String note) {}

    record PrivacyRequestView(UUID id, UUID patientId, String mrn, String patientName, String kind, LocalDate receivedOn, LocalDate dueOn,
                              boolean overdue, String details, String status, String outcomeNote, String handledBy) {}

    record ErasureResult(boolean restricted, int messagesRemoved, boolean portalAccessRemoved) {}

    private static final String REQUEST = """
            select r.id, r.patient_id, p.mrn, case when p.restricted then 'Restricted record' else p.given_name || coalesce(' ' || p.family_name, '') end,
                   r.kind, r.received_on, r.due_on, r.details, r.status, r.outcome_note, r.handled_by_name
            from privacy.request r left join patient.patient p on p.id = r.patient_id\s""";

    private final JdbcClient jdbc;
    private final PatientService patients;
    private final PortalRecords records;
    private final AuditSink audit;
    private final ZoneId zone;
    private final int days;

    PrivacyRequestController(JdbcClient jdbc, PatientService patients, PortalRecords records, AuditSink audit,
                             @Value("${medicore.timezone}") String zone, @Value("${medicore.privacy.request-days:30}") int days) {
        this.jdbc = jdbc;
        this.patients = patients;
        this.records = records;
        this.audit = audit;
        this.zone = ZoneId.of(zone);
        this.days = days;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('privacy.manage')")
    List<PrivacyRequestView> list() {
        FacilityScope.require(null, "privacy.manage");
        return jdbc.sql(REQUEST + "order by r.status in ('COMPLETED', 'REFUSED'), r.due_on limit 200").query((rs, i) -> view(rs)).list();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('privacy.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    PrivacyRequestView log(@Valid @RequestBody PrivacyRequestInput req) {
        FacilityScope.require(null, "privacy.manage");
        if (req.patientId() != null && !jdbc.sql("select exists (select 1 from patient.patient where id = ? and deleted_at is null)")
                .param(req.patientId()).query(Boolean.class).single()) throw ApiException.notFound("Patient");
        LocalDate received = req.receivedOn() != null ? req.receivedOn() : LocalDate.now(zone);
        if (received.isAfter(LocalDate.now(zone))) throw new ApiException(HttpStatus.BAD_REQUEST, "FUTURE_DATE", "The request cannot be received in the future");
        UUID id = Uuid7.next();
        jdbc.sql("insert into privacy.request (id, patient_id, kind, received_on, due_on, details, logged_by_name) values (?, ?, ?, ?, ?, ?, ?)")
                .params(id, req.patientId(), req.kind(), received, received.plusDays(days),
                        req.details() == null || req.details().isBlank() ? null : req.details().trim(), CurrentUser.name()).update();
        audit.record("PRIVACY_REQUEST_LOGGED", "PrivacyRequest", id);
        return find(id);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('privacy.manage')")
    @Transactional
    PrivacyRequestView status(@PathVariable UUID id, @Valid @RequestBody PrivacyStatusInput req) {
        FacilityScope.require(null, "privacy.manage");
        String current = jdbc.sql("select status from privacy.request where id = ? for update").param(id).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Request"));
        if (current.equals("COMPLETED") || current.equals("REFUSED")) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLOSED", "This request is already closed");
        }
        boolean closing = !req.status().equals("IN_PROGRESS");
        if (closing && (req.note() == null || req.note().isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOTE_REQUIRED", "Say what was done, or why the request was refused");
        }
        jdbc.sql("""
                update privacy.request set status = ?, outcome_note = coalesce(?, outcome_note), handled_by_name = ?,
                    closed_at = case when ? then now() end where id = ?""")
                .params(req.status(), req.note() == null || req.note().isBlank() ? null : req.note().trim(), CurrentUser.name(), closing, id).update();
        audit.record("PRIVACY_REQUEST_" + req.status(), "PrivacyRequest", id);
        return find(id);
    }

    /**
     * The patient's own data as one file: what the portal would show them plus their details, choices and a list of when and
     * what kind of access happened. Staff names are left out of the access list: they are other people's data.
     */
    @GetMapping("/{id}/export")
    @PreAuthorize("hasAuthority('privacy.manage')")
    @Transactional
    Map<String, Object> export(@PathVariable UUID id) {
        FacilityScope.require(null, "privacy.manage");
        UUID patient = patientOf(id, "ACCESS", "NOT_AN_ACCESS_REQUEST");
        patients.assertAccess(patient, "PRIVACY_EXPORT"); // restricted records need break-glass, and this is audited
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("generatedAt", Instant.now().toString());
        jdbc.sql("""
                select mrn, given_name, family_name, sex, date_of_birth, address_line, city, state, pincode, created_at from patient.patient where id = ?""")
                .param(patient).query(rs -> {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("mrn", rs.getString(1));
            details.put("givenName", rs.getString(2));
            details.put("familyName", rs.getString(3));
            details.put("sex", rs.getString(4));
            details.put("dateOfBirth", rs.getString(5));
            details.put("address", java.util.stream.Stream.of(rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9))
                    .filter(Objects::nonNull).toList());
            details.put("registeredAt", rs.getTimestamp(10).toInstant().toString());
            var contact = patients.contact(patient);
            details.put("phone", contact.phone());
            details.put("email", contact.email());
            details.put("identifiersOnFile", jdbc.sql("select type from patient.patient_identifier where patient_id = ?").param(patient)
                    .query(String.class).list());
            bundle.put("patient", details);
        });
        bundle.put("allergies", jdbc.sql("select substance, category, severity, reaction, active from patient.allergy where patient_id = ? and deleted_at is null")
                .param(patient).query((rs, i) -> orderedMap("substance", rs.getString(1), "category", rs.getString(2), "severity", rs.getString(3),
                        "reaction", rs.getString(4), "active", rs.getBoolean(5))).list());
        bundle.put("consents", jdbc.sql("select purpose, granted, withdrawn_at, created_at, evidence from patient.consent where patient_id = ? and deleted_at is null order by created_at")
                .param(patient).query((rs, i) -> orderedMap("purpose", rs.getString(1), "granted", rs.getBoolean(2),
                        "withdrawnAt", rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant().toString(),
                        "recordedAt", rs.getTimestamp(4).toInstant().toString(), "how", rs.getString(5))).list());
        bundle.put("appointments", records.appointments(patient));
        bundle.put("reports", records.reports(patient));
        bundle.put("bills", records.bills(patient));
        bundle.put("accessHistory", jdbc.sql("select occurred_at, action, outcome from audit.audit_log where patient_id = ? order by seq desc limit 500")
                .param(patient).query((rs, i) -> orderedMap("at", rs.getTimestamp(1).toInstant().toString(), "kind", rs.getString(2),
                        "outcome", rs.getString(3))).list());
        return bundle;
    }

    /**
     * Erasure of a medical record is not allowed while it must be kept, so it becomes restriction: the record is closed to
     * ordinary access, and what is not medical (portal access, recorded messages) is removed. The officer decides whether
     * more can go and records it when closing the request.
     */
    @PostMapping("/{id}/restrict")
    @PreAuthorize("hasAuthority('privacy.manage')")
    @Transactional
    ErasureResult restrict(@PathVariable UUID id) {
        FacilityScope.require(null, "privacy.manage");
        UUID patient = patientOf(id, "ERASURE", "NOT_AN_ERASURE_REQUEST");
        jdbc.sql("update patient.patient set restricted = true, version = version + 1 where id = ?").param(patient).update();
        int messages = jdbc.sql("delete from integration.message where patient_id = ?").param(patient).update();
        jdbc.sql("delete from portal.code where patient_id = ?").param(patient).update();
        boolean portal = jdbc.sql("delete from portal.account where patient_id = ?").param(patient).update() > 0;
        audit.recordPatient("PRIVACY_RECORD_RESTRICTED", patient, "SUCCESS", Map.of("request", id.toString()));
        return new ErasureResult(true, messages, portal);
    }

    private UUID patientOf(UUID id, String kind, String code) {
        var row = jdbc.sql("select patient_id, kind from privacy.request where id = ?").param(id)
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}).optional().orElseThrow(() -> ApiException.notFound("Request"));
        if (!row[1].equals(kind)) throw new ApiException(HttpStatus.CONFLICT, code, "This is not a request of that kind");
        if (row[0] == null) throw new ApiException(HttpStatus.CONFLICT, "NO_PATIENT", "Link the request to a patient first");
        return (UUID) row[0];
    }

    private PrivacyRequestView find(UUID id) {
        return jdbc.sql(REQUEST + "where r.id = ?").param(id).query((rs, i) -> view(rs)).single();
    }

    private PrivacyRequestView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        LocalDate due = rs.getObject(7, LocalDate.class);
        String status = rs.getString(9);
        return new PrivacyRequestView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getObject(6, LocalDate.class), due, due.isBefore(LocalDate.now(zone)) && (status.equals("RECEIVED") || status.equals("IN_PROGRESS")),
                rs.getString(8), status, rs.getString(10), rs.getString(11));
    }

    private static Map<String, Object> orderedMap(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }
}
