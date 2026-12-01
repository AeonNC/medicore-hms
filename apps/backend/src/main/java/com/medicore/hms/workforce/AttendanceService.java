package com.medicore.hms.workforce;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

/** Each person's unpaid days in a month, under the facility's attendance method. Payroll reads and then locks the month. */
@Service
public class AttendanceService {

    public record StaffMonth(UUID staffId, String employeeCode, String fullName, int employedDays, BigDecimal unpaidDays,
                             List<LocalDate> unmarked, int pendingLeave) {}

    /** @param method ROSTER, DAILY or TOTALS */
    public record MonthAttendance(String method, List<StaffMonth> staff) {}

    /** One approved leave day. */
    private record DayLeave(double fraction, boolean paid) {}

    private final JdbcClient jdbc;
    private final WorkRules rules;

    AttendanceService(JdbcClient jdbc, WorkRules rules) {
        this.jdbc = jdbc;
        this.rules = rules;
    }

    /** Does not check permissions: the caller must already have done so for the facility. */
    @Transactional(readOnly = true)
    public MonthAttendance month(UUID facilityId, YearMonth month) {
        String method = method(facilityId, month);
        var holidays = rules.holidays(facilityId, month.atDay(1), month.atEndOfMonth());
        List<StaffMonth> out = new ArrayList<>();
        for (var staff : rules.staffAt(facilityId)) {
            var profile = rules.profile(staff.id());
            // Someone switched off without a leaving date is not paid; with one, they are paid up to it.
            if (!staff.active() && (profile.leftOn() == null || profile.leftOn().isBefore(month.atDay(1)))) continue;
            StaffMonth result = count(staff, profile, holidays, month, method);
            if (result.employedDays() > 0) out.add(result);
        }
        return new MonthAttendance(method, out);
    }

    /**
     * Held to the end of the caller's transaction: waits for changes to leave, attendance and roster that are in progress
     * and holds back new ones, so a pay run is finalised on figures that cannot move under it.
     */
    @Transactional
    public void hold(UUID facilityId) {
        jdbc.sql("select pg_advisory_xact_lock(hashtext(?))").param(WorkRules.payLock(facilityId)).query((rs, i) -> 1).single();
    }

    /** Closes the month: leave, attendance, roster and holidays in it stop changing. */
    @Transactional
    public void lock(UUID facilityId, YearMonth month) {
        jdbc.sql("insert into hr.locked_month (facility_id, month, method) values (?, ?, ?) on conflict do nothing")
                .params(facilityId, month.atDay(1), method(facilityId, month)).update();
    }

    String method(UUID facilityId, YearMonth month) {
        return jdbc.sql("select method from hr.locked_month where facility_id = ? and month = ?")
                .params(facilityId, month.atDay(1)).query(String.class).optional()
                .or(() -> jdbc.sql("""
                        select method from hr.attendance_method where facility_id = ? and effective_from <= ?
                        order by effective_from desc limit 1""").params(facilityId, month.atDay(1)).query(String.class).optional())
                .orElse("ROSTER");
    }

    StaffMonth count(WorkRules.StaffRow staff, WorkRules.WorkProfile profile, Set<LocalDate> holidays, YearMonth month, String method) {
        LocalDate first = month.atDay(1), last = month.atEndOfMonth(), today = rules.today();
        Map<LocalDate, DayLeave> leave = approvedLeave(staff.id(), first, last);
        Map<LocalDate, String> marks = new HashMap<>();
        jdbc.sql("select day, status from hr.attendance_mark where staff_id = ? and day between ? and ?")
                .params(staff.id(), first, last)
                .query(rs -> { marks.put(rs.getObject(1, LocalDate.class), rs.getString(2)); });
        Set<LocalDate> rostered = new HashSet<>(jdbc.sql(
                        "select work_date from hr.roster_entry where staff_id = ? and published and work_date between ? and ?")
                .params(staff.id(), first, last).query((rs, i) -> rs.getObject(1, LocalDate.class)).list());

        int employed = 0;
        double unpaid = 0;
        List<LocalDate> unmarked = new ArrayList<>();
        for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
            if (!profile.employed(day)) continue;
            employed++;
            boolean working = profile.working(day, holidays);
            DayLeave taken = working ? leave.get(day) : null;
            double onLeave = taken == null ? 0 : taken.fraction();
            if (taken != null && !taken.paid()) unpaid += onLeave;
            // Approved leave overrides a mark; after half a day of leave only a missed other half still counts.
            if (onLeave == 1) continue;
            boolean counted = switch (method) {
                case "ROSTER" -> rostered.contains(day);
                case "DAILY" -> working && day.isBefore(today);
                default -> false;
            };
            if (!counted) continue;
            String mark = marks.get(day);
            if (mark == null && method.equals("DAILY")) {
                unmarked.add(day);
                unpaid += 1 - onLeave;
            } else if ("ABSENT".equals(mark)) {
                unpaid += 1 - onLeave;
            } else if ("HALF_DAY".equals(mark) && onLeave == 0) {
                unpaid += 0.5;
            }
        }
        int pending = jdbc.sql("""
                select count(*) from hr.leave_request where staff_id = ? and status = 'PENDING' and from_date <= ? and to_date >= ?""")
                .params(staff.id(), last, first).query(Integer.class).single();
        return new StaffMonth(staff.id(), staff.employeeCode(), staff.fullName(), employed, BigDecimal.valueOf(unpaid).setScale(1),
                unmarked, pending);
    }

    private Map<LocalDate, DayLeave> approvedLeave(UUID staffId, LocalDate first, LocalDate last) {
        Map<LocalDate, DayLeave> out = new HashMap<>();
        jdbc.sql("""
                select r.from_date, r.to_date, r.half_day, t.paid from hr.leave_request r join hr.leave_type t on t.id = r.type_id
                where r.staff_id = ? and r.status = 'APPROVED' and r.from_date <= ? and r.to_date >= ?""")
                .params(staffId, last, first)
                .query(rs -> {
                    DayLeave leave = new DayLeave(rs.getBoolean(3) ? 0.5 : 1, rs.getBoolean(4));
                    LocalDate to = rs.getObject(2, LocalDate.class);
                    for (LocalDate day = rs.getObject(1, LocalDate.class); !day.isAfter(to); day = day.plusDays(1)) out.put(day, leave);
                });
        return out;
    }
}
