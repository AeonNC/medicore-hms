package com.medicore.hms.privacy;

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

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * The register of personal data breaches. The Data Protection Board and the people affected have to be told, and the
 * deadline runs from discovery: the screen shows what is overdue. Telling people is done by hand and recorded here.
 */
@RestController
@RequestMapping("/api/v1/privacy/incidents")
@Tag(name = "Data breaches")
class BreachController {

    record IncidentInput(@NotBlank @Size(max = 2000) String description, @NotNull Instant detectedAt,
                         @NotNull @Size(max = 20) List<@NotBlank @Size(max = 40) String> dataKinds, @Min(0) Integer peopleAffected, boolean contained) {}

    record AssessInput(boolean noticeRequired, @Size(max = 1000) String reason, @Min(0) Integer peopleAffected) {}

    record CloseInput(@Size(max = 1000) String note) {}

    record IncidentView(UUID id, Instant detectedAt, Instant reportedAt, String description, List<String> dataKinds, Integer peopleAffected,
                        boolean contained, String status, Boolean noticeRequired, String noticeReason, Instant boardNotifiedAt,
                        Instant peopleNotifiedAt, Instant noticeDeadline, boolean overdue, String closeNote, String reportedBy) {}

    private static final String INCIDENT = """
            select id, detected_at, reported_at, description, data_kinds, people_affected, contained, status, notice_required, notice_reason,
                   board_notified_at, people_notified_at, close_note, reported_by_name from privacy.incident\s""";

    private final JdbcClient jdbc;
    private final AuditSink audit;
    private final Duration deadline;

    BreachController(JdbcClient jdbc, AuditSink audit, @Value("${medicore.privacy.breach-notice-hours:72}") int hours) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.deadline = Duration.ofHours(hours);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('privacy.manage')")
    List<IncidentView> list() {
        FacilityScope.require(null, "privacy.manage");
        return jdbc.sql(INCIDENT + "order by status = 'CLOSED', detected_at desc limit 200").query((rs, i) -> view(rs)).list();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('privacy.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    IncidentView report(@Valid @RequestBody IncidentInput req) {
        FacilityScope.require(null, "privacy.manage");
        if (req.detectedAt().isAfter(Instant.now().plusSeconds(60))) throw new ApiException(HttpStatus.BAD_REQUEST, "FUTURE_DATE", "It cannot have been found in the future");
        UUID id = Uuid7.next();
        jdbc.sql("""
                insert into privacy.incident (id, detected_at, description, data_kinds, people_affected, contained, reported_by_name)
                values (?, ?, ?, ?::text[], ?, ?, ?)""")
                .params(id, Timestamp.from(req.detectedAt()), req.description().trim(), pgArray(req.dataKinds()), req.peopleAffected(), req.contained(),
                        CurrentUser.name()).update();
        audit.record("BREACH_REPORTED", "Incident", id);
        return find(id);
    }

    /** Decides whether the Board and the people must be told. Not telling needs a written reason. */
    @PostMapping("/{id}/assess")
    @PreAuthorize("hasAuthority('privacy.manage')")
    @Transactional
    IncidentView assess(@PathVariable UUID id, @Valid @RequestBody AssessInput req) {
        FacilityScope.require(null, "privacy.manage");
        String status = lock(id);
        if (status.equals("CLOSED")) throw closed();
        if (!req.noticeRequired() && (req.reason() == null || req.reason().isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REASON_REQUIRED", "Say why nobody needs to be told");
        }
        jdbc.sql("""
                update privacy.incident set status = 'ASSESSED', notice_required = ?, notice_reason = ?,
                    people_affected = coalesce(?, people_affected) where id = ?""")
                .params(req.noticeRequired(), req.reason() == null || req.reason().isBlank() ? null : req.reason().trim(), req.peopleAffected(), id).update();
        audit.record("BREACH_ASSESSED", "Incident", id);
        return find(id);
    }

    @PostMapping("/{id}/notify-board")
    @PreAuthorize("hasAuthority('privacy.manage')")
    @Transactional
    IncidentView notifyBoard(@PathVariable UUID id) {
        return noticed(id, "board_notified_at", "BREACH_BOARD_NOTIFIED");
    }

    @PostMapping("/{id}/notify-people")
    @PreAuthorize("hasAuthority('privacy.manage')")
    @Transactional
    IncidentView notifyPeople(@PathVariable UUID id) {
        return noticed(id, "people_notified_at", "BREACH_PEOPLE_NOTIFIED");
    }

    @PostMapping("/{id}/close")
    @PreAuthorize("hasAuthority('privacy.manage')")
    @Transactional
    IncidentView close(@PathVariable UUID id, @Valid @RequestBody CloseInput req) {
        FacilityScope.require(null, "privacy.manage");
        String status = lock(id);
        if (status.equals("CLOSED")) throw closed();
        if (status.equals("REPORTED")) throw notAssessed();
        var row = jdbc.sql("select notice_required, board_notified_at is not null, people_notified_at is not null from privacy.incident where id = ?")
                .param(id).query((rs, i) -> new boolean[]{rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3)}).single();
        if (row[0] && !(row[1] && row[2])) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTICES_MISSING", "Record that both the Board and the people affected were told");
        }
        jdbc.sql("update privacy.incident set status = 'CLOSED', closed_at = now(), close_note = ? where id = ?")
                .params(req.note() == null || req.note().isBlank() ? null : req.note().trim(), id).update();
        audit.record("BREACH_CLOSED", "Incident", id);
        return find(id);
    }

