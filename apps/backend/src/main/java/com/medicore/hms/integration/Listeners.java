package com.medicore.hms.integration;

import com.medicore.hms.lab.LabEvents;
import com.medicore.hms.radiology.RadiologyEvents;
import com.medicore.hms.scheduling.AppointmentEvents;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

/**
 * What the rest of the system tells outside services. These run inside the publishing transaction, so a message is
 * recorded exactly when the change it speaks of is saved.
 */
@Component
class Listeners {

    private static final String REPORT_READY = "Your report is ready. Sign in to the patient portal or ask at reception.";

    private final Notifications notifications;
    private final JdbcClient jdbc;
    private final ZoneId zone;

    Listeners(Notifications notifications, JdbcClient jdbc, @Value("${medicore.timezone}") String zone) {
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    @EventListener
    void booked(AppointmentEvents.Booked event) {
        String when = DateTimeFormatter.ofPattern("d MMMM yyyy 'at' h:mm a", Locale.ENGLISH).withZone(zone).format(event.startAt());
        notifications.notice(event.patientId(), "APPOINTMENT_BOOKED", "Your appointment is booked for " + when + ".");
    }

    @EventListener
    void results(LabEvents.ResultsValidated event) {
        notifications.notice(event.patientId(), "REPORT_READY", REPORT_READY);
        // The hospital's own result message (HL7 v2), whatever the patient chose about notices.
        notifications.record("HL7", event.patientId(), "RESULTS", hl7(event.orderId()), "LAB_RESULT", false);
    }

    @EventListener
    void signed(RadiologyEvents.ReportSigned event) {
        notifications.notice(event.patientId(), "REPORT_READY", REPORT_READY);
    }

    /** An ORU^R01 message with one OBX per validated result. */
    private String hl7(UUID orderId) {
        var order = jdbc.sql("select o.order_number, p.mrn from lab.lab_order o join patient.patient p on p.id = o.patient_id where o.id = ?")
                .param(orderId).query((rs, i) -> new String[]{rs.getString(1), rs.getString(2)}).single();
        String now = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(zone).format(Instant.now());
        StringBuilder out = new StringBuilder("MSH|^~\\&|MEDICORE|HOSPITAL|||" + now + "||ORU^R01|" + escape(order[0]) + "|P|2.5\r")
                .append("PID|1||").append(escape(order[1])).append('\r')
                .append("OBR|1|").append(escape(order[0])).append('\r');
        int[] row = {0};
        jdbc.sql("""
                select i.name, r.value, i.unit, r.flag from lab.order_item i join lab.result r on r.item_id = i.id
                where i.order_id = ? and r.validated_at is not null
                  and not exists (select 1 from lab.result n where n.supersedes_id = r.id and n.validated_at is not null)
                order by i.name""").param(orderId)
                .query(rs -> {
                    out.append("OBX|").append(++row[0]).append("|ST|").append(escape(rs.getString(1))).append("||")
                            .append(escape(rs.getString(2))).append('|').append(escape(rs.getString(3))).append("|||")
                            .append(escape(rs.getString(4))).append("|||F\r");
                });
        return out.toString();
    }

    private static String escape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\E\\").replace("|", "\\F\\").replace("^", "\\S\\").replace("&", "\\T\\").replace("~", "\\R\\")
                .replace("\r", " ").replace("\n", " ");
    }
}
