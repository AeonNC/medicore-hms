package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import com.medicore.hms.platform.FieldCrypto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Stage 17b: patients' requests about their data, and the register of personal data breaches. */
class PrivacyIT extends IntegrationTest {

    private static final String PRIVACY = "/api/v1/privacy";

    @Autowired FieldCrypto crypto;

    private UUID facility;
    private String admin, dpo;
    private String patientId, mrn, phone;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        dpo = bearer(user("DATA_PROTECTION_OFFICER"));
        phone = phone();
        String body = call(POST, "/api/v1/patients", admin, patientJson(facility, "Privacy" + code(), phone, null))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        patientId = JsonPath.read(body, "$.id");
        mrn = JsonPath.read(body, "$.mrn");
    }

    private String request(String kind) throws Exception {
        return read(call(POST, PRIVACY + "/requests", dpo, "{\"patientId\":\"%s\",\"kind\":\"%s\",\"details\":\"Asked at the desk\"}"
                .formatted(patientId, kind)).andExpect(status().isCreated()), "$.id");
    }

    @Test
    void aRequestIsLoggedWithADueDateAndFollowedToTheEnd() throws Exception {
        String id = request("ACCESS");
        String due = read(call(GET, PRIVACY + "/requests", dpo), "$[?(@.id == '%s')].dueOn".formatted(id)).replaceAll("[\\[\\]\"]", "");
        assertThat(LocalDate.parse(due)).isEqualTo(LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(30));
        call(GET, PRIVACY + "/requests", dpo).andExpect(jsonPath("$[?(@.id == '%s')].overdue".formatted(id)).value(false));
        jdbc.sql("update privacy.request set due_on = current_date - 1 where id = ?::uuid").param(id).update();
        call(GET, PRIVACY + "/requests", dpo).andExpect(jsonPath("$[?(@.id == '%s')].overdue".formatted(id)).value(true));

        String status = PRIVACY + "/requests/%s/status".formatted(id);
        call(POST, status, dpo, "{\"status\":\"COMPLETED\"}").andExpect(jsonPath("$.code").value("NOTE_REQUIRED"));
        call(POST, status, dpo, "{\"status\":\"IN_PROGRESS\"}").andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        call(POST, status, dpo, "{\"status\":\"COMPLETED\",\"note\":\"Copy handed over in person\"}").andExpect(jsonPath("$.status").value("COMPLETED"));
        call(GET, PRIVACY + "/requests", dpo).andExpect(jsonPath("$[?(@.id == '%s')].overdue".formatted(id)).value(false));
        call(POST, status, dpo, "{\"status\":\"IN_PROGRESS\"}").andExpect(jsonPath("$.code").value("ALREADY_CLOSED"));
    }

    @Test
    void onlyHospitalWidePrivacyStaffUseIt() throws Exception {
        for (String who : new String[]{bearer(user("HOSPITAL_ADMIN")), bearer(user("DOCTOR")), bearer(userAt(facility(), "DATA_PROTECTION_OFFICER"))}) {
            call(GET, PRIVACY + "/requests", who).andExpect(status().isForbidden());
            call(GET, PRIVACY + "/incidents", who).andExpect(status().isForbidden());
        }
        call(GET, PRIVACY + "/requests", admin).andExpect(status().isOk());
    }

    @Test
    void theAccessCopyHoldsThePatientsOwnDataAndNobodyElses() throws Exception {
        String other = JsonPath.read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Someone" + code(), phone(), null))
                .andReturn().getResponse().getContentAsString(), "$.id");
        call(POST, "/api/v1/patients/%s/allergies".formatted(patientId), admin, "{\"substance\":\"Penicillin\",\"category\":\"DRUG\",\"severity\":\"SEVERE\"}")
                .andExpect(status().isCreated());
        call(POST, "/api/v1/patients/%s/consents".formatted(patientId), admin,
                "{\"purpose\":\"RESEARCH\",\"granted\":true,\"noticeVersion\":\"v1\",\"evidence\":\"Signed form\"}").andExpect(status().is2xxSuccessful());
        UUID bill = UUID.randomUUID();
        jdbc.sql("""
                insert into billing.bill (id, bill_number, patient_id, facility_id, status, subtotal, total, finalized_at)
                values (?, ?, ?::uuid, ?, 'FINAL', 250, 250, now())""").params(bill, "INV/PRIV/" + bill, patientId, facility).update();
        jdbc.sql("""
                insert into billing.bill (id, bill_number, patient_id, facility_id, status, subtotal, total, finalized_at)
                values (?, 'INV/OTHER/X', ?::uuid, ?, 'FINAL', 999, 999, now())""").params(UUID.randomUUID(), other, facility).update();
        call(GET, "/api/v1/patients/" + patientId, admin).andExpect(status().isOk()); // leaves an access entry

        String id = request("ACCESS");
        String copy = call(GET, PRIVACY + "/requests/%s/export".formatted(id), dpo).andExpect(status().isOk())
                .andExpect(jsonPath("$.patient.mrn").value(mrn)).andExpect(jsonPath("$.patient.phone").value(phone))
                .andExpect(jsonPath("$.allergies[0].substance").value("Penicillin"))
                .andExpect(jsonPath("$.consents[0].purpose").value("RESEARCH"))
                .andExpect(jsonPath("$.bills[0].total").value(250.0))
                .andReturn().getResponse().getContentAsString();
        assertThat(copy).doesNotContain("Someone").doesNotContain("INV/OTHER").doesNotContain(other);
        assertThat((java.util.List<?>) JsonPath.read(copy, "$.accessHistory")).isNotEmpty();
        assertThat(copy).doesNotContain("actor");
        assertThat(jdbc.sql("select count(*) from audit.audit_log where patient_id = ?::uuid and action = 'PRIVACY_EXPORT'").param(patientId)
                .query(Long.class).single()).isEqualTo(1);

        call(GET, PRIVACY + "/requests/%s/export".formatted(request("CORRECTION")), dpo).andExpect(jsonPath("$.code").value("NOT_AN_ACCESS_REQUEST"));
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, PRIVACY + "/requests/%s/export".formatted(id), dpo).andExpect(status().isForbidden());
    }

    @Test
    void erasureRestrictsTheRecordAndRemovesWhatIsNotMedical() throws Exception {
        jdbc.sql("insert into portal.account (patient_id, password_hash) values (?::uuid, 'x')").param(patientId).update();
        jdbc.sql("""
                insert into integration.message (id, channel, patient_id, recipient_enc, body_enc, purpose)
                values (?, 'SMS', ?::uuid, ?, ?, 'TEST')""").params(UUID.randomUUID(), patientId, crypto.encrypt("x"), crypto.encrypt("y")).update();
        call(POST, PRIVACY + "/requests/%s/restrict".formatted(request("CORRECTION")), dpo).andExpect(jsonPath("$.code").value("NOT_AN_ERASURE_REQUEST"));
        String id = request("ERASURE");
        call(POST, PRIVACY + "/requests/%s/restrict".formatted(id), dpo).andExpect(status().isOk()).andExpect(jsonPath("$.messagesRemoved").value(1))
                .andExpect(jsonPath("$.portalAccessRemoved").value(true));
        assertThat(jdbc.sql("select restricted from patient.patient where id = ?::uuid").param(patientId).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("select count(*) from portal.account where patient_id = ?::uuid").param(patientId).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from integration.message where patient_id = ?::uuid").param(patientId).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from patient.patient where id = ?::uuid").param(patientId).query(Long.class).single()).isEqualTo(1); // history is kept
    }

    private String incident(String detected) throws Exception {
        return read(call(POST, PRIVACY + "/incidents", dpo, """
                {"description":"A printed list was left on a bus","detectedAt":"%s","dataKinds":["NAMES","PHONE_NUMBERS"],"peopleAffected":40,"contained":false}"""
                .formatted(detected)).andExpect(status().isCreated()), "$.id");
    }

    @Test
    void aBreachMovesThroughNoticesAndCannotCloseEarly() throws Exception {
        String id = incident(Instant.now().minus(1, ChronoUnit.HOURS).toString());
        String base = PRIVACY + "/incidents/" + id;
        call(GET, PRIVACY + "/incidents", dpo).andExpect(jsonPath("$[?(@.id == '%s')].status".formatted(id)).value("REPORTED"))
                .andExpect(jsonPath("$[?(@.id == '%s')].overdue".formatted(id)).value(false));
        call(POST, base + "/notify-board", dpo).andExpect(jsonPath("$.code").value("NOT_ASSESSED"));
        call(POST, base + "/close", dpo, "{}").andExpect(jsonPath("$.code").value("NOT_ASSESSED"));
        call(POST, base + "/assess", dpo, "{\"noticeRequired\":false}").andExpect(jsonPath("$.code").value("REASON_REQUIRED"));
        call(POST, base + "/assess", dpo, "{\"noticeRequired\":true,\"peopleAffected\":55}").andExpect(jsonPath("$.status").value("ASSESSED"))
                .andExpect(jsonPath("$.peopleAffected").value(55));
        call(POST, base + "/close", dpo, "{}").andExpect(jsonPath("$.code").value("NOTICES_MISSING"));
        call(POST, base + "/notify-board", dpo).andExpect(jsonPath("$.boardNotifiedAt").isString());
        call(POST, base + "/close", dpo, "{}").andExpect(jsonPath("$.code").value("NOTICES_MISSING"));
        call(POST, base + "/notify-people", dpo).andExpect(jsonPath("$.peopleNotifiedAt").isString());
        call(POST, base + "/close", dpo, "{\"note\":\"Contained; staff retrained\"}").andExpect(jsonPath("$.status").value("CLOSED"));
        call(POST, base + "/assess", dpo, "{\"noticeRequired\":false,\"reason\":\"x\"}").andExpect(jsonPath("$.code").value("ALREADY_CLOSED"));
    }

    @Test
    void anUnnotifiedBreachIsFlaggedOnceTheDeadlineHasPassed() throws Exception {
        String old = incident(Instant.now().minus(4, ChronoUnit.DAYS).toString());
        call(GET, PRIVACY + "/incidents", dpo).andExpect(jsonPath("$[?(@.id == '%s')].overdue".formatted(old)).value(true));
        String base = PRIVACY + "/incidents/" + old;
        call(POST, base + "/assess", dpo, "{\"noticeRequired\":false,\"reason\":\"Only public information was involved\"}").andExpect(status().isOk());
        call(GET, PRIVACY + "/incidents", dpo).andExpect(jsonPath("$[?(@.id == '%s')].overdue".formatted(old)).value(false));
        call(POST, base + "/close", dpo, "{}").andExpect(jsonPath("$.status").value("CLOSED"));
        assertThat(jdbc.sql("select count(*) from audit.audit_log where resource_id = ?::uuid and action like 'BREACH_%'").param(old)
                .query(Long.class).single()).isGreaterThanOrEqualTo(3);
    }
}