    private IncidentView noticed(UUID id, String column, String action) {
        FacilityScope.require(null, "privacy.manage");
        String status = lock(id);
        if (status.equals("CLOSED")) throw closed();
        if (status.equals("REPORTED")) throw notAssessed();
        Boolean required = jdbc.sql("select notice_required from privacy.incident where id = ?").param(id).query(Boolean.class).single();
        if (!required) throw new ApiException(HttpStatus.CONFLICT, "NOTICE_NOT_REQUIRED", "This incident was assessed as needing no notice");
        // The column comes from the two fixed calls above, never from the request.
        jdbc.sql("update privacy.incident set " + column + " = coalesce(" + column + ", now()) where id = ?").param(id).update();
        audit.record(action, "Incident", id);
        return find(id);
    }

    private String lock(UUID id) {
        return jdbc.sql("select status from privacy.incident where id = ? for update").param(id).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Incident"));
    }

    private static ApiException closed() {
        return new ApiException(HttpStatus.CONFLICT, "ALREADY_CLOSED", "This incident is closed");
    }

    private static ApiException notAssessed() {
        return new ApiException(HttpStatus.CONFLICT, "NOT_ASSESSED", "Assess the incident first");
    }

    private static String pgArray(List<String> values) {
        return "{" + String.join(",", values.stream().map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").toList()) + "}";
    }

    private IncidentView find(UUID id) {
        return jdbc.sql(INCIDENT + "where id = ?").param(id).query((rs, i) -> view(rs)).single();
    }

    private IncidentView view(ResultSet rs) throws SQLException {
        Instant detected = rs.getTimestamp(2).toInstant();
        Instant board = rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant();
        Instant people = rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant();
        String status = rs.getString(8);
        Boolean required = (Boolean) rs.getObject(9);
        Instant limit = detected.plus(deadline);
        // Not yet assessed counts as needing notice: the clock is running until someone decides it does not.
        boolean owed = !status.equals("CLOSED") && (required == null || required) && !(board != null && people != null);
        java.sql.Array tags = rs.getArray(5);
        List<String> kinds = tags == null ? List.of() : Arrays.stream((String[]) tags.getArray()).toList();
        return new IncidentView(rs.getObject(1, UUID.class), detected, rs.getTimestamp(3).toInstant(), rs.getString(4), kinds,
                (Integer) rs.getObject(6), rs.getBoolean(7), status, required, rs.getString(10), board, people, limit,
                owed && Instant.now().isAfter(limit), rs.getString(13), rs.getString(14));
    }

}
