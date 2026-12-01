package com.medicore.hms.payroll;

import com.medicore.hms.platform.*;
import com.medicore.hms.workforce.AttendanceService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

/** A facility's pay run for one month: calculated as often as needed while a draft, then finalised once. */
@Service
class PayRunService {

    record Run(UUID id, UUID facilityId, LocalDate month, String status) {

        boolean finalised() {
            return status.equals("FINALISED");
        }
    }

    /** One person's pay as the figures stand now. The last {@code adjustments} lines are the stored adjustments. */
    record Computed(UUID staffId, String employeeCode, String fullName, int employedDays, BigDecimal unpaidDays,
                    List<PayCalculator.PayLine> lines, int adjustments) {

        BigDecimal total(String kind) {
            return lines.stream().filter(l -> l.kind().equals(kind)).map(PayCalculator.PayLine::amount)
                    .reduce(new BigDecimal("0.00"), BigDecimal::add);
        }

        BigDecimal net() {
            return total("EARNING").subtract(total("DEDUCTION"));
        }

        String signature() {
            return head(employedDays, unpaidDays) + lines.stream().map(l -> part(l.name(), l.kind(), l.amount()))
                    .collect(Collectors.joining(";"));
        }

        static String head(int employedDays, BigDecimal unpaidDays) {
            return employedDays + "|" + unpaidDays.setScale(1, RoundingMode.HALF_UP) + "|";
        }

        static String part(String name, String kind, BigDecimal amount) {
            return name + ":" + kind + ":" + amount.setScale(2, RoundingMode.HALF_UP);
        }
    }

    record Computation(String method, List<Computed> slips, List<String> leftOut, List<String> warnings) {}

    private final JdbcClient jdbc;
    private final AttendanceService attendance;
    private final DocumentNumbers numbers;
    private final AuditSink audit;
    private final ZoneId zone;

    PayRunService(JdbcClient jdbc, AttendanceService attendance, DocumentNumbers numbers, AuditSink audit,
                  @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.attendance = attendance;
        this.numbers = numbers;
        this.audit = audit;
        this.zone = ZoneId.of(zone);
    }

    @Transactional
    UUID create(UUID facilityId, YearMonth month) {
        if (month.isAfter(YearMonth.now(zone))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FUTURE_MONTH", "This month has not started");
        }
        UUID id = Uuid7.next();
        int added = jdbc.sql("""
                insert into pay.run (id, facility_id, month, method, created_by_name) values (?, ?, ?, 'ROSTER', ?)
                on conflict (facility_id, month) do nothing""").params(id, facilityId, month.atDay(1), CurrentUser.name()).update();
        if (added == 0) throw new ApiException(HttpStatus.CONFLICT, "RUN_EXISTS", "There is already a pay run for this month");
        calculate(find(id));
        audit.record("PAYROLL_RUN_CREATED", "PayRun", id);
        return id;
    }

    /** Brings a draft up to date. Typed unpaid days and adjustments are kept. */
    @Transactional
    void recalculate(UUID runId) {
        calculate(draft(runId));
    }

