package com.medicore.hms.bloodbank;

import com.medicore.hms.clinical.EncounterDirectory;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Stock, requests, cross-match, issue, return and transfusion. Every safety rule is checked again at issue. */
@RestController
@RequestMapping("/api/v1/blood-bank")
@Tag(name = "Blood transfusion")
class TransfusionController {

    private static final Duration CROSSMATCH_VALID = Duration.ofHours(72);
    private static final Duration RETURN_WINDOW = Duration.ofMinutes(30);

    record BloodRequestBody(@NotNull UUID encounterId, @NotNull Blood.Component component, @Min(1) @Max(20) int units,
                            @NotNull @Pattern(regexp = "ROUTINE|URGENT") String urgency, @NotBlank @Size(max = 300) String reason) {}

    record CrossmatchBody(@NotNull UUID unitId, @NotNull Blood.Abo patientAbo, @NotNull Blood.Rh patientRh, @NotNull Boolean compatible) {}

    record BloodIssueBody(@NotNull UUID unitId, @NotBlank @Size(max = 120) String collectedBy) {}

    record BloodReturnBody(@NotNull Boolean sealIntact, @NotBlank @Size(max = 300) String reason) {}

    record TransfusionBody(@NotBlank @Size(max = 500) String note) {}

    record BloodReasonBody(@NotBlank @Size(max = 300) String reason) {}

    record BloodUnitView(UUID id, String unitNumber, Blood.Component component, String group, Instant expiresAt, String status, boolean expired) {}

    record CrossmatchView(String unitNumber, boolean compatible, String by, Instant at) {}

    record BloodRequestView(UUID id, String requestNumber, PatientService.PatientSummary patient, UUID encounterId, UUID facilityId,
                            Blood.Component component, int quantity, String urgency, String reason, String status, String requestedBy,
                            Instant requestedAt, String patientGroup, List<BloodUnitView> units, List<CrossmatchView> crossmatches) {}

    private record Request(UUID id, UUID patientId, UUID facilityId, Blood.Component component, int quantity, String status) {}

    private record Unit(UUID id, UUID facilityId, Blood.Component component, String abo, String rh, Instant expiresAt, String status,
                        UUID reservedFor) {}

    private final JdbcClient jdbc;
    private final EncounterDirectory encounters;
    private final PatientService patients;
    private final DocumentNumbers numbers;
    private final AuditSink audit;

    TransfusionController(JdbcClient jdbc, EncounterDirectory encounters, PatientService patients, DocumentNumbers numbers, AuditSink audit) {
        this.jdbc = jdbc;
        this.encounters = encounters;
        this.patients = patients;
        this.numbers = numbers;
        this.audit = audit;
    }

