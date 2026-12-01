package com.medicore.hms.workforce;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

/** Shifts, the roster, holidays and each person's weekly off and employment dates. */
@RestController
@RequestMapping("/api/v1/hr")
@Tag(name = "Roster")
class RosterController {

    record ShiftRequest(@NotNull UUID facilityId, @NotBlank @Size(max = 60) String name, @NotNull LocalTime startTime,
                        @NotNull LocalTime endTime) {}

    record ShiftStateRequest(boolean active) {}

    record ShiftView(UUID id, String name, LocalTime startTime, LocalTime endTime, boolean active) {}

    record RosterRequest(@NotNull UUID staffId, @NotNull UUID shiftId, @NotNull LocalDate date) {}

    record PublishRequest(@NotNull UUID facilityId, @NotNull LocalDate from, @NotNull LocalDate to) {}

    record RosterEntryView(UUID id, UUID staffId, String shiftName, LocalDate date, LocalDateTime startsAt, LocalDateTime endsAt,
                           boolean published) {}

    record HolidayRequest(@NotNull UUID facilityId, @NotNull LocalDate day, @NotBlank @Size(max = 80) String name) {}

    record HolidayView(UUID id, LocalDate day, String name) {}

    record ProfileRequest(@NotNull Set<@Min(1) @Max(7) Integer> weeklyOff, LocalDate joinedOn, LocalDate leftOn) {}

    record ProfileView(UUID staffId, String employeeCode, String fullName, String staffType, UUID departmentId, boolean active,
                       Set<Integer> weeklyOff, LocalDate joinedOn, LocalDate leftOn) {}

    private record Assigned(UUID facilityId, LocalDate date, UUID staffId) {}

    static final String ENTRY = """
            select r.id, r.staff_id, s.name, r.work_date, r.starts_at, r.ends_at, r.published
            from hr.roster_entry r join hr.shift s on s.id = r.shift_id\s""";

    private final JdbcClient jdbc;
    private final WorkRules rules;
    private final AuditSink audit;

    RosterController(JdbcClient jdbc, WorkRules rules, AuditSink audit) {
        this.jdbc = jdbc;
        this.rules = rules;
        this.audit = audit;
    }

