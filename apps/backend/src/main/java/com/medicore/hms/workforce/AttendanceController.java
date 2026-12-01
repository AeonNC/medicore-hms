package com.medicore.hms.workforce;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

@RestController
@RequestMapping("/api/v1/hr/attendance")
@Tag(name = "Attendance")
class AttendanceController {

    record MarkRequest(@NotNull UUID staffId, @NotNull LocalDate date, @NotNull @Pattern(regexp = "PRESENT|ABSENT|HALF_DAY") String status) {}

    record AttendanceRow(UUID staffId, String employeeCode, String fullName, boolean workingDay, String shift, String leave,
                         String mark, boolean selfMarked) {}

    record MethodRequest(@NotNull UUID facilityId, @NotNull @Pattern(regexp = "ROSTER|DAILY|TOTALS") String method) {}

    record MethodView(String current, String next, LocalDate nextFrom) {}

    private final JdbcClient jdbc;
    private final WorkRules rules;
    private final AttendanceService attendance;
    private final AuditSink audit;

    AttendanceController(JdbcClient jdbc, WorkRules rules, AttendanceService attendance, AuditSink audit) {
        this.jdbc = jdbc;
        this.rules = rules;
        this.attendance = attendance;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('attendance.manage')")
    List<AttendanceRow> day(@RequestParam UUID facilityId, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        FacilityScope.require(facilityId, "attendance.manage");
        var holidays = rules.holidays(facilityId, date, date);
        List<AttendanceRow> out = new ArrayList<>();
        for (var staff : rules.staffAt(facilityId)) {
            var profile = rules.profile(staff.id());
            if (!staff.active() || !profile.employed(date)) continue;
            String shift = jdbc.sql("""
                    select string_agg(s.name, ', ' order by r.starts_at) from hr.roster_entry r join hr.shift s on s.id = r.shift_id
                    where r.staff_id = ? and r.work_date = ? and r.published""")
                    .params(staff.id(), date).query(String.class).optional().orElse(null);
            String leave = jdbc.sql("""
                    select t.name || case when r.half_day then ' (half day)' else '' end from hr.leave_request r
                    join hr.leave_type t on t.id = r.type_id
                    where r.staff_id = ? and r.status = 'APPROVED' and ? between r.from_date and r.to_date""")
                    .params(staff.id(), date).query(String.class).optional().orElse(null);
            var mark = jdbc.sql("select status, self_marked from hr.attendance_mark where staff_id = ? and day = ?")
                    .params(staff.id(), date).query((rs, i) -> Map.entry(rs.getString(1), rs.getBoolean(2))).optional();
            out.add(new AttendanceRow(staff.id(), staff.employeeCode(), staff.fullName(), profile.working(date, holidays), shift, leave,
                    mark.map(Map.Entry::getKey).orElse(null), mark.map(Map.Entry::getValue).orElse(false)));
        }
        return out;
    }

    @PutMapping
    @PreAuthorize("hasAuthority('attendance.manage')")
    @Transactional
    List<AttendanceRow> mark(@Valid @RequestBody MarkRequest req) {
        var staff = rules.staff(req.staffId());
        FacilityScope.require(staff.facilityId(), "attendance.manage");
        if (rules.isOwn(staff)) throw new ApiException(HttpStatus.FORBIDDEN, "OWN_RECORD", "Someone else must mark your attendance");
        if (req.date().isAfter(rules.today())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FUTURE_DATE", "Attendance cannot be marked before the day");
        }
        if (!rules.profile(staff.id()).employed(req.date())) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_EMPLOYED", "This person is not employed on that day");
        }
        rules.requireOpen(staff.facilityId(), req.date(), req.date());
        jdbc.sql("""
                insert into hr.attendance_mark (staff_id, day, status, marked_by_name) values (?, ?, ?, ?)
                on conflict (staff_id, day) do update set status = excluded.status, self_marked = false,
                    marked_by_name = excluded.marked_by_name, marked_at = now()""")
                .params(staff.id(), req.date(), req.status(), CurrentUser.name()).update();
        audit.record(null, "ATTENDANCE_MARKED", "Staff", staff.id(), "SUCCESS",
                Map.of("day", req.date().toString(), "status", req.status()));
        return day(staff.facilityId(), req.date());
    }

    @GetMapping("/month")
    @PreAuthorize("hasAuthority('attendance.manage')")
    AttendanceService.MonthAttendance month(@RequestParam UUID facilityId, @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        FacilityScope.require(facilityId, "attendance.manage");
        return attendance.month(facilityId, month);
    }

    @GetMapping("/method")
    @PreAuthorize("hasAuthority('attendance.manage')")
    MethodView method(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "attendance.manage");
        return view(facilityId);
    }

    /** Takes effect next month, so a month is never counted under a rule nobody was following during it. */
    @PutMapping("/method")
    @PreAuthorize("hasAuthority('attendance.manage')")
    @Transactional
    MethodView change(@Valid @RequestBody MethodRequest req) {
        FacilityScope.require(req.facilityId(), "attendance.manage");
        jdbc.sql("""
                insert into hr.attendance_method (facility_id, effective_from, method) values (?, ?, ?)
                on conflict (facility_id, effective_from) do update set method = excluded.method""")
                .params(req.facilityId(), nextMonth().atDay(1), req.method()).update();
        audit.record(null, "ATTENDANCE_METHOD_CHANGED", "Facility", req.facilityId(), "SUCCESS", Map.of("method", req.method()));
        return view(req.facilityId());
    }

    private MethodView view(UUID facilityId) {
        return new MethodView(attendance.method(facilityId, YearMonth.from(rules.today())), attendance.method(facilityId, nextMonth()),
                nextMonth().atDay(1));
    }

    private YearMonth nextMonth() {
        return YearMonth.from(rules.today()).plusMonths(1);
    }
}