    private void calculate(Run run) {
        Computation now = compute(run);
        Map<UUID, UUID> existing = payslipIds(run.id());
        Set<UUID> keep = now.slips().stream().map(Computed::staffId).collect(Collectors.toSet());
        existing.forEach((staffId, id) -> {
            if (!keep.contains(staffId)) jdbc.sql("delete from pay.payslip where id = ?").param(id).update();
        });
        for (Computed c : now.slips()) {
            UUID id = existing.getOrDefault(c.staffId(), Uuid7.next());
            jdbc.sql("""
                    insert into pay.payslip (id, run_id, staff_id, employee_code, full_name, employed_days, unpaid_days, earnings,
                                             deductions, net)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    on conflict (run_id, staff_id) do update set employee_code = excluded.employee_code, full_name = excluded.full_name,
                        employed_days = excluded.employed_days, unpaid_days = excluded.unpaid_days, earnings = excluded.earnings,
                        deductions = excluded.deductions, net = excluded.net""")
                    .params(id, run.id(), c.staffId(), c.employeeCode(), c.fullName(), c.employedDays(), c.unpaidDays(),
                            c.total("EARNING"), c.total("DEDUCTION"), c.net()).update();
            jdbc.sql("delete from pay.payslip_line where payslip_id = ? and not adjustment").param(id).update();
            for (int i = 0; i < c.lines().size() - c.adjustments(); i++) {
                var line = c.lines().get(i);
                jdbc.sql("insert into pay.payslip_line (id, payslip_id, name, kind, amount, position) values (?, ?, ?, ?, ?, ?)")
                        .params(Uuid7.next(), id, line.name(), line.kind(), line.amount(), i).update();
            }
        }
        jdbc.sql("update pay.run set method = ?, calculated_at = now() where id = ?").params(now.method(), run.id()).update();
    }

