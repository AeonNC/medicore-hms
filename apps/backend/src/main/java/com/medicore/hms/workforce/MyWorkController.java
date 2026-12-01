package com.medicore.hms.workforce;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/**
 * A staff member's own roster, leave and attendance. No permission is needed, only a login linked to a staff record;
 * the staff member always comes from the session, never from the request.
 */
@RestController
@RequestMapping("/api/v1/my-work")
@Tag(name = "My work")
class MyWorkController {

    record MyWorkView(String fullName, String method, boolean canMarkPresent, String todayMark,
                      List<RosterController.RosterEntryView> shifts, List<LeaveService.LeaveView> leave,
                      List<LeaveService.LeaveBalance> balances, List<LeaveService.LeaveTypeView> types,
                      AttendanceService.StaffMonth month) {}

    private final JdbcClient jdbc;
    private final WorkRules rules;
    private final LeaveService leave;
    private final AttendanceService attendance;

    MyWorkController(JdbcClient jdbc, WorkRules rules, LeaveService leave, AttendanceService attendance) {
        this.jdbc = jdbc;
        this.rules = rules;
        this.leave = leave;
        this.attendance = attendance;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    MyWorkView get(@AuthenticationPrincipal Jwt jwt) {
        var me = me(jwt);
        LocalDate today = rules.today();
        YearMonth month = YearMonth.from(today);
        String method = attendance.method(me.facilityId(), month);
        var profile = rules.profile(me.id());
        var holidays = rules.holidays(me.facilityId(), month.atDay(1), month.atEndOfMonth());
        String mark = todayMark(me.id());
        var shifts = jdbc.sql(RosterController.ENTRY
                        + "where r.staff_id = ? and r.published and r.work_date between ? and ? order by r.starts_at")
                .params(me.id(), today, today.plusDays(27)).query((rs, i) -> RosterController.entry(rs)).list();
        return new MyWorkView(me.fullName(), method, method.equals("DAILY") && mark == null && profile.employed(today), mark, shifts,
                leave.ofStaff(me.id()), leave.balances(me.id(), today),
                leave.types().stream().filter(LeaveService.LeaveTypeView::active).toList(),
                attendance.count(me, profile, holidays, month, method));
    }

    @PostMapping("/leave")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.CREATED)
    LeaveService.LeaveView request(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody LeaveController.LeaveRequestBody req) {
        return leave.request(me(jwt).id(), req.typeId(), req.from(), req.to(), req.halfDay(), req.reason());
    }

    @PostMapping("/leave/{id}/cancel")
    @PreAuthorize("isAuthenticated()")
    LeaveService.LeaveView cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return leave.cancel(id, me(jwt).id());
    }

    @PostMapping("/present")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    MyWorkView present(@AuthenticationPrincipal Jwt jwt) {
        var me = me(jwt);
        LocalDate today = rules.today();
        if (!attendance.method(me.facilityId(), YearMonth.from(today)).equals("DAILY")) {
            throw new ApiException(HttpStatus.CONFLICT, "SELF_MARK_NOT_USED", "Your facility does not use daily marking");
        }
        if (!rules.profile(me.id()).employed(today)) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_EMPLOYED", "You are not employed on this day");
        }
        rules.requireOpen(me.facilityId(), today, today);
        int added = jdbc.sql("""
                insert into hr.attendance_mark (staff_id, day, status, self_marked, marked_by_name) values (?, ?, 'PRESENT', true, ?)
                on conflict do nothing""").params(me.id(), today, CurrentUser.name()).update();
        if (added == 0) throw new ApiException(HttpStatus.CONFLICT, "ALREADY_MARKED", "Today is already marked");
        return get(jwt);
    }

    private String todayMark(UUID staffId) {
        return jdbc.sql("select status from hr.attendance_mark where staff_id = ? and day = ?").params(staffId, rules.today())
                .query(String.class).optional().orElse(null);
    }

    private WorkRules.StaffRow me(Jwt jwt) {
        // A token with set-up pending carries no permissions; it must not work here either.
        if (jwt.getClaimAsString("setup") != null) throw new AccessDeniedException("Finish setting up your sign-in first");
        return rules.own().filter(WorkRules.StaffRow::active).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "NO_STAFF_RECORD", "Your sign-in is not linked to a staff record. Ask HR."));
    }
}
