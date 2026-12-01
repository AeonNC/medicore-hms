package com.medicore.hms.records;

import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Birth and death records: drafted, then verified and numbered by a second person. Nothing is deleted; a registered
 * record is corrected by registering a new one that supersedes it.
 */
@RestController
@RequestMapping("/api/v1/records")
@Tag(name = "Birth and death records")
class RecordsController {

    record BirthDetails(@Size(max = 120) String childName, @NotNull @Pattern(regexp = "MALE|FEMALE|OTHER") String sex,
                        @NotNull LocalDateTime bornAt, @NotBlank @Size(max = 120) String place,
                        @NotBlank @Size(max = 120) String motherName, @Min(10) @Max(70) Integer motherAgeYears,
                        @Size(max = 120) String fatherName, @NotBlank @Size(max = 300) String address,
                        @Min(200) @Max(8000) Integer weightGrams,
                        @NotNull @Pattern(regexp = "NORMAL|CAESAREAN|ASSISTED") String deliveryType,
                        @NotBlank @Size(max = 120) String attendedBy) {}

    record DeathDetails(@NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "MALE|FEMALE|OTHER") String sex,
                        @NotNull @Min(0) @Max(130) Integer ageYears, @NotNull LocalDateTime diedAt,
                        @NotBlank @Size(max = 120) String place, @NotBlank @Size(max = 300) String causeImmediate,
                        @Size(max = 300) String causeUnderlying,
                        @NotNull @Pattern(regexp = "NATURAL|ACCIDENT|SUICIDE|HOMICIDE|PENDING") String manner,
                        @Size(max = 120) String relativeName, @NotBlank @Size(max = 300) String address,
                        @NotBlank @Size(max = 120) String certifiedBy) {}

    record RecordRequest(@NotNull UUID facilityId, @NotNull @Pattern(regexp = "BIRTH|DEATH") String kind, UUID patientId,
                         @Valid BirthDetails birth, @Valid DeathDetails death) {}

    record RecordReasonRequest(@NotBlank @Size(max = 300) String reason) {}

    /** @param withheld linked to a restricted patient record: the details are left out */
    record RecordView(UUID id, String kind, String status, String number, UUID patientId, BirthDetails birth, DeathDetails death,
                      String correctsNumber, String correctionReason, String cancelReason, String enteredBy, String verifiedBy,
                      Instant registeredAt, boolean withheld) {}

    private record VitalEntry(UUID id, UUID facilityId, String kind, String status, UUID patientId, String details, UUID correctsId,
                         UUID enteredBy) {}

    private static final String VIEW = """
            select e.id, e.kind, e.status, e.number, e.patient_id, e.details::text, o.number, e.correction_reason, e.cancel_reason,
                   e.entered_by_name, e.verified_by_name, e.registered_at
            from registry.event e left join registry.event o on o.id = e.corrects_id\s""";

    private final JdbcClient jdbc;
    private final PatientService patients;
    private final DocumentNumbers numbers;
    private final AuditSink audit;
    private final JsonMapper json;
    private final ZoneId zone;

    RecordsController(JdbcClient jdbc, PatientService patients, DocumentNumbers numbers, AuditSink audit, JsonMapper json,
                      @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.patients = patients;
        this.numbers = numbers;
        this.audit = audit;
        this.json = json;
        this.zone = ZoneId.of(zone);
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('records.write', 'records.verify')")
    @Transactional(readOnly = true)
    List<RecordView> list(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "records.write", "records.verify");
        List<RecordView> found = jdbc.sql(VIEW + "where e.facility_id = ? order by e.entered_at desc limit 200").param(facilityId)
                .query((rs, i) -> view(rs)).list();
        var hidden = patients.hiddenFromCurrentUser(found.stream().map(RecordView::patientId).filter(Objects::nonNull).toList());
        return found.stream().map(v -> v.patientId() != null && hidden.contains(v.patientId()) ? withhold(v) : v).toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('records.write', 'records.verify')")
    @Transactional
    RecordView get(@PathVariable UUID id) {
        open(id, "RECORD_VIEW", "records.write", "records.verify");
        return find(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('records.write')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    RecordView create(@Valid @RequestBody RecordRequest req) {
        FacilityScope.require(req.facilityId(), "records.write");
        if (req.patientId() != null) patients.assertAccess(req.patientId(), "RECORD_DRAFT");
        String details = details(req.kind(), req);
        UUID id = Uuid7.next();
        jdbc.sql("""
                insert into registry.event (id, facility_id, kind, patient_id, details, entered_by, entered_by_name)
                values (?, ?, ?, ?, ?::jsonb, ?, ?)""")
                .params(id, req.facilityId(), req.kind(), req.patientId(), details, user(), CurrentUser.name()).update();
        audit.record("RECORD_DRAFTED", "VitalEvent", id);
        return find(id);
    }

    /** Whoever changes a draft becomes its author, so they cannot then verify it. */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('records.write')")
    @Transactional
    RecordView change(@PathVariable UUID id, @Valid @RequestBody RecordRequest req) {
        VitalEntry entry = draft(id, "RECORD_DRAFT", "records.write");
        UUID patient = req.patientId() != null ? req.patientId() : entry.patientId();
        if (req.patientId() != null) patients.assertAccess(req.patientId(), "RECORD_DRAFT");
        jdbc.sql("update registry.event set details = ?::jsonb, patient_id = ?, entered_by = ?, entered_by_name = ? where id = ?")
                .params(details(entry.kind(), req), patient, user(), CurrentUser.name(), id).update();
        audit.record("RECORD_CHANGED", "VitalEvent", id);
        return find(id);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('records.write')")
    @Transactional
    RecordView cancel(@PathVariable UUID id, @Valid @RequestBody RecordReasonRequest req) {
        draft(id, "RECORD_CANCEL", "records.write");
        jdbc.sql("update registry.event set status = 'CANCELLED', cancel_reason = ? where id = ?").params(req.reason().trim(), id).update();
        audit.record("RECORD_CANCELLED", "VitalEvent", id);
        return find(id);
    }

    @PostMapping("/{id}/corrections")
    @PreAuthorize("hasAuthority('records.write')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    RecordView correct(@PathVariable UUID id, @Valid @RequestBody RecordReasonRequest req) {
        VitalEntry original = open(id, "RECORD_CORRECT", "records.write");
        if (!original.status().equals("REGISTERED")) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_REGISTERED", "Only a registered record is corrected; change a draft instead");
        }
        UUID correction = Uuid7.next();
        int added = jdbc.sql("""
                insert into registry.event (id, facility_id, kind, patient_id, details, corrects_id, correction_reason, entered_by,
                                            entered_by_name)
                values (?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                on conflict (corrects_id) where status = 'DRAFT' do nothing""")
                .params(correction, original.facilityId(), original.kind(), original.patientId(), original.details(), id,
                        req.reason().trim(), user(), CurrentUser.name()).update();
        if (added == 0) throw new ApiException(HttpStatus.CONFLICT, "CORRECTION_OPEN", "A correction of this record is already waiting");
        audit.record("RECORD_CORRECTION_STARTED", "VitalEvent", correction);
        return find(correction);
    }

    /** Takes the next number in the same transaction, so a refused registration leaves no gap. */
    @PostMapping("/{id}/register")
    @PreAuthorize("hasAuthority('records.verify')")
    @Transactional
    RecordView register(@PathVariable UUID id) {
        VitalEntry entry = draft(id, "RECORD_REGISTER", "records.verify");
        if (entry.enteredBy().equals(user())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWN_ENTRY", "Someone else must verify what you entered");
        }
        if (entry.correctsId() != null) {
            int replaced = jdbc.sql("update registry.event set status = 'SUPERSEDED' where id = ? and status = 'REGISTERED'")
                    .param(entry.correctsId()).update();
            if (replaced == 0) throw new ApiException(HttpStatus.CONFLICT, "NOT_REGISTERED", "The record being corrected has changed");
        }
        if (entry.kind().equals("DEATH") && entry.patientId() != null) {
            boolean exists = jdbc.sql("""
                    select exists (select 1 from registry.event where patient_id = ? and kind = 'DEATH' and status = 'REGISTERED')""")
                    .param(entry.patientId()).query(Boolean.class).single();
            if (exists) {
                throw new ApiException(HttpStatus.CONFLICT, "DEATH_ALREADY_REGISTERED",
                        "A death is already registered for this patient; correct that record instead");
            }
        }
        String number = numbers.next(entry.kind().equals("BIRTH") ? "BR" : "DR");
        jdbc.sql("update registry.event set status = 'REGISTERED', number = ?, verified_by_name = ?, registered_at = ? where id = ?")
                .params(number, CurrentUser.name(), Timestamp.from(Instant.now()), id).update();
        audit.record("RECORD_REGISTERED", "VitalEvent", id);
        return find(id);
    }

    private String details(String kind, RecordRequest req) {
        boolean birth = kind.equals("BIRTH");
        Object details = birth ? req.birth() : req.death();
        if (details == null) throw new ApiException(HttpStatus.BAD_REQUEST, "DETAILS_REQUIRED", "Fill in the details of the event");
        LocalDateTime when = birth ? req.birth().bornAt() : req.death().diedAt();
        if (when.atZone(zone).toInstant().isAfter(Instant.now())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FUTURE_DATE", "The date and time cannot be in the future");
        }
        return json.writeValueAsString(details);
    }

    private VitalEntry open(UUID id, String action, String... permissions) {
        VitalEntry entry = jdbc.sql("""
                        select id, facility_id, kind, status, patient_id, details::text, corrects_id, entered_by
                        from registry.event where id = ? for update""").param(id)
                .query((rs, i) -> new VitalEntry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                        rs.getObject(5, UUID.class), rs.getString(6), rs.getObject(7, UUID.class), rs.getObject(8, UUID.class)))
                .optional().orElseThrow(() -> ApiException.notFound("Record"));
        FacilityScope.require(entry.facilityId(), permissions);
        if (entry.patientId() != null) patients.assertAccess(entry.patientId(), action);
        return entry;
    }

    private VitalEntry draft(UUID id, String action, String permission) {
        VitalEntry entry = open(id, action, permission);
        if (!entry.status().equals("DRAFT")) throw new ApiException(HttpStatus.CONFLICT, "NOT_DRAFT", "This record can no longer change");
        return entry;
    }

    private static UUID user() {
        return CurrentUser.id().orElseThrow();
    }

    private RecordView find(UUID id) {
        return jdbc.sql(VIEW + "where e.id = ?").param(id).query((rs, i) -> view(rs)).single();
    }

    private RecordView view(ResultSet rs) throws SQLException {
        String kind = rs.getString(2), details = rs.getString(6);
        Timestamp registered = rs.getTimestamp(12);
        return new RecordView(rs.getObject(1, UUID.class), kind, rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class),
                kind.equals("BIRTH") ? json.readValue(details, BirthDetails.class) : null,
                kind.equals("DEATH") ? json.readValue(details, DeathDetails.class) : null,
                rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11),
                registered == null ? null : registered.toInstant(), false);
    }

    private static RecordView withhold(RecordView v) {
        return new RecordView(v.id(), v.kind(), v.status(), v.number(), v.patientId(), null, null, v.correctsNumber(), null, null,
                v.enteredBy(), v.verifiedBy(), v.registeredAt(), true);
    }
}
