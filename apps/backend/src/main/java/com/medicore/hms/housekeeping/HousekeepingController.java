package com.medicore.hms.housekeeping;

import com.medicore.hms.organization.BedDirectory;
import com.medicore.hms.platform.*;
import com.medicore.hms.workforce.StaffDirectory;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Cleaning tasks. The database raises one when a bed goes to cleaning; finishing it frees the bed. */
@RestController
@RequestMapping("/api/v1/housekeeping/tasks")
@Tag(name = "Housekeeping")
class HousekeepingController {

    record TaskAssignRequest(@NotNull UUID staffId) {}

    record HousekeepingTaskView(UUID id, String wardName, String bedCode, String status, String assignedTo, Instant raisedAt,
                                String doneBy, Instant doneAt) {}

    private record Task(UUID id, UUID bedId, UUID facilityId, String status) {}

    private static final String TASK = """
            select id, bed_id, status, assigned_name, raised_at, done_by_name, done_at from housekeeping.task\s""";

    private final JdbcClient jdbc;
    private final BedDirectory beds;
    private final StaffDirectory staff;
    private final AuditSink audit;

    HousekeepingController(JdbcClient jdbc, BedDirectory beds, StaffDirectory staff, AuditSink audit) {
        this.jdbc = jdbc;
        this.beds = beds;
        this.staff = staff;
        this.audit = audit;
    }

    /** What is waiting, followed by what was finished in the last day. */
    @GetMapping
    @PreAuthorize("hasAuthority('hk.manage')")
    @Transactional(readOnly = true)
    List<HousekeepingTaskView> list(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "hk.manage");
        return jdbc.sql(TASK + """
                        where facility_id = ? and (status in ('OPEN', 'ASSIGNED') or done_at > now() - interval '1 day')
                        order by status not in ('OPEN', 'ASSIGNED'), raised_at""")
                .param(facilityId).query((rs, i) -> view(rs)).list();
    }

    @PostMapping("/{id}/assign")
    @PreAuthorize("hasAuthority('hk.manage')")
    @Transactional
    HousekeepingTaskView assign(@PathVariable UUID id, @Valid @RequestBody TaskAssignRequest req) {
        Task task = open(id);
        var person = staff.find(req.staffId()).orElseThrow(() -> ApiException.notFound("Staff member"));
        if (!person.facilityId().equals(task.facilityId()) || !person.active()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_FACILITY", "Choose someone working at this facility");
        }
        jdbc.sql("update housekeeping.task set status = 'ASSIGNED', assigned_to = ?, assigned_name = ? where id = ?")
                .params(person.id(), person.fullName(), id).update();
        return find(id);
    }

    @PostMapping("/{id}/done")
    @PreAuthorize("hasAuthority('hk.manage')")
    @Transactional
    HousekeepingTaskView done(@PathVariable UUID id) {
        Task task = open(id);
        jdbc.sql("update housekeeping.task set status = 'DONE', done_at = ?, done_by_name = ? where id = ?")
                .params(Timestamp.from(Instant.now()), CurrentUser.name(), id).update();
        beds.cleaned(task.bedId());
        audit.record("BED_CLEANED", "Bed", task.bedId());
        return find(id);
    }

    /** The task, locked, if the caller may act on it and it is still waiting. */
    private Task open(UUID id) {
        Task task = jdbc.sql("select id, bed_id, facility_id, status from housekeeping.task where id = ? for update").param(id)
                .query((rs, i) -> new Task(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getString(4))).optional().orElseThrow(() -> ApiException.notFound("Task"));
        FacilityScope.require(task.facilityId(), "hk.manage");
        if (!task.status().equals("OPEN") && !task.status().equals("ASSIGNED")) {
            throw new ApiException(HttpStatus.CONFLICT, "TASK_CLOSED", "This task is already finished");
        }
        return task;
    }

    private HousekeepingTaskView find(UUID id) {
        return jdbc.sql(TASK + "where id = ?").param(id).query((rs, i) -> view(rs)).single();
    }

    private HousekeepingTaskView view(ResultSet rs) throws SQLException {
        var place = beds.place(rs.getObject(2, UUID.class));
        Timestamp done = rs.getTimestamp(7);
        return new HousekeepingTaskView(rs.getObject(1, UUID.class), place.wardName(), place.bedCode(), rs.getString(3), rs.getString(4),
                rs.getTimestamp(5).toInstant(), rs.getString(6), done == null ? null : done.toInstant());
    }
}
