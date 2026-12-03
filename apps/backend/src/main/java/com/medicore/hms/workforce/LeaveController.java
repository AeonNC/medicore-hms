package com.medicore.hms.workforce;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** HR's side of leave: types, entering requests for anyone, deciding them. */
@RestController
@RequestMapping("/api/v1/hr")
@Tag(name = "Leave")
class LeaveController {

    record LeaveTypeRequest(@NotBlank @Size(max = 60) String name, boolean paid, @DecimalMin("0.5") @Digits(integer = 3, fraction = 1) BigDecimal yearlyDays,
                            @DecimalMin("0.5") @Digits(integer = 3, fraction = 1) BigDecimal carryForwardDays, boolean active) {}

    record LeaveRequestBody(UUID staffId, @NotNull UUID typeId, @NotNull LocalDate from, @NotNull LocalDate to, boolean halfDay,
                            @Size(max = 300) String reason) {}

    record LeaveDecisionRequest(boolean approve, @Size(max = 300) String note) {}

    private final LeaveService leave;
    private final WorkRules rules;
    private final JdbcClient jdbc;
    private final AuditSink audit;

    LeaveController(LeaveService leave, WorkRules rules, JdbcClient jdbc, AuditSink audit) {
        this.leave = leave;
        this.rules = rules;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping("/leave-types")
    @PreAuthorize("hasAuthority('leave.approve')")
    List<LeaveService.LeaveTypeView> types() {
        return leave.types();
    }

    /** Leave types are shared by every facility, so only a hospital-wide grant may change them. */
    @PostMapping("/leave-types")
    @PreAuthorize("hasAuthority('leave.approve')")
    @ResponseStatus(HttpStatus.CREATED)
    LeaveService.LeaveTypeView addType(@Valid @RequestBody LeaveTypeRequest req) {
        FacilityScope.require(null, "leave.approve");
        UUID id = Uuid7.next();
        jdbc.sql("insert into hr.leave_type (id, name, paid, yearly_days, carry_forward_days, active) values (?, ?, ?, ?, ?, ?)")
                .params(id, req.name().trim(), req.paid(), req.yearlyDays(), carry(req), req.active()).update();
        audit.record("LEAVE_TYPE_ADDED", "LeaveType", id);
        return new LeaveService.LeaveTypeView(id, req.name().trim(), req.paid(), req.yearlyDays(), carry(req), req.active());
    }

    /** Carrying days forward only makes sense for a type with a yearly limit. */
    private static BigDecimal carry(LeaveTypeRequest req) {
        return req.yearlyDays() == null ? null : req.carryForwardDays();
    }

    /** Paid or unpaid cannot be changed afterwards: it would silently change the pay of leave already taken. */
    @PutMapping("/leave-types/{id}")
    @PreAuthorize("hasAuthority('leave.approve')")
    LeaveService.LeaveTypeView changeType(@PathVariable UUID id, @Valid @RequestBody LeaveTypeRequest req) {
        FacilityScope.require(null, "leave.approve");
        int changed = jdbc.sql("update hr.leave_type set name = ?, yearly_days = ?, carry_forward_days = ?, active = ? where id = ?")
                .params(req.name().trim(), req.yearlyDays(), carry(req), req.active(), id).update();
        if (changed == 0) throw ApiException.notFound("Leave type");
        audit.record("LEAVE_TYPE_CHANGED", "LeaveType", id);
        return leave.types().stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }

    @GetMapping("/leave")
    @PreAuthorize("hasAuthority('leave.approve')")
    List<LeaveService.LeaveView> list(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "leave.approve");
        return leave.atFacility(facilityId);
    }

    @GetMapping("/leave/balances")
    @PreAuthorize("hasAuthority('leave.approve')")
    List<LeaveService.LeaveBalance> balances(@RequestParam UUID staffId, @RequestParam(required = false) LocalDate day) {
        FacilityScope.require(rules.staff(staffId).facilityId(), "leave.approve");
        return leave.balances(staffId, day != null ? day : rules.today());
    }

    @PostMapping("/leave")
    @PreAuthorize("hasAuthority('leave.approve')")
    @ResponseStatus(HttpStatus.CREATED)
    LeaveService.LeaveView enter(@Valid @RequestBody LeaveRequestBody req) {
        if (req.staffId() == null) throw new ApiException(HttpStatus.BAD_REQUEST, "STAFF_REQUIRED", "Choose the staff member");
        FacilityScope.require(rules.staff(req.staffId()).facilityId(), "leave.approve");
        return leave.request(req.staffId(), req.typeId(), req.from(), req.to(), req.halfDay(), req.reason());
    }

    @PostMapping("/leave/{id}/decision")
    @PreAuthorize("hasAuthority('leave.approve')")
    LeaveService.LeaveView decide(@PathVariable UUID id, @Valid @RequestBody LeaveDecisionRequest req) {
        FacilityScope.require(leave.facilityOf(id), "leave.approve");
        return leave.decide(id, req.approve(), req.note());
    }

    @PostMapping("/leave/{id}/cancel")
    @PreAuthorize("hasAuthority('leave.approve')")
    LeaveService.LeaveView cancel(@PathVariable UUID id) {
        FacilityScope.require(leave.facilityOf(id), "leave.approve");
        return leave.cancel(id, null);
    }
}
