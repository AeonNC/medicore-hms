package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PayrollIT extends WorkforceTest {

    private static final String PAY = "/api/v1/payroll";

    private final YearMonth month = YearMonth.now(ZONE).minusMonths(1);
    /** Calendar days; basic is set to 1000 a day so the figures are easy to read. */
    private final int days = month.lengthOfMonth();

    private String component(String kind, String calc) throws Exception {
        return read(call(POST, PAY + "/components", admin, "{\"name\":\"C%s\",\"kind\":\"%s\",\"calc\":\"%s\"}".formatted(code(), kind, calc))
                .andExpect(status().isCreated()), "$.id");
    }

    private static String line(String component, int value) {
        return "{\"componentId\":\"%s\",\"value\":%d}".formatted(component, value);
    }

    private static String salaryJson(YearMonth from, int basic, String... lines) {
        return "{\"from\":\"%s\",\"basic\":%d,\"lines\":[%s]}".formatted(from.atDay(1), basic, String.join(",", lines));
    }

    private void salary(String staff, String... lines) throws Exception {
        call(POST, PAY + "/salaries/" + staff, hr, salaryJson(month, days * 1000, lines)).andExpect(status().isCreated());
    }

    private String runJson(YearMonth of) {
        return "{\"facilityId\":\"%s\",\"month\":\"%s\"}".formatted(facility, of);
    }

    private String run() throws Exception {
        return read(call(POST, PAY + "/runs", hr, runJson(month)).andExpect(status().isCreated()), "$.run.id");
    }

    private String slip(String run) throws Exception {
        return read(call(GET, PAY + "/runs/" + run, hr), "$.payslips[0].id");
    }

    private void unpaidLeave(LocalDate day) throws Exception {
        String id = read(call(POST, "/api/v1/hr/leave", hr, leave(staffId, leaveType(false, "null"), day, day, false))
                .andExpect(status().isCreated()), "$.id");
        call(POST, "/api/v1/hr/leave/%s/decision".formatted(id), hr, "{\"approve\":true}").andExpect(status().isOk());
    }

    private static String adjustment(String kind, int amount) {
        return "{\"name\":\"Correction\",\"kind\":\"%s\",\"amount\":%d,\"reason\":\"Agreed\"}".formatted(kind, amount);
    }

    @Test
    void payIsReducedByUnpaidDaysAndTotalsMatchThePayslips() throws Exception {
        salary(staffId, line(component("EARNING", "PERCENT"), 10), line(component("EARNING", "FIXED"), days * 100),
                line(component("DEDUCTION", "PERCENT"), 12), line(component("DEDUCTION", "FIXED"), 500));
        unpaidLeave(pastMonday());
        unpaidLeave(pastMonday().plusDays(1));
        int paid = days - 2;
        double earnings = paid * 1200.0, deductions = paid * 120.0 + 500;
        call(GET, PAY + "/runs/" + run(), hr)
                .andExpect(jsonPath("$.payslips[0].unpaidDays").value(2.0))
                .andExpect(jsonPath("$.payslips[0].earnings").value(earnings))
                .andExpect(jsonPath("$.payslips[0].deductions").value(deductions))
                .andExpect(jsonPath("$.payslips[0].net").value(earnings - deductions))
                .andExpect(jsonPath("$.run.net").value(earnings - deductions))
                .andExpect(jsonPath("$.run.people").value(1));
        call(POST, PAY + "/runs", hr, runJson(month)).andExpect(jsonPath("$.code").value("RUN_EXISTS"));
        call(POST, PAY + "/runs", hr, runJson(month.plusMonths(2))).andExpect(jsonPath("$.code").value("FUTURE_MONTH"));
    }

    @Test
    void aFinalisedRunCannotChangeAndItsOwnerSeesThePayslip() throws Exception {
        salary(staffId);
        String run = run(), slip = slip(run);
        call(GET, "/api/v1/my-work/payslips", nurse).andExpect(jsonPath("$.length()").value(0));
        call(POST, PAY + "/runs/%s/finalise".formatted(run), hr).andExpect(status().isOk())
                .andExpect(jsonPath("$.run.status").value("FINALISED"))
                .andExpect(jsonPath("$.payslips[0].number").value(org.hamcrest.Matchers.startsWith("PAY/")));
        call(GET, "/api/v1/my-work/payslips", nurse).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].net").value(days * 1000.0));
        call(GET, "/api/v1/my-work/payslips", bearer(userWithStaff())).andExpect(jsonPath("$.length()").value(0));

        call(POST, PAY + "/runs/%s/recalculate".formatted(run), hr).andExpect(jsonPath("$.code").value("RUN_FINALISED"));
        call(DELETE, PAY + "/runs/" + run, hr).andExpect(jsonPath("$.code").value("RUN_FINALISED"));
        call(POST, PAY + "/payslips/%s/adjustments".formatted(slip), hr, adjustment("EARNING", 1))
                .andExpect(jsonPath("$.code").value("RUN_FINALISED"));
        call(POST, PAY + "/salaries/" + staffId, hr, salaryJson(month, 1)).andExpect(jsonPath("$.code").value("MONTH_LOCKED"));
        call(PUT, "/api/v1/hr/attendance", hr, "{\"staffId\":\"%s\",\"date\":\"%s\",\"status\":\"ABSENT\"}"
                .formatted(staffId, pastMonday())).andExpect(jsonPath("$.code").value("MONTH_LOCKED"));
        for (String sql : new String[]{"update pay.payslip set net = 1 where id = ?::uuid",
                "delete from pay.payslip_line where payslip_id = ?::uuid",
                "insert into pay.payslip_line (id, payslip_id, name, kind, amount, position) values (gen_random_uuid(), ?::uuid, 'x', 'EARNING', 1, 9)"}) {
            assertThatThrownBy(() -> jdbc.sql(sql).param(slip).update()).isInstanceOf(DataAccessException.class);
        }
        assertThatThrownBy(() -> jdbc.sql("update pay.run set status = 'DRAFT' where id = ?::uuid").param(run).update())
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.sql("select count(*) from audit.audit_log where action like 'PAYROLL%' and detail::text like ?")
                .param("%" + days * 1000 + "%").query(Long.class).single()).isZero();
    }

    private String userWithStaff() throws Exception {
        String name = user("NURSE");
        staff(name);
        return name;
    }

    @Test
    void aMonthIsFinalisedOnlyAfterItEndsAndOnlyOnCurrentFigures() throws Exception {
        salary(staffId);
        String current = read(call(POST, PAY + "/runs", hr, runJson(YearMonth.now(ZONE))).andExpect(status().isCreated()), "$.run.id");
        call(POST, PAY + "/runs/%s/finalise".formatted(current), hr).andExpect(jsonPath("$.code").value("MONTH_NOT_OVER"));

        String run = run();
        unpaidLeave(pastMonday());
        call(POST, PAY + "/runs/%s/finalise".formatted(run), hr).andExpect(jsonPath("$.code").value("STALE_DRAFT"));
        call(POST, PAY + "/runs/%s/recalculate".formatted(run), hr).andExpect(jsonPath("$.payslips[0].unpaidDays").value(1.0));
        call(POST, PAY + "/runs/%s/finalise".formatted(run), hr).andExpect(status().isOk());
    }

    @Test
    void adjustmentsSurviveRecalculationAndNetPayCannotBeNegative() throws Exception {
        salary(staffId);
        String run = run(), slip = slip(run);
        call(POST, PAY + "/payslips/%s/adjustments".formatted(slip), hr, adjustment("DEDUCTION", days * 1000 + 1))
                .andExpect(status().isCreated());
        call(POST, PAY + "/runs/%s/recalculate".formatted(run), hr).andExpect(jsonPath("$.payslips[0].net").value(-1.0));
        call(POST, PAY + "/runs/%s/finalise".formatted(run), hr).andExpect(jsonPath("$.code").value("NEGATIVE_NET"));
        String added = read(call(GET, PAY + "/runs/" + run, hr), "$.payslips[0].lines[1].id");
        call(DELETE, PAY + "/adjustments/" + added, hr).andExpect(status().isOk())
                .andExpect(jsonPath("$.payslips[0].net").value(days * 1000.0));
    }

    @Test
    void staffWithoutASalaryAreListedAndNotPaid() throws Exception {
        String run = run();
        call(GET, PAY + "/runs/" + run, hr).andExpect(jsonPath("$.payslips.length()").value(0))
                .andExpect(jsonPath("$.leftOut[0]").value(org.hamcrest.Matchers.containsString("Sister Roster")));
        call(POST, PAY + "/runs/%s/finalise".formatted(run), hr).andExpect(jsonPath("$.code").value("NOTHING_TO_PAY"));
        call(DELETE, PAY + "/runs/" + run, hr).andExpect(status().isNoContent());
    }

    @Test
    void underMonthlyTotalsTheTypedUnpaidDaysDecidePay() throws Exception {
        salary(staffId);
        String run = run(), slip = slip(run);
        String url = PAY + "/payslips/%s/unpaid-days".formatted(slip);
        call(PUT, url, hr, "{\"days\":3}").andExpect(jsonPath("$.code").value("NOT_TOTALS"));
        call(DELETE, PAY + "/runs/" + run, hr).andExpect(status().isNoContent());

        jdbc.sql("insert into hr.attendance_method (facility_id, effective_from, method) values (?, ?, 'TOTALS')")
                .params(facility, month.atDay(1)).update();
        run = run();
        url = PAY + "/payslips/%s/unpaid-days".formatted(slip(run));
        call(PUT, url, hr, "{\"days\":%d}".formatted(days + 1)).andExpect(jsonPath("$.code").value("TOO_MANY_DAYS"));
        call(PUT, url, hr, "{\"days\":3}").andExpect(status().isOk()).andExpect(jsonPath("$.payslips[0].net").value((days - 3) * 1000.0));
        call(POST, PAY + "/runs/%s/recalculate".formatted(run), hr).andExpect(jsonPath("$.payslips[0].unpaidDays").value(3.0));
        call(PUT, url, hr, "{\"days\":null}").andExpect(jsonPath("$.payslips[0].unpaidDays").value(0.0));
    }

    @Test
    void onlyPayrollRolesSeeSalariesAndOnlyHrFinalises() throws Exception {
        salary(staffId);
        String officer = bearer(userAt(facility, "PAYROLL_OFFICER"));
        String run = read(call(POST, PAY + "/runs", officer, runJson(month)).andExpect(status().isCreated()), "$.run.id");
        call(POST, PAY + "/runs/%s/finalise".formatted(run), officer).andExpect(status().isForbidden());
        String hospitalAdmin = bearer(userAt(facility, "HOSPITAL_ADMIN"));
        for (String other : new String[]{nurse, hospitalAdmin, bearer(userAt(facility(), "HR_MANAGER"))}) {
            call(GET, PAY + "/runs/" + run, other).andExpect(status().isForbidden());
            call(GET, PAY + "/salaries/" + staffId, other).andExpect(status().isForbidden());
            call(GET, PAY + "/salaries?facilityId=" + facility, other).andExpect(status().isForbidden());
        }
        // Payroll rights are privileged: an administrator without them cannot hand them out.
        UUID someone = jdbc.sql("select id from iam.user_account where username = ?").param(user()).query(UUID.class).single();
        call(PUT, "/api/v1/admin/users/%s/roles".formatted(someone), bearer(user("HOSPITAL_ADMIN")), "{\"roles\":[\"PAYROLL_OFFICER\"]}")
                .andExpect(jsonPath("$.code").value("PRIVILEGE_ESCALATION"));
        // A hospital-wide list of components is changed only with a hospital-wide grant.
        call(POST, PAY + "/components", officer, "{\"name\":\"C%s\",\"kind\":\"EARNING\",\"calc\":\"FIXED\"}".formatted(code()))
                .andExpect(status().isForbidden());
    }

    @Test
    void nobodyChangesTheirOwnPay() throws Exception {
        String ownName = userAt(facility, "HR_MANAGER");
        String own = staff(ownName), ownHr = bearer(ownName);
        call(POST, PAY + "/salaries/" + own, ownHr, salaryJson(month, 5000)).andExpect(jsonPath("$.code").value("OWN_SALARY"));
        salary(own);
        String run = run(), slip = slip(run);
        call(POST, PAY + "/payslips/%s/adjustments".formatted(slip), ownHr, adjustment("EARNING", 100))
                .andExpect(jsonPath("$.code").value("OWN_PAYSLIP"));
        String added = read(call(POST, PAY + "/payslips/%s/adjustments".formatted(slip), hr, adjustment("DEDUCTION", 100)),
                "$.payslips[0].lines[1].id");
        call(DELETE, PAY + "/adjustments/" + added, ownHr).andExpect(jsonPath("$.code").value("OWN_PAYSLIP"));
        call(DELETE, PAY + "/runs/" + run, ownHr).andExpect(jsonPath("$.code").value("OWN_PAYSLIP"));
    }

    @Test
    void aMonthIsNotPaidTwiceWhenSomeoneMovesFacility() throws Exception {
        salary(staffId);
        call(POST, PAY + "/runs/%s/finalise".formatted(run()), hr).andExpect(status().isOk());
        UUID other = facility();
        jdbc.sql("update hr.staff set facility_id = ? where id = ?::uuid").params(other, staffId).update();
        call(POST, PAY + "/runs", bearer(userAt(other, "HR_MANAGER")), "{\"facilityId\":\"%s\",\"month\":\"%s\"}".formatted(other, month))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.payslips.length()").value(0))
                .andExpect(jsonPath("$.warnings[0]").value(org.hamcrest.Matchers.containsString("already paid")));
    }

    @Test
    void selfServiceIsRefusedWhileSignInSetUpIsPending() throws Exception {
        jdbc.sql("update iam.user_account set must_change_password = true where username = ?").param(nurseName).update();
        call(GET, "/api/v1/my-work/payslips", bearer(nurseName)).andExpect(status().isForbidden());
    }
}