    @GetMapping("/profiles")
    @PreAuthorize("hasAnyAuthority('roster.manage', 'leave.approve', 'attendance.manage')")
    List<ProfileView> profiles(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "roster.manage", "leave.approve", "attendance.manage");
        return rules.staffAt(facilityId).stream().map(this::view).toList();
    }

    @PutMapping("/profiles/{staffId}")
    @PreAuthorize("hasAuthority('staff.manage')")
    @Transactional
    ProfileView profile(@PathVariable UUID staffId, @Valid @RequestBody ProfileRequest req) {
        var staff = rules.staff(staffId);
        FacilityScope.require(staff.facilityId(), "staff.manage");
        // These dates and days decide pay.
        if (rules.isOwn(staff)) throw new ApiException(HttpStatus.FORBIDDEN, "OWN_RECORD", "Ask someone else to change your own work details");
        if (req.weeklyOff().size() > 6) throw new ApiException(HttpStatus.BAD_REQUEST, "NO_WORKING_DAY", "Leave at least one working day");
        if (req.joinedOn() != null && req.leftOn() != null && req.leftOn().isBefore(req.joinedOn())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DATES_REVERSED", "The leaving date is before the joining date");
        }
        String days = new TreeSet<>(req.weeklyOff()).toString().replace('[', '{').replace(']', '}');
        jdbc.sql("""
                insert into hr.work_profile (staff_id, weekly_off, joined_on, left_on) values (?, ?::int[], ?, ?)
                on conflict (staff_id) do update set weekly_off = excluded.weekly_off, joined_on = excluded.joined_on,
                    left_on = excluded.left_on""")
                .params(staffId, days, req.joinedOn(), req.leftOn()).update();
        audit.record("WORK_PROFILE_CHANGED", "Staff", staffId);
        return view(staff);
    }

    private ProfileView view(WorkRules.StaffRow s) {
        var p = rules.profile(s.id());
        return new ProfileView(s.id(), s.employeeCode(), s.fullName(), s.staffType(), s.departmentId(), s.active(), p.weeklyOff(),
                p.joinedOn(), p.leftOn());
    }

    @GetMapping("/shifts")
    @PreAuthorize("hasAuthority('roster.manage')")
    List<ShiftView> shifts(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "roster.manage");
        return jdbc.sql("select id, name, start_time, end_time, active from hr.shift where facility_id = ? order by start_time, name")
                .param(facilityId).query((rs, i) -> shift(rs)).list();
    }

    @PostMapping("/shifts")
    @PreAuthorize("hasAuthority('roster.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    ShiftView addShift(@Valid @RequestBody ShiftRequest req) {
        FacilityScope.require(req.facilityId(), "roster.manage");
        if (req.startTime().equals(req.endTime())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SHIFT_EMPTY", "A shift must start and end at different times");
        }
        UUID id = Uuid7.next();
        jdbc.sql("insert into hr.shift (id, facility_id, name, start_time, end_time) values (?, ?, ?, ?, ?)")
                .params(id, req.facilityId(), req.name().trim(), req.startTime(), req.endTime()).update();
        return new ShiftView(id, req.name().trim(), req.startTime(), req.endTime(), true);
    }

    @PutMapping("/shifts/{id}/active")
    @PreAuthorize("hasAuthority('roster.manage')")
    @Transactional
    ShiftView shiftState(@PathVariable UUID id, @RequestBody ShiftStateRequest req) {
        UUID facility = jdbc.sql("select facility_id from hr.shift where id = ?").param(id).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Shift"));
        FacilityScope.require(facility, "roster.manage");
        jdbc.sql("update hr.shift set active = ? where id = ?").params(req.active(), id).update();
        return jdbc.sql("select id, name, start_time, end_time, active from hr.shift where id = ?").param(id)
                .query((rs, i) -> shift(rs)).single();
    }

    @GetMapping("/roster")
    @PreAuthorize("hasAuthority('roster.manage')")
    List<RosterEntryView> roster(@RequestParam UUID facilityId,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        FacilityScope.require(facilityId, "roster.manage");
        return jdbc.sql(ENTRY + "where r.facility_id = ? and r.work_date between ? and ? order by r.starts_at, r.staff_id")
                .params(facilityId, from, to).query((rs, i) -> entry(rs)).list();
    }

    @PostMapping("/roster")
    @PreAuthorize("hasAuthority('roster.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    RosterEntryView assign(@Valid @RequestBody RosterRequest req) {
        var staff = rules.staff(req.staffId());
        FacilityScope.require(staff.facilityId(), "roster.manage");
        var shift = jdbc.sql("select id, name, start_time, end_time, active from hr.shift where id = ? and facility_id = ?")
                .params(req.shiftId(), staff.facilityId()).query((rs, i) -> shift(rs)).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "WRONG_FACILITY", "This shift belongs to another facility"));
        if (!shift.active()) throw new ApiException(HttpStatus.CONFLICT, "SHIFT_INACTIVE", "This shift is no longer used");
        if (!staff.active() || !rules.profile(staff.id()).employed(req.date())) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_EMPLOYED", "This person is not employed on that day");
        }
        rules.requireOpen(staff.facilityId(), req.date(), req.date());
        LocalDateTime starts = req.date().atTime(shift.startTime());
        LocalDateTime ends = (shift.endTime().isAfter(shift.startTime()) ? req.date() : req.date().plusDays(1)).atTime(shift.endTime());
        UUID id = Uuid7.next();
        try {
            jdbc.sql("""
                    insert into hr.roster_entry (id, staff_id, facility_id, work_date, shift_id, starts_at, ends_at)
                    values (?, ?, ?, ?, ?, ?, ?)""")
                    .params(id, staff.id(), staff.facilityId(), req.date(), shift.id(), starts, ends).update();
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "SHIFT_CLASH", "This person already has a shift at that time");
        }
        return new RosterEntryView(id, staff.id(), shift.name(), req.date(), starts, ends, false);
    }

    @DeleteMapping("/roster/{id}")
    @PreAuthorize("hasAuthority('roster.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void unassign(@PathVariable UUID id) {
        var found = jdbc.sql("select facility_id, work_date, staff_id from hr.roster_entry where id = ?").param(id)
                .query((rs, i) -> new Assigned(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getObject(3, UUID.class)))
                .optional().orElseThrow(() -> ApiException.notFound("Roster entry"));
        FacilityScope.require(found.facilityId(), "roster.manage");
        rules.requireOpen(found.facilityId(), found.date(), found.date());
        // An absence is deducted only on a rostered day, so removing your own past shift would change your own pay.
        if (!found.date().isAfter(rules.today()) && rules.isOwn(rules.staff(found.staffId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWN_RECORD", "Someone else must change your own past shifts");
        }
        jdbc.sql("delete from hr.roster_entry where id = ?").param(id).update();
    }

    @PostMapping("/roster/publish")
    @PreAuthorize("hasAuthority('roster.manage')")
    @Transactional
    List<RosterEntryView> publish(@Valid @RequestBody PublishRequest req) {
        FacilityScope.require(req.facilityId(), "roster.manage");
        // Days in a finalised month are left as they are.
        jdbc.sql("""
                update hr.roster_entry r set published = true where r.facility_id = ? and r.work_date between ? and ?
                  and not exists (select 1 from hr.locked_month l where l.facility_id = r.facility_id
                                  and l.month = date_trunc('month', r.work_date)::date)""")
                .params(req.facilityId(), req.from(), req.to()).update();
        return roster(req.facilityId(), req.from(), req.to());
    }

    @GetMapping("/holidays")
    @PreAuthorize("hasAnyAuthority('roster.manage', 'leave.approve', 'attendance.manage')")
    List<HolidayView> holidays(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "roster.manage", "leave.approve", "attendance.manage");
        return jdbc.sql("select id, day, name from hr.holiday where facility_id = ? order by day desc limit 100").param(facilityId)
                .query((rs, i) -> new HolidayView(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3))).list();
    }

    @PostMapping("/holidays")
    @PreAuthorize("hasAuthority('roster.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    HolidayView addHoliday(@Valid @RequestBody HolidayRequest req) {
        FacilityScope.require(req.facilityId(), "roster.manage");
        rules.requireOpen(req.facilityId(), req.day(), req.day());
        UUID id = Uuid7.next();
        jdbc.sql("insert into hr.holiday (id, facility_id, day, name) values (?, ?, ?, ?)")
                .params(id, req.facilityId(), req.day(), req.name().trim()).update();
        return new HolidayView(id, req.day(), req.name().trim());
    }

    @DeleteMapping("/holidays/{id}")
    @PreAuthorize("hasAuthority('roster.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void removeHoliday(@PathVariable UUID id) {
        var found = jdbc.sql("select facility_id, day from hr.holiday where id = ?").param(id)
                .query((rs, i) -> Map.entry(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class))).optional()
                .orElseThrow(() -> ApiException.notFound("Holiday"));
        FacilityScope.require(found.getKey(), "roster.manage");
        rules.requireOpen(found.getKey(), found.getValue(), found.getValue());
        jdbc.sql("delete from hr.holiday where id = ?").param(id).update();
    }

    private static ShiftView shift(ResultSet rs) throws SQLException {
        return new ShiftView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalTime.class),
                rs.getObject(4, LocalTime.class), rs.getBoolean(5));
    }

    static RosterEntryView entry(ResultSet rs) throws SQLException {
        return new RosterEntryView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDateTime.class), rs.getObject(6, LocalDateTime.class),
                rs.getBoolean(7));
    }
}
