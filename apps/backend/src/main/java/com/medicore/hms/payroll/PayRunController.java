package com.medicore.hms.payroll;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payroll")
@Tag(name = "Pay runs")
class PayRunController {

    record PayRunRequest(@NotNull UUID facilityId, @NotNull @Pattern(regexp = "\\d{4}-(0[1-9]|1[0-2])") String month) {}

    record AdjustmentRequest(@NotBlank @Size(max = 60) String name, @NotNull @Pattern(regexp = "EARNING|DEDUCTION") String kind,
                             @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amount,
                             @NotBlank @Size(max = 300) String reason) {}

    record UnpaidDaysRequest(@DecimalMin("0") @Digits(integer = 3, fraction = 1) BigDecimal days) {}

    record PayRunSummary(UUID id, LocalDate month, String status, String method, int people, BigDecimal earnings, BigDecimal deductions,
                         BigDecimal net, String createdBy, String finalisedBy) {}

    /** @param leftOut staff with no salary for the month, who are not paid by this run */
    record PayRunView(PayRunSummary run, List<Payslips.PayslipView> payslips, List<String> leftOut, List<String> warnings) {}

    private static final String SUMMARY = """
            select r.id, r.month, r.status, r.method, count(p.id), coalesce(sum(p.earnings), 0), coalesce(sum(p.deductions), 0),
                   coalesce(sum(p.net), 0), r.created_by_name, r.finalised_by_name
            from pay.run r left join pay.payslip p on p.run_id = r.id\s""";

    private final JdbcClient jdbc;
    private final PayRunService runs;
    private final Payslips payslips;
    private final PayrollRules rules;
    private final AuditSink audit;

    PayRunController(JdbcClient jdbc, PayRunService runs, Payslips payslips, PayrollRules rules, AuditSink audit) {
        this.jdbc = jdbc;
        this.runs = runs;
        this.payslips = payslips;
        this.rules = rules;
        this.audit = audit;
    }