    @GetMapping("/units")
    @PreAuthorize("hasAuthority('bb.read')")
    List<BloodUnitView> stock(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "bb.read");
        return units("facility_id = ? and status not in ('TRANSFUSED', 'DISCARDED')", facilityId);
    }

    @PostMapping("/requests")
    @PreAuthorize("hasAuthority('bb.request')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    BloodRequestView request(@Valid @RequestBody BloodRequestBody req) {
        var visit = encounters.require(req.encounterId());
        FacilityScope.require(visit.facilityId(), "bb.request");
        patients.assertAccess(visit.patientId(), "BLOOD_REQUEST");
        if (!visit.open()) throw new ApiException(HttpStatus.CONFLICT, "ENCOUNTER_CLOSED", "The visit is closed");
        UUID id = Uuid7.next();
        jdbc.sql("""
                insert into bloodbank.request (id, request_number, patient_id, encounter_id, facility_id, component, quantity, urgency,
                    reason, status, requested_by_name) values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?)""")
                .params(id, numbers.next("BR"), visit.patientId(), visit.id(), visit.facilityId(), req.component().name(), req.units(),
                        req.urgency(), req.reason().trim(), CurrentUser.name()).update();
        return view(id);
    }

    @GetMapping("/requests")
    @PreAuthorize("hasAuthority('bb.read')")
    @Transactional
    List<BloodRequestView> requests(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) UUID encounterId) {
        List<UUID> ids;
        if (encounterId != null) {
            var visit = encounters.require(encounterId);
            FacilityScope.require(visit.facilityId(), "bb.read");
            patients.assertAccess(visit.patientId(), "BLOOD_LIST");
            ids = jdbc.sql("select id from bloodbank.request where encounter_id = ? order by requested_at desc").param(encounterId)
                    .query(UUID.class).list();
        } else {
            FacilityScope.require(facilityId, "bb.read");
            ids = jdbc.sql("select id from bloodbank.request where facility_id = ? and status <> 'CANCELLED' order by requested_at desc limit 100")
                    .param(facilityId).query(UUID.class).list();
        }
        List<BloodRequestView> views = ids.stream().map(this::view).toList();
        var hidden = patients.hiddenFromCurrentUser(views.stream().map(v -> v.patient().id()).toList());
        return views.stream().map(v -> !hidden.contains(v.patient().id()) ? v : new BloodRequestView(v.id(), v.requestNumber(), v.patient(),
                v.encounterId(), v.facilityId(), v.component(), v.quantity(), v.urgency(), "Restricted", v.status(), v.requestedBy(),
                v.requestedAt(), null, v.units(), List.of())).toList();
    }

    @GetMapping("/requests/{id}")
    @PreAuthorize("hasAuthority('bb.read')")
    @Transactional
    BloodRequestView get(@PathVariable UUID id) {
        open(id, "bb.read", "BLOOD_VIEW");
        return view(id);
    }

    @PostMapping("/requests/{id}/crossmatch")
    @PreAuthorize("hasAuthority('bb.issue')")
    @Transactional
    BloodRequestView crossmatch(@PathVariable UUID id, @Valid @RequestBody CrossmatchBody req) {
        Request r = open(id, "bb.issue", "BLOOD_CROSSMATCH");
        requireOpen(r);
        Unit unit = lock(req.unitId());
        usable(unit, r);
        // Compare with every earlier grouping of this patient: a difference usually means a mislabelled sample.
        boolean differs = jdbc.sql("""
                select count(*) from bloodbank.crossmatch c join bloodbank.request q on q.id = c.request_id
                where q.patient_id = ? and (c.patient_abo <> ? or c.patient_rh <> ?)""")
                .params(r.patientId(), req.patientAbo().name(), req.patientRh().name()).query(Long.class).single() > 0;
        if (differs) {
            throw new ApiException(HttpStatus.CONFLICT, "GROUP_MISMATCH", "This patient was grouped differently before. Take a new sample.");
        }
        requireCompatible(unit, r.component(), req.patientAbo(), req.patientRh());
        jdbc.sql("insert into bloodbank.crossmatch (id, request_id, unit_id, patient_abo, patient_rh, compatible, tested_by_name) values (?, ?, ?, ?, ?, ?, ?)")
                .params(Uuid7.next(), id, unit.id(), req.patientAbo().name(), req.patientRh().name(), req.compatible(), CurrentUser.name())
                .update();
        jdbc.sql("update bloodbank.unit set status = ?, reserved_for = ? where id = ?")
                .params(req.compatible() ? "RESERVED" : "AVAILABLE", req.compatible() ? id : null, unit.id()).update();
        return view(id);
    }

    @PostMapping("/requests/{id}/issue")
    @PreAuthorize("hasAuthority('bb.issue')")
    @Transactional
    BloodRequestView issue(@PathVariable UUID id, @Valid @RequestBody BloodIssueBody req) {
        Request r = open(id, "bb.issue", "BLOOD_ISSUE");
        Unit unit = lock(req.unitId()); // the second of two simultaneous issues waits here, then finds it gone
        usable(unit, r);
        requireOpen(r);
        var match = jdbc.sql("""
                select patient_abo, patient_rh, compatible, tested_at from bloodbank.crossmatch
                where request_id = ? and unit_id = ? order by tested_at desc limit 1""").params(id, unit.id())
                .query((rs, i) -> new Object[]{Blood.Abo.valueOf(rs.getString(1)), Blood.Rh.valueOf(rs.getString(2)), rs.getBoolean(3),
                        rs.getTimestamp(4).toInstant()}).optional();
        if (match.isEmpty() || !(boolean) match.get()[2] || ((Instant) match.get()[3]).isBefore(Instant.now().minus(CROSSMATCH_VALID))) {
            throw new ApiException(HttpStatus.CONFLICT, "CROSSMATCH_REQUIRED", "A compatible cross-match from the last 72 hours is needed");
        }
        requireCompatible(unit, r.component(), (Blood.Abo) match.get()[0], (Blood.Rh) match.get()[1]);
        jdbc.sql("insert into bloodbank.issue (id, request_id, unit_id, issued_by_name, collected_by) values (?, ?, ?, ?, ?)")
                .params(Uuid7.next(), id, unit.id(), CurrentUser.name(), req.collectedBy().trim()).update();
        jdbc.sql("update bloodbank.unit set status = 'ISSUED', reserved_for = ? where id = ?").params(id, unit.id()).update();
        settle(r);
        audit.recordPatient("BLOOD_ISSUED", r.patientId(), "SUCCESS", Map.of("unit", unit.id().toString()));
        return view(id);
    }

    @PostMapping("/requests/{id}/cancel")
    @PreAuthorize("hasAuthority('bb.request') or hasAuthority('bb.issue')")
    @Transactional
    BloodRequestView cancel(@PathVariable UUID id, @Valid @RequestBody BloodReasonBody req) {
        Request r = open(id, "bb.read", "BLOOD_CANCEL");
        FacilityScope.require(r.facilityId(), "bb.request", "bb.issue");
        requireOpen(r);
        jdbc.sql("update bloodbank.request set status = 'CANCELLED', reason = reason || ' · cancelled: ' || ? where id = ?")
                .params(req.reason().trim(), id).update();
        release(id);
        return view(id);
    }

    @PostMapping("/units/{id}/return")
    @PreAuthorize("hasAuthority('bb.issue')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void takeBack(@PathVariable UUID id, @Valid @RequestBody BloodReturnBody req) {
        Unit unit = lock(id);
        FacilityScope.require(unit.facilityId(), "bb.issue");
        Request r = issuedTo(unit);
        Instant issuedAt = jdbc.sql("select issued_at from bloodbank.issue where unit_id = ? and returned_at is null").param(id)
                .query((rs, i) -> rs.getTimestamp(1).toInstant()).single();
        boolean reusable = req.sealIntact() && issuedAt.isAfter(Instant.now().minus(RETURN_WINDOW)) && unit.expiresAt().isAfter(Instant.now());
        jdbc.sql("update bloodbank.issue set returned_at = now(), return_reason = ? where unit_id = ? and returned_at is null")
                .params(req.reason().trim(), id).update();
        jdbc.sql("update bloodbank.unit set status = ?, reserved_for = null, discard_reason = ? where id = ?")
                .params(reusable ? "AVAILABLE" : "DISCARDED", reusable ? null : "Returned late or with a broken seal", id).update();
        settle(r);
        audit.recordPatient("BLOOD_RETURNED", r.patientId(), "SUCCESS", Map.of("reusable", reusable));
    }

    @PostMapping("/units/{id}/transfused")
    @PreAuthorize("hasAuthority('bb.transfuse')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void transfused(@PathVariable UUID id, @Valid @RequestBody TransfusionBody req) {
        Unit unit = lock(id);
        FacilityScope.require(unit.facilityId(), "bb.transfuse");
        Request r = issuedTo(unit);
        patients.assertAccess(r.patientId(), "TRANSFUSION");
        jdbc.sql("update bloodbank.issue set transfused_at = now(), transfusion_note = ? where unit_id = ? and returned_at is null")
                .params(req.note().trim() + " (" + CurrentUser.name() + ")", id).update();
        jdbc.sql("update bloodbank.unit set status = 'TRANSFUSED' where id = ?").param(id).update();
        audit.recordPatient("BLOOD_TRANSFUSED", r.patientId(), "SUCCESS", Map.of("unit", id.toString()));
    }

    @PostMapping("/units/{id}/discard")
    @PreAuthorize("hasAuthority('bb.issue')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void discard(@PathVariable UUID id, @Valid @RequestBody BloodReasonBody req) {
        Unit unit = lock(id);
        FacilityScope.require(unit.facilityId(), "bb.issue");
        if (!List.of("QUARANTINE", "AVAILABLE", "RESERVED").contains(unit.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "This unit is no longer in stock");
        }
        jdbc.sql("update bloodbank.unit set status = 'DISCARDED', reserved_for = null, discard_reason = ? where id = ?")
                .params(req.reason().trim(), id).update();
        audit.record(null, "BLOOD_DISCARDED", "BloodUnit", id, "SUCCESS", null);
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private static void requireOpen(Request r) {
        if (!r.status().equals("OPEN")) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "The request is " + r.status().toLowerCase());
    }

    /** In this facility, of the component asked for, screened (in stock), free or held for this request, and in date. */
    private static void usable(Unit unit, Request r) {
        if (!unit.facilityId().equals(r.facilityId())) throw ApiException.notFound("Blood unit");
        if (unit.component() != r.component()) {
            throw new ApiException(HttpStatus.CONFLICT, "WRONG_COMPONENT", "The request is for " + r.component());
        }
        boolean free = unit.status().equals("AVAILABLE") || unit.status().equals("RESERVED") && r.id().equals(unit.reservedFor());
        if (!free) throw new ApiException(HttpStatus.CONFLICT, "UNIT_NOT_AVAILABLE", "This unit is " + unit.status().toLowerCase());
        if (!unit.expiresAt().isAfter(Instant.now())) throw new ApiException(HttpStatus.CONFLICT, "UNIT_EXPIRED", "This unit has expired");
    }

    private static void requireCompatible(Unit unit, Blood.Component component, Blood.Abo abo, Blood.Rh rh) {
        if (!Blood.compatible(component, Blood.Abo.valueOf(unit.abo()), Blood.Rh.valueOf(unit.rh()), abo, rh)) {
            throw new ApiException(HttpStatus.CONFLICT, "INCOMPATIBLE_GROUP",
                    "A " + Blood.label(unit.abo(), unit.rh()) + " unit must not be given to a " + Blood.label(abo.name(), rh.name()) + " patient");
        }
    }

    /** Fulfilled once enough units are out; open again if one comes back. Spare reservations are released. */
    private void settle(Request r) {
        long out = jdbc.sql("select count(*) from bloodbank.issue where request_id = ? and returned_at is null").param(r.id())
                .query(Long.class).single();
        jdbc.sql("update bloodbank.request set status = ? where id = ? and status <> 'CANCELLED'")
                .params(out >= r.quantity() ? "FULFILLED" : "OPEN", r.id()).update();
        if (out >= r.quantity()) release(r.id());
    }

    private void release(UUID requestId) {
        jdbc.sql("update bloodbank.unit set status = 'AVAILABLE', reserved_for = null where reserved_for = ? and status = 'RESERVED'")
                .param(requestId).update();
    }

    private Request issuedTo(Unit unit) {
        if (!unit.status().equals("ISSUED")) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "This unit is not out on a ward");
        return load(unit.reservedFor());
    }

    private Request open(UUID id, String permission, String action) {
        Request r = load(id);
        FacilityScope.require(r.facilityId(), permission);
        patients.assertAccess(r.patientId(), action);
        return r;
    }

    private Request load(UUID id) {
        return jdbc.sql("select id, patient_id, facility_id, component, quantity, status from bloodbank.request where id = ? for update")
                .param(id).query((rs, i) -> new Request(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        Blood.Component.valueOf(rs.getString(4)), rs.getInt(5), rs.getString(6)))
                .optional().orElseThrow(() -> ApiException.notFound("Blood request"));
    }

    private Unit lock(UUID id) {
        return jdbc.sql("select id, facility_id, component, abo, rh, expires_at, status, reserved_for from bloodbank.unit where id = ? for update")
                .param(id).query((rs, i) -> new Unit(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        Blood.Component.valueOf(rs.getString(3)), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(),
                        rs.getString(7), rs.getObject(8, UUID.class)))
                .optional().orElseThrow(() -> ApiException.notFound("Blood unit"));
    }

    private List<BloodUnitView> units(String where, UUID value) {
        return jdbc.sql("select id, unit_number, component, abo, rh, expires_at, status from bloodbank.unit where " + where
                        + " order by component, expires_at").param(value)
                .query((rs, i) -> {
                    Instant expires = rs.getTimestamp("expires_at").toInstant();
                    return new BloodUnitView(rs.getObject("id", UUID.class), rs.getString("unit_number"),
                            Blood.Component.valueOf(rs.getString("component")), Blood.label(rs.getString("abo"), rs.getString("rh")),
                            expires, rs.getString("status"), !expires.isAfter(Instant.now()));
                }).list();
    }

    private BloodRequestView view(UUID id) {
        List<CrossmatchView> matches = jdbc.sql("""
                select u.unit_number, c.compatible, c.tested_by_name, c.tested_at from bloodbank.crossmatch c
                join bloodbank.unit u on u.id = c.unit_id where c.request_id = ? order by c.tested_at""").param(id)
                .query((rs, i) -> new CrossmatchView(rs.getString(1), rs.getBoolean(2), rs.getString(3), rs.getTimestamp(4).toInstant())).list();
        return jdbc.sql("""
                select q.*, (select case when c.patient_rh = 'POSITIVE' then c.patient_abo || '+' else c.patient_abo || '-' end
                             from bloodbank.crossmatch c join bloodbank.request o on o.id = c.request_id
                             where o.patient_id = q.patient_id order by c.tested_at desc limit 1) as patient_group
                from bloodbank.request q where q.id = ?""").param(id)
                .query((rs, i) -> {
                    UUID patient = rs.getObject("patient_id", UUID.class);
                    return new BloodRequestView(id, rs.getString("request_number"), patients.summaries(List.of(patient)).get(patient),
                            rs.getObject("encounter_id", UUID.class), rs.getObject("facility_id", UUID.class),
                            Blood.Component.valueOf(rs.getString("component")), rs.getInt("quantity"), rs.getString("urgency"),
                            rs.getString("reason"), rs.getString("status"), rs.getString("requested_by_name"),
                            rs.getTimestamp("requested_at").toInstant(), rs.getString("patient_group"),
                            units("reserved_for = ?", id), matches);
                }).single();
    }
}
