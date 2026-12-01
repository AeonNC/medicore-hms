package com.medicore.hms.workforce;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.CurrentUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

/** Facts shared by roster, leave and attendance: who the staff member is, which days they work, which months are closed. */
@Component
class WorkRules {

    record StaffRow(UUID id, String employeeCode, String fullName, String staffType, UUID facilityId, UUID departmentId,
                    UUID userId, boolean active) {}

    /** @param weeklyOff ISO day numbers, 1 = Monday */
    record WorkProfile(Set<Integer> weeklyOff, LocalDate joinedOn, LocalDate leftOn) {

        static final WorkProfile DEFAULT = new WorkProfile(Set.of(7), null, null);

        boolean employed(LocalDate day) {
            return (joinedOn == null || !day.isBefore(joinedOn)) && (leftOn == null || !day.isAfter(leftOn));
        }

        boolean working(LocalDate day, Set<LocalDate> holidays) {
            return employed(day) && !weeklyOff.contains(day.getDayOfWeek().getValue()) && !holidays.contains(day);
        }
    }

    private static final String STAFF = """
            select id, employee_code, full_name, staff_type, facility_id, department_id, user_id, active
            from hr.staff where deleted_at is null and\s""";

    private final JdbcClient jdbc;
    private final ZoneId zone;

    WorkRules(JdbcClient jdbc, @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    LocalDate today() {
        return LocalDate.now(zone);
    }

    StaffRow staff(UUID id) {
        return jdbc.sql(STAFF + "id = ?").param(id).query(WorkRules::row).optional()
                .orElseThrow(() -> ApiException.notFound("Staff member"));
    }

    List<StaffRow> staffAt(UUID facilityId) {
        return jdbc.sql(STAFF + "facility_id = ? order by full_name, employee_code").param(facilityId).query(WorkRules::row).list();
    }

    /** The staff record linked to the signed-in user. */
    Optional<StaffRow> own() {
        return CurrentUser.id().flatMap(user -> jdbc.sql(STAFF + "user_id = ?").param(user).query(WorkRules::row).optional());
    }

    boolean isOwn(StaffRow staff) {
        return staff.userId() != null && CurrentUser.id().map(staff.userId()::equals).orElse(false);
    }

    WorkProfile profile(UUID staffId) {
        return jdbc.sql("select weekly_off, joined_on, left_on from hr.work_profile where staff_id = ?").param(staffId)
                .query((rs, i) -> profile(rs)).optional().orElse(WorkProfile.DEFAULT);
    }

    private static WorkProfile profile(ResultSet rs) throws SQLException {
        Array off = rs.getArray("weekly_off");
        return new WorkProfile(Arrays.stream((Integer[]) off.getArray()).collect(Collectors.toCollection(TreeSet::new)),
                rs.getObject("joined_on", LocalDate.class), rs.getObject("left_on", LocalDate.class));
    }

    Set<LocalDate> holidays(UUID facilityId, LocalDate from, LocalDate to) {
        return new HashSet<>(jdbc.sql("select day from hr.holiday where facility_id = ? and day between ? and ?")
                .params(facilityId, from, to).query((rs, i) -> rs.getObject(1, LocalDate.class)).list());
    }

    /** A finalised pay run closed these months: nothing that changes pay may change in them. */
    void requireOpen(UUID facilityId, LocalDate from, LocalDate to) {
        // Shared among changes, exclusive for finalising (AttendanceService.hold): neither slips past the other.
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtext(?))").param(payLock(facilityId)).query((rs, i) -> 1).single();
        boolean locked = jdbc.sql("select exists (select 1 from hr.locked_month where facility_id = ? and month between ? and ?)")
                .params(facilityId, from.withDayOfMonth(1), to).query(Boolean.class).single();
        if (locked) throw new ApiException(HttpStatus.CONFLICT, "MONTH_LOCKED", "Payroll for this month is finalised; it can no longer change");
    }

    static String payLock(UUID facilityId) {
        return "pay:" + facilityId;
    }

    /** Serialises changes to one person's records, so two requests cannot both pass a check. */
    void lockStaff(UUID staffId) {
        jdbc.sql("select id from hr.staff where id = ? for update").param(staffId).query(UUID.class).single();
    }

    private static StaffRow row(ResultSet rs, int i) throws SQLException {
        return new StaffRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class),
                rs.getObject(6, UUID.class), rs.getObject(7, UUID.class), rs.getBoolean(8));
    }
}
