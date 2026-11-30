package com.medicore.hms.analytics;

import com.medicore.hms.platform.FacilityScope;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only operational figures. Analytics is the one module allowed to read other modules' tables directly
 * (plain SQL, no writes), so dashboards do not add query methods to every module.
 */
@RestController
@RequestMapping("/api/v1/dashboard")
@Tag(name = "Dashboards")
class DashboardController {

    record DoctorLoad(UUID doctorId, String doctorName, long waiting, long seen) {}

    record OpdDashboard(LocalDate date, Map<String, Long> appointmentsByStatus, long walkIns, long waiting, long visitsFinished,
                        Map<String, BigDecimal> collectionsByMode, BigDecimal collectedTotal, List<DoctorLoad> doctors) {}

    private final JdbcClient jdbc;
    private final ZoneId zone;

    DashboardController(JdbcClient jdbc, @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    @GetMapping("/opd")
    @PreAuthorize("hasAuthority('dashboard.opd')")
    OpdDashboard opd(@RequestParam UUID facilityId, @RequestParam(required = false) LocalDate date) {
        FacilityScope.require(facilityId, "dashboard.opd");
        LocalDate day = date != null ? date : LocalDate.now(zone);
        var from = day.atStartOfDay(zone).toOffsetDateTime();
        var to = day.plusDays(1).atStartOfDay(zone).toOffsetDateTime();

        Map<String, Long> byStatus = new java.util.TreeMap<>();
        jdbc.sql("""
                select status, count(*) as n from sched.appointment
                where facility_id = ? and start_at >= ? and start_at < ? and deleted_at is null group by status""")
                .params(facilityId, from, to).query((rs, i) -> byStatus.put(rs.getString("status"), rs.getLong("n"))).list();
        long walkIns = jdbc.sql("select count(*) from sched.appointment where facility_id = ? and source = 'WALK_IN' and start_at >= ? and start_at < ?")
                .params(facilityId, from, to).query(Long.class).single();
        long finished = jdbc.sql("select count(*) from clinical.encounter where facility_id = ? and type = 'OPD' and status = 'FINISHED' and finished_at >= ? and finished_at < ?")
                .params(facilityId, from, to).query(Long.class).single();

        Map<String, BigDecimal> byMode = new java.util.TreeMap<>();
        jdbc.sql("""
                select m.mode, sum(m.amount) as total from (
                    select bill_id, mode, amount, received_at as at from billing.payment
                    union all
                    select bill_id, mode, -amount, refunded_at from billing.refund) m
                join billing.bill b on b.id = m.bill_id
                where b.facility_id = ? and m.at >= ? and m.at < ? group by m.mode""")
                .params(facilityId, from, to).query((rs, i) -> byMode.put(rs.getString("mode"), rs.getBigDecimal("total"))).list();

        List<DoctorLoad> doctors = jdbc.sql("""
                select s.id as doctor_id, s.full_name as doctor_name,
                       count(*) filter (where t.status in ('WAITING', 'CALLED')) as waiting,
                       count(*) filter (where t.status = 'SERVED') as seen
                from sched.queue_token t join hr.staff s on s.id = t.doctor_id
                where s.facility_id = ? and t.token_date = ?
                group by s.id, s.full_name order by s.full_name""")
                .params(facilityId, day).query(DoctorLoad.class).list();

        return new OpdDashboard(day, byStatus, walkIns, doctors.stream().mapToLong(DoctorLoad::waiting).sum(), finished, byMode,
                byMode.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add), doctors);
    }
}
