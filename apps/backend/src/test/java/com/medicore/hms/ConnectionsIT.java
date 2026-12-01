package com.medicore.hms;

import com.medicore.hms.platform.FieldCrypto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Stage 16a: outside services as stand-ins. */
class ConnectionsIT extends IntegrationTest {

    @Autowired FieldCrypto crypto;

    private UUID facility;
    private String admin, doctor, doctorId, patientId;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Link","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)), "$.id");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Link" + code(), phone(), null)), "$.id");
    }

    private void consent(String purpose) throws Exception {
        call(POST, "/api/v1/patients/%s/consents".formatted(patientId), admin,
                "{\"purpose\":\"%s\",\"granted\":true,\"noticeVersion\":\"v1\",\"evidence\":\"Signed form\"}".formatted(purpose))
                .andExpect(status().is2xxSuccessful());
    }

    private List<String> messages(String channel) {
        return jdbc.sql("select body_enc from integration.message where patient_id = ?::uuid and channel = ? order by created_at")
                .params(patientId, channel).query(String.class).list().stream().map(crypto::decrypt).toList();
    }

    private String walkIn() throws Exception {
        return read(call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId)), "$.id");
    }

    private void validatedResult() throws Exception {
        String encounter = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(walkIn()), admin), "$.id");
        String test = read(call(POST, "/api/v1/lab/tests", bearer(user("PATHOLOGIST")),
                "{\"code\":\"L-%s\",\"name\":\"Potassium\",\"specimen\":\"BLOOD\",\"price\":150,\"gstRate\":0,\"unit\":\"mmol/L\"}".formatted(code())), "$.id");
        String order = read(call(POST, "/api/v1/lab/orders", doctor,
                "{\"encounterId\":\"%s\",\"priority\":\"ROUTINE\",\"testIds\":[\"%s\"]}".formatted(encounter, test)), "$[0].id");
        String tech = bearer(user("LAB_TECH"));
        call(POST, "/api/v1/lab/orders/%s/collect".formatted(order), bearer(user("NURSE"))).andExpect(status().isOk());
        call(POST, "/api/v1/lab/orders/%s/receive".formatted(order), tech).andExpect(status().isOk());
        String item = read(call(GET, "/api/v1/lab/orders/" + order, tech), "$.items[0].id");
        call(POST, "/api/v1/lab/orders/%s/results".formatted(order), tech, "{\"itemId\":\"%s\",\"value\":\"4.2\"}".formatted(item));
        call(POST, "/api/v1/lab/orders/%s/validate".formatted(order), bearer(user("PATHOLOGIST"))).andExpect(status().isOk());
    }

    @Test
    void messagesGoOnlyWithConsentAndCarryNoResults() throws Exception {
        validatedResult();
        assertThat(messages("SMS")).isEmpty();
        // The hospital's own systems get the result message whatever the patient chose.
        assertThat(messages("HL7")).hasSize(1);
        assertThat(messages("HL7").getFirst()).startsWith("MSH|").contains("ORU^R01").contains("OBX|1|").contains("4.2");

        consent("SMS_WHATSAPP");
        validatedResult();
        assertThat(messages("SMS")).hasSize(1);
        assertThat(messages("SMS").getFirst()).contains("report is ready").doesNotContain("Potassium").doesNotContain("4.2");
    }

    @Test
    void aBookingIsConfirmedToAConsentingPatient() throws Exception {
        consent("SMS_WHATSAPP");
        String sessions = String.join(",", java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(d -> "{\"dayOfWeek\":%d,\"startTime\":\"09:00\",\"endTime\":\"13:00\",\"slotMinutes\":15}".formatted(d)).toList());
        call(PUT, "/api/v1/doctors/%s/availability".formatted(doctorId), admin, "[" + sessions + "]").andExpect(status().isOk());
        String day = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(1).toString();
        String slot = read(call(GET, "/api/v1/doctors/%s/slots?date=%s".formatted(doctorId, day), admin), "$[0].startAt");
        call(POST, "/api/v1/appointments", admin, "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"startAt\":\"%s\",\"type\":\"NEW\"}"
                .formatted(patientId, doctorId, slot)).andExpect(status().isCreated());
        assertThat(messages("SMS")).hasSize(1);
        assertThat(messages("SMS").getFirst()).contains("appointment").doesNotContain("Dr Link");
    }

    @Test
    void staffSeeTheListWithContactsMaskedAndCodesHidden() throws Exception {
        jdbc.sql("""
                insert into integration.message (id, channel, patient_id, recipient_enc, body_enc, purpose, secret)
                values (?, 'SMS', ?::uuid, ?, ?, 'SIGN_IN_CODE', true)""")
                .params(UUID.randomUUID(), patientId, crypto.encrypt("9876543210"), crypto.encrypt("Your code is 123456")).update();
        String body = call(GET, "/api/v1/integrations/messages", admin).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("SIGN_IN_CODE").doesNotContain("123456").doesNotContain("9876543210");
        call(GET, "/api/v1/integrations/messages", doctor).andExpect(status().isForbidden());
        call(GET, "/api/v1/integrations/messages", bearer(userAt(facility, "HOSPITAL_ADMIN"))).andExpect(status().isForbidden());
    }

    @Test
    void aRecordIsExportedOnlyWithAbdmConsentAndAccess() throws Exception {
        validatedResult();
        String url = "/api/v1/integrations/fhir/patients/" + patientId;
        call(GET, url, doctor).andExpect(jsonPath("$.code").value("NO_CONSENT"));
        consent("ABDM_SHARING");
        call(GET, url, doctor).andExpect(status().isOk()).andExpect(jsonPath("$.resourceType").value("Bundle"))
                .andExpect(jsonPath("$.entry[0].resource.resourceType").value("Patient"))
                .andExpect(jsonPath("$.entry[?(@.resource.resourceType == 'Observation')].resource.valueString").value("4.2"));
        call(GET, url, bearer(userAt(facility(), "DOCTOR"))).andExpect(status().isForbidden());
        call(GET, url, bearer(user("NURSE"))).andExpect(status().isForbidden());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, url, doctor).andExpect(status().isForbidden());
    }

    private UUID bill() {
        UUID bill = UUID.randomUUID();
        jdbc.sql("""
                insert into billing.bill (id, bill_number, patient_id, facility_id, status, subtotal, total, finalized_at)
                values (?, ?, ?::uuid, ?, 'FINAL', 500, 500, now())""").params(bill, "INV/TEST/" + bill, patientId, facility).update();
        return bill;
    }

    private UUID intent(UUID bill, int amount) {
        UUID id = UUID.randomUUID();
        jdbc.sql("insert into integration.payment_intent (id, bill_id, patient_id, amount) values (?, ?, ?::uuid, ?)")
                .params(id, bill, patientId, amount).update();
        return id;
    }

    private ResultActions webhook(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mvc.perform(post("/api/v1/public/payment-webhook").header("X-Signature",
                        HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8))))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long receipts(UUID bill) {
        return jdbc.sql("select count(*) from billing.payment where bill_id = ?").param(bill).query(Long.class).single();
    }

    @Test
    void aSignedPaymentConfirmationIsAppliedOnce() throws Exception {
        UUID bill = bill();
        String body = "{\"intentId\":\"%s\",\"status\":\"PAID\"}".formatted(intent(bill, 500));
        webhook(body, "wrong-secret").andExpect(status().isForbidden());
        assertThat(receipts(bill)).isZero();
        webhook(body, "test-payment-secret").andExpect(status().isNoContent());
        webhook(body, "test-payment-secret").andExpect(status().isNoContent());
        assertThat(receipts(bill)).isEqualTo(1);
        assertThat(jdbc.sql("select status || ':' || paid from billing.bill where id = ?").param(bill).query(String.class).single())
                .isEqualTo("PAID:500.00");
        assertThat(jdbc.sql("select mode from billing.payment where bill_id = ?").param(bill).query(String.class).single()).isEqualTo("ONLINE");
    }

    @Test
    void moneyForABillAlreadySettledIsFlaggedNotLost() throws Exception {
        UUID bill = bill();
        UUID intent = intent(bill, 500);
        call(POST, "/api/v1/bills/%s/payments".formatted(bill), bearer(user("CASHIER")), "{\"amount\":500,\"mode\":\"CASH\"}")
                .andExpect(status().is2xxSuccessful());
        webhook("{\"intentId\":\"%s\",\"status\":\"PAID\"}".formatted(intent), "test-payment-secret").andExpect(status().isNoContent());
        assertThat(receipts(bill)).isEqualTo(1);
        assertThat(jdbc.sql("select status from integration.payment_intent where id = ?").param(intent).query(String.class).single())
                .isEqualTo("REVIEW");
        // Online money cannot be typed in by hand.
        call(POST, "/api/v1/bills/%s/payments".formatted(bill()), bearer(user("CASHIER")),
                "{\"amount\":1,\"mode\":\"ONLINE\",\"reference\":\"x\"}").andExpect(status().is4xxClientError());
    }
}
