package com.medicore.hms.payroll;

import com.medicore.hms.platform.*;
import com.medicore.hms.workforce.StaffDirectory;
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
import java.util.*;

/** Pay components shared by the hospital, and each staff member's salary structure. */
@RestController
@RequestMapping("/api/v1/payroll")
@Tag(name = "Salaries")
class SalaryController {

    record PayComponentRequest(@NotBlank @Size(max = 60) String name, @NotNull @Pattern(regexp = "EARNING|DEDUCTION") String kind,
                               @NotNull @Pattern(regexp = "FIXED|PERCENT") String calc) {}

    record PayComponentStateRequest(boolean active) {}

    record PayComponentView(UUID id, String name, String kind, String calc, boolean active) {}

    record SalaryLineRequest(@NotNull UUID componentId,
                             @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal value) {}

    record SalaryRequest(@NotNull LocalDate from, @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal basic,
                         @NotNull @Size(max = 30) List<@Valid SalaryLineRequest> lines) {}

    record SalaryLineView(UUID componentId, String name, String kind, String calc, BigDecimal value) {}

    record SalaryView(UUID staffId, LocalDate from, BigDecimal basic, List<SalaryLineView> lines) {}

    private final JdbcClient jdbc;
    private final StaffDirectory staff;
    private final PayrollRules rules;
    private final AuditSink audit;

    SalaryController(JdbcClient jdbc, StaffDirectory staff, PayrollRules rules, AuditSink audit) {
        this.jdbc = jdbc;
        this.staff = staff;
        this.rules = rules;
        this.audit = audit;
    }

    @GetMapping("/components")
    @PreAuthorize("hasAuthority('payroll.manage')")
    List<PayComponentView> components() {
        return jdbc.sql("select id, name, kind, calc, active from pay.component order by kind desc, name")
                .query((rs, i) -> new PayComponentView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5))).list();
    }

    /** Components are shared by every facility, so only a hospital-wide grant may change them. */
    @PostMapping("/components")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    PayComponentView addComponent(@Valid @RequestBody PayComponentRequest req) {
        FacilityScope.require(null, "payroll.manage");
        UUID id = Uuid7.next();
        jdbc.sql("insert into pay.component (id, name, kind, calc) values (?, ?, ?, ?)")
                .params(id, req.name().trim(), req.kind(), req.calc()).update();
        audit.record("PAYROLL_COMPONENT_ADDED", "PayComponent", id);
        return new PayComponentView(id, req.name().trim(), req.kind(), req.calc(), true);
    }

    @PutMapping("/components/{id}/active")
    @PreAuthorize("hasAuthority('payroll.manage')")
    PayComponentView componentState(@PathVariable UUID id, @RequestBody PayComponentStateRequest req) {
        FacilityScope.require(null, "payroll.manage");
        if (jdbc.sql("update pay.component set active = ? where id = ?").params(req.active(), id).update() == 0) {
            throw ApiException.notFound("Pay component");
        }
        audit.record("PAYROLL_COMPONENT_CHANGED", "PayComponent", id);
        return components().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    /** The newest structure of each staff member of the facility. */
    @GetMapping("/salaries")
    @PreAuthorize("hasAuthority('payroll.manage')")
    List<SalaryView> salaries(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "payroll.manage");
        return structures("""
                select distinct on (s.staff_id) s.id, s.staff_id, s.effective_from, s.basic
                from pay.salary_structure s join hr.staff h on h.id = s.staff_id where h.facility_id = ?
                order by s.staff_id, s.effective_from desc""", facilityId);
    }

    @GetMapping("/salaries/{staffId}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    List<SalaryView> history(@PathVariable UUID staffId) {
        FacilityScope.require(member(staffId).facilityId(), "payroll.manage");
        return structures("""
                select id, staff_id, effective_from, basic from pay.salary_structure where staff_id = ?
                order by effective_from desc""", staffId);
    }

    @PostMapping("/salaries/{staffId}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    List<SalaryView> save(@PathVariable UUID staffId, @Valid @RequestBody SalaryRequest req) {
        var member = member(staffId);
        FacilityScope.require(member.facilityId(), "payroll.manage");
        if (rules.isOwn(staffId)) throw new ApiException(HttpStatus.FORBIDDEN, "OWN_SALARY", "Someone else must set your salary");
        LocalDate from = req.from().withDayOfMonth(1);
        boolean paid = jdbc.sql("select exists (select 1 from pay.run where facility_id = ? and status = 'FINALISED' and month >= ?)")
                .params(member.facilityId(), from).query(Boolean.class).single();
        if (paid) throw new ApiException(HttpStatus.CONFLICT, "MONTH_LOCKED", "Pay for that month is finalised; start from a later month");
        UUID id = jdbc.sql("""
                insert into pay.salary_structure (id, staff_id, effective_from, basic, created_by_name) values (?, ?, ?, ?, ?)
                on conflict (staff_id, effective_from) do update set basic = excluded.basic,
                    created_by_name = excluded.created_by_name, created_at = now()
                returning id""").params(Uuid7.next(), staffId, from, req.basic(), CurrentUser.name()).query(UUID.class).single();
        jdbc.sql("delete from pay.salary_line where structure_id = ?").param(id).update();
        for (SalaryLineRequest line : req.lines()) {
            int added = jdbc.sql("""
                    insert into pay.salary_line (structure_id, component_id, value)
                    select ?, id, ? from pay.component where id = ? and active""")
                    .params(id, line.value(), line.componentId()).update();
            if (added == 0) throw ApiException.notFound("Pay component");
        }
        // No figures in the audit trail: it is read by people who may not see salaries.
        audit.record("PAYROLL_SALARY_SET", "Staff", staffId);
        return history(staffId);
    }

    private StaffDirectory.StaffSummary member(UUID staffId) {
        return staff.find(staffId).orElseThrow(() -> ApiException.notFound("Staff member"));
    }

    private List<SalaryView> structures(String query, UUID param) {
        return jdbc.sql(query).param(param).query((rs, i) -> new SalaryView(rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class),
                rs.getBigDecimal(4), lines(rs.getObject(1, UUID.class)))).list();
    }

    private List<SalaryLineView> lines(UUID structureId) {
        return jdbc.sql("""
                select c.id, c.name, c.kind, c.calc, l.value from pay.salary_line l join pay.component c on c.id = l.component_id
                where l.structure_id = ? order by c.kind desc, c.name""")
                .param(structureId).query((rs, i) -> new SalaryLineView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getBigDecimal(5))).list();
    }
}
