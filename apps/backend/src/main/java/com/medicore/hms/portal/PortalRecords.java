package com.medicore.hms.portal;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/**
 * What a patient may be shown of their own record: only what a clinician has validated or signed. Shared by the portal and
 * by the copy given to a patient who asks for their data, so the two can never differ. Callers decide who may ask.
 */
@Service
public class PortalRecords {

    public record PortalAppointment(UUID id, Instant at, String doctor, String type, String status) {}

    public record ReportLine(String label, String value, String note) {}

    public record PortalReport(String kind, String title, String reference, Instant date, List<ReportLine> lines) {}

    public record PortalBillLine(String description, int quantity, BigDecimal amount) {}

    public record Receipt(String number, BigDecimal amount, String mode, Instant at) {}

    public record PortalBill(UUID id, String number, Instant date, BigDecimal total, BigDecimal paid, String status, List<PortalBillLine> lines,
                             List<Receipt> receipts) {}

    private final JdbcClient jdbc;

    PortalRecords(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<PortalAppointment> appointments(UUID patientId) {
        return jdbc.sql("""
                select a.id, a.start_at, s.full_name, a.type, a.status from sched.appointment a join hr.staff s on s.id = a.doctor_id
                where a.patient_id = ? order by a.start_at desc limit 100""").param(patientId)
                .query((rs, i) -> new PortalAppointment(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getString(3),
                        rs.getString(4), rs.getString(5))).list();
    }

    public List<PortalReport> reports(UUID patientId) {
        List<PortalReport> out = new ArrayList<>();
        jdbc.sql("select id, order_number from lab.lab_order where patient_id = ? and status = 'VALIDATED'").param(patientId).query(rs -> {
            UUID order = rs.getObject(1, UUID.class);
            List<ReportLine> lines = new ArrayList<>();
            Instant[] latest = {Instant.EPOCH};
            jdbc.sql("""
                    select i.name, r.value, i.unit, r.flag, i.ref_low, i.ref_high, r.validated_at from lab.order_item i
                    join lab.result r on r.item_id = i.id
                    where i.order_id = ? and r.validated_at is not null
                      and not exists (select 1 from lab.result n where n.supersedes_id = r.id and n.validated_at is not null)
                    order by i.name""").param(order).query(line -> {
                String unit = line.getString(3) == null ? "" : " " + line.getString(3);
                String flag = line.getString(4) == null || line.getString(4).equals("NORMAL") ? null : line.getString(4).toLowerCase();
                String range = line.getBigDecimal(5) != null && line.getBigDecimal(6) != null
                        ? "Normal range " + line.getBigDecimal(5).stripTrailingZeros().toPlainString() + " to "
                        + line.getBigDecimal(6).stripTrailingZeros().toPlainString() : null;
                lines.add(new ReportLine(line.getString(1), line.getString(2) + unit,
                        flag == null ? range : range == null ? "Result is " + flag : range + ". Result is " + flag));
                Instant at = line.getTimestamp(7).toInstant();
                if (at.isAfter(latest[0])) latest[0] = at;
            });
            out.add(new PortalReport("LAB", "Laboratory report", rs.getString(2), latest[0], lines));
        });
        jdbc.sql("""
                select o.order_number, o.procedure_name, r.signed_at, r.findings, r.impression from radiology.report r
                join radiology.imaging_order o on o.id = r.order_id
                where o.patient_id = ? and r.signed_at is not null
                  and not exists (select 1 from radiology.report n where n.supersedes_id = r.id and n.signed_at is not null)""").param(patientId).query(rs -> {
            out.add(new PortalReport("IMAGING", rs.getString(2), rs.getString(1), rs.getTimestamp(3).toInstant(),
                    List.of(new ReportLine("Findings", rs.getString(4), null), new ReportLine("Impression", rs.getString(5), null))));
        });
        jdbc.sql("""
                select a.admission_number, s.signed_at, s.diagnosis_summary, s.course_in_hospital, s.condition_at_discharge, s.advice, s.follow_up_on
                from inpatient.discharge_summary s join inpatient.admission a on a.id = s.admission_id
                where a.patient_id = ? and s.signed_at is not null and s.deleted_at is null""").param(patientId).query(rs -> {
            List<ReportLine> lines = new ArrayList<>(List.of(new ReportLine("Diagnosis", rs.getString(3), null),
                    new ReportLine("Course in hospital", rs.getString(4), null), new ReportLine("Condition at discharge", rs.getString(5), null)));
            if (rs.getString(6) != null) lines.add(new ReportLine("Advice", rs.getString(6), null));
            if (rs.getString(7) != null) lines.add(new ReportLine("Follow-up on", rs.getString(7), null));
            out.add(new PortalReport("DISCHARGE", "Discharge summary", rs.getString(1), rs.getTimestamp(2).toInstant(), lines));
        });
        out.sort(Comparator.comparing(PortalReport::date).reversed());
        return out;
    }

    public List<PortalBill> bills(UUID patientId) {
        return jdbc.sql("""
                select id, bill_number, finalized_at, total, paid, status from billing.bill
                where patient_id = ? and status in ('FINAL', 'PAID') order by finalized_at desc limit 100""").param(patientId)
                .query((rs, i) -> {
                    UUID bill = rs.getObject(1, UUID.class);
                    return new PortalBill(bill, rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getString(6),
                            jdbc.sql("select description, quantity, amount from billing.bill_item where bill_id = ? order by line_no").param(bill)
                                    .query((l, n) -> new PortalBillLine(l.getString(1), l.getInt(2), l.getBigDecimal(3))).list(),
                            jdbc.sql("select receipt_number, amount, mode, received_at from billing.payment where bill_id = ? order by received_at").param(bill)
                                    .query((l, n) -> new Receipt(l.getString(1), l.getBigDecimal(2), l.getString(3), l.getTimestamp(4).toInstant())).list());
                }).list();
    }
}
