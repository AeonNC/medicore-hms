package com.medicore.hms;

import com.medicore.hms.platform.FieldCrypto;
import com.medicore.hms.platform.Retention;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Stage 17a: old requests, codes and messages are deleted on a schedule. */
class RetentionIT extends IntegrationTest {

    @Autowired Retention retention;
    @Autowired FieldCrypto crypto;

    private UUID request(String status, int daysOld) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into website.appointment_request (id, name, phone_enc, notice_version, consented_at, status)
                values (?, 'Old', ?, 'web-1', now() - make_interval(days => ?), ?)""")
                .params(id, crypto.encrypt("9876543210"), daysOld, status).update();
        return id;
    }

    private boolean exists(String table, UUID id) {
        return jdbc.sql("select exists (select 1 from " + table + " where id = ?)").param(id).query(Boolean.class).single();
    }

    @Test
    void oldRecordsGoAndRecentOnesStay() {
        UUID closedOld = request("CLOSED", 200), closedNew = request("CLOSED", 30), waitingOld = request("NEW", 200), waitingAncient = request("NEW", 400);
        UUID patient = jdbc.sql("select id from patient.patient limit 1").query(UUID.class).optional().orElse(null);
        UUID oldMessage = UUID.randomUUID(), newMessage = UUID.randomUUID();
        for (var m : new Object[][]{{oldMessage, 400}, {newMessage, 10}}) {
            jdbc.sql("""
                    insert into integration.message (id, channel, patient_id, recipient_enc, body_enc, purpose, created_at)
                    values (?, 'SMS', ?, ?, ?, 'TEST', now() - make_interval(days => ?))""")
                    .params(m[0], patient, crypto.encrypt("x"), crypto.encrypt("y"), m[1]).update();
        }

        var removed = retention.purge();

        assertThat(exists("website.appointment_request", closedOld)).isFalse();
        assertThat(exists("website.appointment_request", closedNew)).isTrue();
        assertThat(exists("website.appointment_request", waitingOld)).isTrue();
        assertThat(exists("website.appointment_request", waitingAncient)).isFalse();
        assertThat(exists("integration.message", oldMessage)).isFalse();
        assertThat(exists("integration.message", newMessage)).isTrue();
        assertThat(removed.websiteRequests()).isGreaterThanOrEqualTo(2);
        assertThat(removed.messages()).isGreaterThanOrEqualTo(1);
    }
}