    Computation compute(Run run) {
        YearMonth month = YearMonth.from(run.month());
        var counted = attendance.month(run.facilityId(), month);
        Map<UUID, BigDecimal> typed = new HashMap<>();
        jdbc.sql("select staff_id, unpaid_override from pay.payslip where run_id = ? and unpaid_override is not null").param(run.id())
                .query(rs -> { typed.put(rs.getObject(1, UUID.class), rs.getBigDecimal(2)); });

        List<Computed> slips = new ArrayList<>();
        List<String> leftOut = new ArrayList<>(), warnings = new ArrayList<>();
        for (var person : counted.staff()) {
            String who = person.fullName() + " (" + person.employeeCode() + ")";
            // Someone who moved facility may already have been paid for this month by the other one.
            boolean paid = jdbc.sql("""
                    select exists (select 1 from pay.payslip p join pay.run r on r.id = p.run_id
                                   where p.staff_id = ? and r.month = ? and r.status = 'FINALISED' and r.id <> ?)""")
                    .params(person.staffId(), run.month(), run.id()).query(Boolean.class).single();
            if (paid) {
                warnings.add(who + ": already paid for this month at another facility, so not included");
                continue;
            }
            var salary = jdbc.sql("""
                    select id, basic from pay.salary_structure where staff_id = ? and effective_from <= ?
                    order by effective_from desc limit 1""").params(person.staffId(), run.month())
                    .query((rs, i) -> Map.entry(rs.getObject(1, UUID.class), rs.getBigDecimal(2))).optional();
            if (salary.isEmpty()) {
                leftOut.add(who);
                continue;
            }
            BigDecimal employed = BigDecimal.valueOf(person.employedDays());
            BigDecimal unpaid = counted.method().equals("TOTALS")
                    ? typed.getOrDefault(person.staffId(), person.unpaidDays()) : person.unpaidDays();
            unpaid = unpaid.min(employed).setScale(1, RoundingMode.HALF_UP);
            var parts = jdbc.sql("""
                    select c.name, c.kind, c.calc, l.value from pay.salary_line l join pay.component c on c.id = l.component_id
                    where l.structure_id = ? order by c.kind desc, c.name""").param(salary.get().getKey())
                    .query((rs, i) -> new PayCalculator.SalaryPart(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4)))
                    .list();
            List<PayCalculator.PayLine> lines = new ArrayList<>(
                    PayCalculator.lines(salary.get().getValue(), parts, employed.subtract(unpaid), month.lengthOfMonth()));
            var adjustments = adjustments(run.id(), person.staffId());
            lines.addAll(adjustments);
            slips.add(new Computed(person.staffId(), person.employeeCode(), person.fullName(), person.employedDays(), unpaid, lines,
                    adjustments.size()));
            if (!person.unmarked().isEmpty()) warnings.add(who + ": " + person.unmarked().size() + " days not marked");
            if (person.pendingLeave() > 0) warnings.add(who + ": leave waiting for a decision");
        }
        return new Computation(counted.method(), slips, leftOut, warnings);
    }

    private List<PayCalculator.PayLine> adjustments(UUID runId, UUID staffId) {
        return jdbc.sql("""
                select l.name, l.kind, l.amount from pay.payslip_line l join pay.payslip p on p.id = l.payslip_id
                where p.run_id = ? and p.staff_id = ? and l.adjustment order by l.position, l.id""").params(runId, staffId)
                .query((rs, i) -> new PayCalculator.PayLine(rs.getString(1), rs.getString(2), rs.getBigDecimal(3))).list();
    }

    /** Pays only what was reviewed: if anything behind the draft has changed since, it must be recalculated first. */
    @Transactional
    void finalise(UUID runId) {
        Run run = draft(runId);
        if (!YearMonth.from(run.month()).isBefore(YearMonth.now(zone))) {
            throw new ApiException(HttpStatus.CONFLICT, "MONTH_NOT_OVER", "Finalise after the month has ended");
        }
        attendance.hold(run.facilityId());
        Computation now = compute(run);
        Map<UUID, UUID> ids = payslipIds(runId);
        boolean same = now.slips().size() == ids.size() && now.slips().stream()
                .allMatch(c -> ids.containsKey(c.staffId()) && c.signature().equals(stored(ids.get(c.staffId()))));
        if (!same) {
            throw new ApiException(HttpStatus.CONFLICT, "STALE_DRAFT",
                    "Something changed since this draft was calculated. Recalculate and check it again");
        }
        if (now.slips().isEmpty()) throw new ApiException(HttpStatus.CONFLICT, "NOTHING_TO_PAY", "This run has no payslips");
        now.slips().stream().filter(c -> c.net().signum() < 0).findFirst().ifPresent(c -> {
            throw new ApiException(HttpStatus.CONFLICT, "NEGATIVE_NET", "Net pay is below zero for " + c.fullName());
        });
        for (Computed c : now.slips()) {
            jdbc.sql("update pay.payslip set number = ? where id = ?").params(numbers.next("PAY"), ids.get(c.staffId())).update();
        }
        jdbc.sql("update pay.run set status = 'FINALISED', finalised_by_name = ?, finalised_at = now() where id = ?")
                .params(CurrentUser.name(), runId).update();
        attendance.lock(run.facilityId(), YearMonth.from(run.month()));
        audit.record("PAYROLL_RUN_FINALISED", "PayRun", runId);
    }

    private String stored(UUID payslipId) {
        String head = jdbc.sql("select employed_days, unpaid_days from pay.payslip where id = ?").param(payslipId)
                .query((rs, i) -> Computed.head(rs.getInt(1), rs.getBigDecimal(2))).single();
        return head + String.join(";", jdbc.sql("select name, kind, amount from pay.payslip_line where payslip_id = ? order by position, id")
                .param(payslipId).query((rs, i) -> Computed.part(rs.getString(1), rs.getString(2), rs.getBigDecimal(3))).list());
    }

    private Map<UUID, UUID> payslipIds(UUID runId) {
        Map<UUID, UUID> out = new HashMap<>();
        jdbc.sql("select staff_id, id from pay.payslip where run_id = ?").param(runId)
                .query(rs -> { out.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)); });
        return out;
    }

    Run find(UUID id) {
        return query(id, "");
    }

    /** Locks the run so that changes to it and finalising happen one at a time. */
    Run draft(UUID id) {
        Run run = query(id, " for update");
        if (run.finalised()) throw new ApiException(HttpStatus.CONFLICT, "RUN_FINALISED", "This pay run is finalised and cannot change");
        return run;
    }

    private Run query(UUID id, String suffix) {
        return jdbc.sql("select id, facility_id, month, status from pay.run where id = ?" + suffix).param(id)
                .query((rs, i) -> new Run(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class),
                        rs.getString(4))).optional().orElseThrow(() -> ApiException.notFound("Pay run"));
    }
}
