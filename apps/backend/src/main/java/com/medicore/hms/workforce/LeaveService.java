package com.medicore.hms.workforce;

import com.medicore.hms.platform.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.Month;
import java.util.*;

/** Leave requests and balances. Callers decide who may call; the rules about the leave itself are here. */
@Service
class LeaveService {

    record LeaveTypeView(UUID id, String name, boolean paid, BigDecimal yearlyDays, BigDecimal carryForwardDays, boolean active) {}

    record LeaveView(UUID id, UUID staffId, String staffName, String typeName, boolean paid, LocalDate from, LocalDate to,
                     boolean halfDay, BigDecimal days, String reason, String status, String decidedBy, String decisionNote) {}

    /** @param carriedIn days brought in from last year; @param left null when the type has no yearly limit */
    record LeaveBalance(UUID typeId, String name, boolean paid, BigDecimal yearlyDays, BigDecimal carriedIn, BigDecimal used, BigDecimal left) {}

    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final String LEAVE = """
            select r.id, r.staff_id, s.full_name, t.name, t.paid, r.from_date, r.to_date, r.half_day, r.days, r.reason, r.status,
                   r.decided_by_name, r.decision_note
            from hr.leave_request r join hr.staff s on s.id = r.staff_id join hr.leave_type t on t.id = r.type_id\s""";

    private final JdbcClient jdbc;
    private final WorkRules rules;
    private final AuditSink audit;

    LeaveService(JdbcClient jdbc, WorkRules rules, AuditSink audit) {
        this.jdbc = jdbc;
        this.rules = rules;
        this.audit = audit;
    }

