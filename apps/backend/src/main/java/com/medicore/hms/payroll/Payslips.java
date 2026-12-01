package com.medicore.hms.payroll;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Reading stored payslips. Callers check who may see them. */
@Component
class Payslips {

    record PayLineView(UUID id, String name, String kind, BigDecimal amount, boolean adjustment, String reason) {}

    record PayslipView(UUID id, UUID staffId, String employeeCode, String fullName, LocalDate month, String number, int employedDays,
                       BigDecimal unpaidDays, boolean unpaidTyped, BigDecimal earnings, BigDecimal deductions, BigDecimal net,
                       List<PayLineView> lines) {}

    private static final String SLIP = """
            select p.id, p.staff_id, p.employee_code, p.full_name, r.month, p.number, p.employed_days, p.unpaid_days,
                   p.unpaid_override is not null, p.earnings, p.deductions, p.net
            from pay.payslip p join pay.run r on r.id = p.run_id\s""";

    private final JdbcClient jdbc;

    Payslips(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<PayslipView> ofRun(UUID runId) {
        return query(SLIP + "where p.run_id = ? order by p.full_name, p.employee_code", runId);
    }

    /** Only finalised ones: a draft is not yet anyone's pay. */
    List<PayslipView> finalisedOf(UUID staffId) {
        return query(SLIP + "where p.staff_id = ? and r.status = 'FINALISED' order by r.month desc limit 36", staffId);
    }

    private List<PayslipView> query(String sql, UUID param) {
        return jdbc.sql(sql).param(param).query((rs, i) -> new PayslipView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class), rs.getString(6), rs.getInt(7), rs.getBigDecimal(8),
                rs.getBoolean(9), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getBigDecimal(12), lines(rs.getObject(1, UUID.class))))
                .list();
    }

    private List<PayLineView> lines(UUID payslipId) {
        return jdbc.sql("select id, name, kind, amount, adjustment, reason from pay.payslip_line where payslip_id = ? order by position, id")
                .param(payslipId).query((rs, i) -> new PayLineView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getBigDecimal(4), rs.getBoolean(5), rs.getString(6))).list();
    }
}