    @GetMapping("/runs")
    @PreAuthorize("hasAuthority('payroll.manage')")
    List<PayRunSummary> list(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "payroll.manage");
        return summaries("where r.facility_id = ? group by r.id order by r.month desc limit 36", facilityId);
    }

    @PostMapping("/runs")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    PayRunView create(@Valid @RequestBody PayRunRequest req) {
        FacilityScope.require(req.facilityId(), "payroll.manage");
        return view(runs.create(req.facilityId(), YearMonth.parse(req.month())));
    }

    @GetMapping("/runs/{id}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    PayRunView get(@PathVariable UUID id) {
        allow(runs.find(id), "payroll.manage");
        return view(id);
    }

    @PostMapping("/runs/{id}/recalculate")
    @PreAuthorize("hasAuthority('payroll.manage')")
    PayRunView recalculate(@PathVariable UUID id) {
        allow(runs.find(id), "payroll.manage");
        runs.recalculate(id);
        return view(id);
    }

    @PostMapping("/runs/{id}/finalise")
    @PreAuthorize("hasAuthority('payroll.finalise')")
    PayRunView finalise(@PathVariable UUID id) {
        allow(runs.find(id), "payroll.finalise");
        runs.finalise(id);
        return view(id);
    }

    @DeleteMapping("/runs/{id}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void delete(@PathVariable UUID id) {
        allow(runs.find(id), "payroll.manage");
        runs.draft(id);
        // Deleting would drop an adjustment or typed days on one's own payslip.
        boolean mine = rules.own().map(staffId -> jdbc.sql("""
                select exists (select 1 from pay.payslip p where p.run_id = ? and p.staff_id = ?
                               and (p.unpaid_override is not null
                                    or exists (select 1 from pay.payslip_line l where l.payslip_id = p.id and l.adjustment)))""")
                .params(id, staffId).query(Boolean.class).single()).orElse(false);
        if (mine) throw ownPayslip();
        jdbc.sql("delete from pay.run where id = ?").param(id).update();
        audit.record("PAYROLL_RUN_DELETED", "PayRun", id);
    }

    @PostMapping("/payslips/{id}/adjustments")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    PayRunView adjust(@PathVariable UUID id, @Valid @RequestBody AdjustmentRequest req) {
        UUID run = editable(id);
        // Positions from 1000 keep adjustments after the calculated lines.
        jdbc.sql("""
                insert into pay.payslip_line (id, payslip_id, name, kind, amount, adjustment, reason, position)
                values (?, ?, ?, ?, ?, true, ?,
                        (select coalesce(max(position), 999) + 1 from pay.payslip_line where payslip_id = ? and adjustment))""")
                .params(Uuid7.next(), id, req.name().trim(), req.kind(), req.amount(), req.reason().trim(), id).update();
        audit.record("PAYROLL_ADJUSTMENT_ADDED", "Payslip", id);
        runs.recalculate(run);
        return view(run);
    }

    @DeleteMapping("/adjustments/{lineId}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    PayRunView removeAdjustment(@PathVariable UUID lineId) {
        UUID payslip = jdbc.sql("select payslip_id from pay.payslip_line where id = ? and adjustment").param(lineId)
                .query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("Adjustment"));
        UUID run = editable(payslip);
        jdbc.sql("delete from pay.payslip_line where id = ?").param(lineId).update();
        audit.record("PAYROLL_ADJUSTMENT_REMOVED", "Payslip", payslip);
        runs.recalculate(run);
        return view(run);
    }

    @PutMapping("/payslips/{id}/unpaid-days")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    PayRunView unpaidDays(@PathVariable UUID id, @Valid @RequestBody UnpaidDaysRequest req) {
        UUID run = editable(id);
        var slip = jdbc.sql("select r.method, p.employed_days from pay.payslip p join pay.run r on r.id = p.run_id where p.id = ?")
                .param(id).query((rs, i) -> Map.entry(rs.getString(1), rs.getInt(2))).single();
        if (!slip.getKey().equals("TOTALS")) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_TOTALS", "Unpaid days are typed only under monthly totals");
        }
        if (req.days() != null && req.days().compareTo(BigDecimal.valueOf(slip.getValue())) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "TOO_MANY_DAYS", "More unpaid days than days employed");
        }
        jdbc.sql("update pay.payslip set unpaid_override = ? where id = ?").params(req.days(), id).update();
        audit.record("PAYROLL_UNPAID_DAYS_SET", "Payslip", id);
        runs.recalculate(run);
        return view(run);
    }

    /** Checks the caller may change this draft payslip and returns its run. */
    private UUID editable(UUID payslipId) {
        var found = jdbc.sql("select run_id, staff_id from pay.payslip where id = ?").param(payslipId)
                .query((rs, i) -> Map.entry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).optional()
                .orElseThrow(() -> ApiException.notFound("Payslip"));
        allow(runs.find(found.getKey()), "payroll.manage");
        runs.draft(found.getKey());
        if (rules.isOwn(found.getValue())) throw ownPayslip();
        return found.getKey();
    }

    private static void allow(PayRunService.Run run, String permission) {
        FacilityScope.require(run.facilityId(), permission);
    }

    private static ApiException ownPayslip() {
        return new ApiException(HttpStatus.FORBIDDEN, "OWN_PAYSLIP", "Someone else must change your own payslip");
    }

    private PayRunView view(UUID id) {
        var run = runs.find(id);
        var summary = summaries("where r.id = ? group by r.id", id).getFirst();
        var now = run.finalised() ? null : runs.compute(run);
        return new PayRunView(summary, payslips.ofRun(id), now == null ? List.of() : now.leftOut(),
                now == null ? List.of() : now.warnings());
    }

    private List<PayRunSummary> summaries(String where, UUID param) {
        return jdbc.sql(SUMMARY + where).param(param).query((rs, i) -> new PayRunSummary(rs.getObject(1, UUID.class),
                rs.getObject(2, LocalDate.class), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBigDecimal(6),
                rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getString(9), rs.getString(10))).list();
    }
}