    List<LeaveTypeView> types() {
        return jdbc.sql("select id, name, paid, yearly_days, carry_forward_days, active from hr.leave_type order by name")
                .query((rs, i) -> new LeaveTypeView(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3), rs.getBigDecimal(4),
                        rs.getBigDecimal(5), rs.getBoolean(6))).list();
    }

    /** The leave year runs April to March. */
    static LocalDate leaveYearStart(LocalDate day) {
        return LocalDate.of(day.getMonthValue() >= 4 ? day.getYear() : day.getYear() - 1, Month.APRIL, 1);
    }

    @Transactional
    LeaveView request(UUID staffId, UUID typeId, LocalDate from, LocalDate to, boolean halfDay, String reason) {
        if (to.isBefore(from)) throw new ApiException(HttpStatus.BAD_REQUEST, "DATES_REVERSED", "The end date is before the start date");
        if (halfDay && !from.equals(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "HALF_DAY_ONE_DATE", "A half day covers a single date");
        }
        LocalDate year = leaveYearStart(from);
        if (!year.equals(leaveYearStart(to))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LEAVE_YEAR", "Make separate requests on each side of 1 April");
        }
        var staff = rules.staff(staffId);
        var type = types().stream().filter(t -> t.id().equals(typeId) && t.active()).findFirst()
                .orElseThrow(() -> ApiException.notFound("Leave type"));
        rules.lockStaff(staffId);
        rules.requireOpen(staff.facilityId(), from, to);

        var profile = rules.profile(staffId);
        var holidays = rules.holidays(staff.facilityId(), from, to);
        long working = from.datesUntil(to.plusDays(1)).filter(d -> profile.working(d, holidays)).count();
        if (working == 0) throw new ApiException(HttpStatus.CONFLICT, "NO_WORKING_DAYS", "These dates have no working day");
        BigDecimal days = halfDay ? HALF : BigDecimal.valueOf(working);

        boolean overlaps = jdbc.sql("""
                select exists (select 1 from hr.leave_request where staff_id = ? and status in ('PENDING', 'APPROVED')
                               and from_date <= ? and to_date >= ?)""")
                .params(staffId, to, from).query(Boolean.class).single();
        if (overlaps) throw new ApiException(HttpStatus.CONFLICT, "LEAVE_OVERLAP", "There is already leave for some of these dates");
        if (type.yearlyDays() != null && used(staffId, typeId, year).add(days).compareTo(type.yearlyDays().add(carriedIn(staffId, type, year))) > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "ALLOWANCE_EXCEEDED", "This is more than the days left for this leave type");
        }
        UUID id = Uuid7.next();
        jdbc.sql("""
                insert into hr.leave_request (id, staff_id, facility_id, type_id, from_date, to_date, half_day, days, reason, status,
                                              requested_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)""")
                .params(id, staffId, staff.facilityId(), typeId, from, to, halfDay, days,
                        reason == null || reason.isBlank() ? null : reason.trim(), CurrentUser.id().orElse(null)).update();
        audit.record("LEAVE_REQUESTED", "LeaveRequest", id);
        return find(id);
    }

    @Transactional
    LeaveView decide(UUID id, boolean approve, String note) {
        var staff = rules.staff(find(id).staffId());
        if (rules.isOwn(staff)) throw ownLeave();
        rules.lockStaff(staff.id());
        LeaveView leave = find(id);
        if (!leave.status().equals("PENDING")) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_PENDING", "This request is already decided");
        }
        if (approve) rules.requireOpen(facilityOf(id), leave.from(), leave.to());
        jdbc.sql("update hr.leave_request set status = ?, decided_by_name = ?, decided_at = now(), decision_note = ? where id = ?")
                .params(approve ? "APPROVED" : "REJECTED", CurrentUser.name(), note, id).update();
        audit.record(approve ? "LEAVE_APPROVED" : "LEAVE_REJECTED", "LeaveRequest", id);
        return find(id);
    }

    /** @param ownerStaffId the signed-in person when they cancel their own request, or null for HR */
    @Transactional
    LeaveView cancel(UUID id, UUID ownerStaffId) {
        LeaveView before = find(id);
        if (ownerStaffId != null && !before.staffId().equals(ownerStaffId)) throw ApiException.notFound("Leave request");
        rules.lockStaff(before.staffId());
        LeaveView leave = find(id);
        boolean approved = leave.status().equals("APPROVED");
        if (!leave.status().equals("PENDING") && !(approved && ownerStaffId == null)) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_PENDING", "Only HR can change a request that is already decided");
        }
        if (approved) {
            // Cancelling your own approved leave would change your own pay.
            if (rules.isOwn(rules.staff(leave.staffId()))) throw ownLeave();
            rules.requireOpen(facilityOf(id), leave.from(), leave.to());
        }
        jdbc.sql("update hr.leave_request set status = 'CANCELLED', decided_by_name = ?, decided_at = now() where id = ?")
                .params(CurrentUser.name(), id).update();
        audit.record("LEAVE_CANCELLED", "LeaveRequest", id);
        return find(id);
    }

    LeaveView find(UUID id) {
        return jdbc.sql(LEAVE + "where r.id = ?").param(id).query((rs, i) -> view(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Leave request"));
    }

    UUID facilityOf(UUID id) {
        return jdbc.sql("select facility_id from hr.leave_request where id = ?").param(id).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Leave request"));
    }

    List<LeaveView> atFacility(UUID facilityId) {
        return jdbc.sql(LEAVE + "where r.facility_id = ? order by (r.status = 'PENDING') desc, r.from_date desc limit 200")
                .param(facilityId).query((rs, i) -> view(rs)).list();
    }

    List<LeaveView> ofStaff(UUID staffId) {
        return jdbc.sql(LEAVE + "where r.staff_id = ? order by r.from_date desc limit 50").param(staffId)
                .query((rs, i) -> view(rs)).list();
    }

    List<LeaveBalance> balances(UUID staffId, LocalDate day) {
        LocalDate year = leaveYearStart(day);
        return types().stream().filter(LeaveTypeView::active).map(t -> {
            BigDecimal used = used(staffId, t.id(), year);
            BigDecimal carried = carriedIn(staffId, t, year);
            return new LeaveBalance(t.id(), t.name(), t.paid(), t.yearlyDays(), carried, used,
                    t.yearlyDays() == null ? null : t.yearlyDays().add(carried).subtract(used));
        }).toList();
    }

    /**
     * Unused days of the previous leave year, up to the type's carry-forward limit. Only the previous year's own yearly
     * allowance counts (days already carried in are not carried again). Waiting requests count as used, so approving one
     * later cannot spend days that were already carried over. Someone who joined after that year began did not have a
     * full year's allowance, so nothing is carried for them.
     */
    private BigDecimal carriedIn(UUID staffId, LeaveTypeView t, LocalDate yearStart) {
        if (t.yearlyDays() == null || t.carryForwardDays() == null) return BigDecimal.ZERO;
        LocalDate previous = yearStart.minusYears(1);
        boolean joinedLate = jdbc.sql("select exists (select 1 from hr.work_profile where staff_id = ? and joined_on > ?)")
                .params(staffId, previous).query(Boolean.class).single();
        if (joinedLate) return BigDecimal.ZERO;
        BigDecimal taken = used(staffId, t.id(), previous);
        BigDecimal unused = t.yearlyDays().subtract(taken).max(BigDecimal.ZERO);
        return unused.min(t.carryForwardDays());
    }

    /** Days requested or approved in the leave year; a waiting request holds its days. */
    private BigDecimal used(UUID staffId, UUID typeId, LocalDate yearStart) {
        return jdbc.sql("""
                select coalesce(sum(days), 0) from hr.leave_request
                where staff_id = ? and type_id = ? and status in ('PENDING', 'APPROVED') and from_date >= ? and from_date < ?""")
                .params(staffId, typeId, yearStart, yearStart.plusYears(1)).query(BigDecimal.class).single();
    }

    private static ApiException ownLeave() {
        return new ApiException(HttpStatus.FORBIDDEN, "OWN_LEAVE", "Someone else must decide your own leave");
    }

    private static LeaveView view(ResultSet rs) throws SQLException {
        return new LeaveView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getBoolean(5),
                rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class), rs.getBoolean(8), rs.getBigDecimal(9),
                rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13));
    }
}
