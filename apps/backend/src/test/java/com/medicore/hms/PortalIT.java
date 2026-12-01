package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import com.medicore.hms.platform.FieldCrypto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Stage 16b: the patient portal. */
class PortalIT extends IntegrationTest {

    private static final String PORTAL = "/api/v1/portal";
    private static final String PASSWORD = "Patient-Password-1";

    @Autowired FieldCrypto crypto;

    private UUID facility;
    private String admin, reception, doctor, doctorId;
    /** Each test uses its own network address: sign-in attempts are limited per address. */
    private final String address = "10.%d.%d.%d".formatted(rnd(), rnd(), rnd());

    private static int rnd() {
        return (int) (Math.random() * 250) + 1;
    }

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private record Person(String id, String mrn, String phone) {}

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        reception = bearer(user("RECEPTIONIST"));
        doctor = bearer(user("DOCTOR"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Portal","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)), "$.id");
    }

    private Person patient() throws Exception {
        String phone = phone();
        String body = call(POST, "/api/v1/patients", admin, patientJson(facility, "Portal" + code(), phone, null))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return new Person(JsonPath.read(body, "$.id"), JsonPath.read(body, "$.mrn"), phone);
    }

    private ResultActions open(String path, String body) throws Exception {
        return mvc.perform(post(PORTAL + path).with(r -> { r.setRemoteAddr(address); return r; })
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String invite(Person p) throws Exception {
        return read(call(POST, "/api/v1/patients/%s/portal/invite".formatted(p.id()), reception).andExpect(status().isOk()), "$.code");
    }

    private String signIn(Person p) throws Exception {
        open("/activate", "{\"mrn\":\"%s\",\"code\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), invite(p), PASSWORD))
                .andExpect(status().isOk());
        return "Bearer " + read(open("/sign-in", "{\"mrn\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), PASSWORD)).andExpect(status().isOk()),
                "$.accessToken");
    }

    private ResultActions mine(String token, String path) throws Exception {
        return mvc.perform(get(PORTAL + path).header("Authorization", token));
    }

    private ResultActions send(String token, String path, String body) throws Exception {
        var request = post(PORTAL + path).header("Authorization", token);
        return mvc.perform(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private UUID bill(Person p, int total) {
        UUID bill = UUID.randomUUID();
        jdbc.sql("""
                insert into billing.bill (id, bill_number, patient_id, facility_id, status, subtotal, total, finalized_at)
                values (?, ?, ?::uuid, ?, 'FINAL', ?, ?, now())""").params(bill, "INV/PORTAL/" + bill, p.id(), facility, total, total).update();
        jdbc.sql("""
                insert into billing.bill_item (bill_id, line_no, description, quantity, unit_price, gst_rate, tax, amount)
                values (?, 1, 'Consultation', 1, ?, 0, 0, ?)""").params(bill, total, total).update();
        return bill;
    }

    @Test
    void aDeskCodeOpensAccessOnceAndWrongTriesLock() throws Exception {
        Person p = patient();
        String code = invite(p);
        open("/activate", "{\"mrn\":\"%s\",\"code\":\"%s\",\"password\":\"short\"}".formatted(p.mrn(), code)).andExpect(status().isBadRequest());
        open("/activate", "{\"mrn\":\"%s\",\"code\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), code, PASSWORD))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").exists());
        open("/activate", "{\"mrn\":\"%s\",\"code\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), code, PASSWORD))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SIGN_IN"));

        String token = "Bearer " + read(open("/sign-in", "{\"mrn\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), PASSWORD)), "$.accessToken");
        mine(token, "/me").andExpect(status().isOk()).andExpect(jsonPath("$.mrn").value(p.mrn()));
        open("/sign-in", "{\"mrn\":\"NOPE-00-00000000\",\"password\":\"%s\"}".formatted(PASSWORD))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SIGN_IN"));
        for (int i = 0; i < 5; i++) {
            open("/sign-in", "{\"mrn\":\"%s\",\"password\":\"wrong-password-%d\"}".formatted(p.mrn(), i)).andExpect(status().isUnauthorized());
        }
        open("/sign-in", "{\"mrn\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), PASSWORD))
                .andExpect(status().isUnauthorized()); // locked, and says no more than any other failure
    }

    @Test
    void staffAndPatientSignInsOpenOnlyTheirOwnAddresses() throws Exception {
        Person p = patient();
        String token = signIn(p);
        mine(bearer(user("SUPER_ADMIN")), "/me").andExpect(status().isUnauthorized());
        for (String path : new String[]{"/api/v1/auth/me", "/api/v1/patients/" + p.id(), "/api/v1/my-work", "/api/v1/my-work/payslips"}) {
            mvc.perform(get(path).header("Authorization", token)).andExpect(status().isUnauthorized());
        }
        mvc.perform(get(PORTAL + "/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void aPatientReachesOnlyTheirOwnRecords() throws Exception {
        Person a = patient(), b = patient();
        String tokenA = signIn(a), tokenB = signIn(b);
        UUID billA = bill(a, 300), billB = bill(b, 700);
        mine(tokenA, "/bills").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].total").value(300.0))
                .andExpect(jsonPath("$[0].lines[0].description").value("Consultation"));
        send(tokenA, "/bills/%s/pay".formatted(billB), null).andExpect(status().isNotFound());
        String consentB = read(send(tokenB, "/consents", "{\"purpose\":\"RESEARCH\",\"granted\":true}").andExpect(status().isCreated()), "$.id");
        send(tokenA, "/consents/%s/withdraw".formatted(consentB), null).andExpect(status().isNotFound());
        String intentB = read(send(tokenB, "/bills/%s/pay".formatted(billB), null).andExpect(status().isOk()), "$.intentId");
        send(tokenA, "/payments/%s/demo-confirm".formatted(intentB), null).andExpect(status().isNotFound());
        mine(tokenA, "/consents").andExpect(jsonPath("$.length()").value(0));
        assertThat(billA).isNotEqualTo(billB);

        // Appointments of the signed-in patient only.
        call(POST, "/api/v1/appointments/walk-in", admin, "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(a.id(), doctorId))
                .andExpect(status().isCreated());
        mine(tokenA, "/appointments").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].doctor").value("Dr Portal"));
        mine(tokenB, "/appointments").andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void resultsAppearOnlyOnceValidatedOrSigned() throws Exception {
        Person p = patient();
        String token = signIn(p);
        String encounter = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(read(call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(p.id(), doctorId)), "$.id")), admin), "$.id");
        String tech = bearer(user("LAB_TECH")), pathologist = bearer(user("PATHOLOGIST"));
        String test = read(call(POST, "/api/v1/lab/tests", pathologist,
                "{\"code\":\"L-%s\",\"name\":\"Potassium\",\"specimen\":\"BLOOD\",\"price\":150,\"gstRate\":0,\"unit\":\"mmol/L\"}".formatted(code())), "$.id");
        String order = read(call(POST, "/api/v1/lab/orders", doctor,
                "{\"encounterId\":\"%s\",\"priority\":\"ROUTINE\",\"testIds\":[\"%s\"]}".formatted(encounter, test)), "$[0].id");
        call(POST, "/api/v1/lab/orders/%s/collect".formatted(order), bearer(user("NURSE"))).andExpect(status().isOk());
        call(POST, "/api/v1/lab/orders/%s/receive".formatted(order), tech).andExpect(status().isOk());
        String item = read(call(GET, "/api/v1/lab/orders/" + order, tech), "$.items[0].id");
        call(POST, "/api/v1/lab/orders/%s/results".formatted(order), tech, "{\"itemId\":\"%s\",\"value\":\"4.2\"}".formatted(item));
        mine(token, "/reports").andExpect(jsonPath("$.length()").value(0));
        call(POST, "/api/v1/lab/orders/%s/validate".formatted(order), pathologist).andExpect(status().isOk());
        mine(token, "/reports").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].kind").value("LAB"))
                .andExpect(jsonPath("$[0].lines[0].label").value("Potassium")).andExpect(jsonPath("$[0].lines[0].value").value("4.2 mmol/L"));

        String procedure = read(call(POST, "/api/v1/radiology/procedures", bearer(user("RADIOLOGIST")),
                "{\"code\":\"R-%s\",\"name\":\"Chest X-ray\",\"modality\":\"XRAY\",\"price\":400,\"gstRate\":0}".formatted(code())), "$.id");
        String scan = read(call(POST, "/api/v1/radiology/orders", doctor,
                "{\"encounterId\":\"%s\",\"procedureId\":\"%s\",\"priority\":\"ROUTINE\",\"clinicalNotes\":\"Cough\"}".formatted(encounter, procedure)), "$.id");
        String radTech = bearer(user("RADIOLOGY_TECH")), radiologist = bearer(user("RADIOLOGIST"));
        call(POST, "/api/v1/radiology/orders/%s/schedule".formatted(scan), radTech, "{\"scheduledAt\":\"%s\"}".formatted(java.time.Instant.now().plusSeconds(3600)));
        call(POST, "/api/v1/radiology/orders/%s/perform".formatted(scan), radTech).andExpect(status().isOk());
        call(PUT, "/api/v1/radiology/orders/%s/report".formatted(scan), radiologist,
                "{\"findings\":\"Clear lungs\",\"impression\":\"Normal chest\",\"critical\":false}").andExpect(status().isOk());
        mine(token, "/reports").andExpect(jsonPath("$.length()").value(1)); // reported is not signed
        call(POST, "/api/v1/radiology/orders/%s/sign".formatted(scan), radiologist).andExpect(status().isOk());
        mine(token, "/reports").andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[?(@.kind == 'IMAGING')].lines[1].value").value("Normal chest"));
    }

    @Test
    void thoseWhoCannotHaveAccessAreRefusedAndLoseItAtOnce() throws Exception {
        String invite = "/api/v1/patients/%s/portal/invite";
        Person restricted = patient(), child = patient(), dead = patient(), unknown = patient();
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(restricted.id()).update();
        jdbc.sql("update patient.patient set date_of_birth = current_date - interval '5 years' where id = ?::uuid").param(child.id()).update();
        jdbc.sql("update patient.patient set notice_version = 'UNIDENTIFIED' where id = ?::uuid").param(unknown.id()).update();
        jdbc.sql("""
                insert into registry.event (id, facility_id, kind, status, number, patient_id, details, entered_by, entered_by_name)
                values (?, ?, 'DEATH', 'REGISTERED', ?, ?::uuid, '{}'::jsonb, ?, 'Test')""")
                .params(UUID.randomUUID(), facility, "DR/TEST/" + code(), dead.id(), UUID.randomUUID()).update();
        call(POST, invite.formatted(restricted.id()), reception).andExpect(status().isForbidden());
        call(POST, invite.formatted(child.id()), reception).andExpect(jsonPath("$.code").value("PORTAL_NOT_ALLOWED"));
        call(POST, invite.formatted(unknown.id()), reception).andExpect(jsonPath("$.code").value("PORTAL_NOT_ALLOWED"));
        call(POST, invite.formatted(dead.id()), reception).andExpect(jsonPath("$.code").value("PORTAL_NOT_ALLOWED"));
        call(POST, invite.formatted(patient().id()), bearer(user("CASHIER"))).andExpect(status().isForbidden());

        Person person = patient();
        String token = signIn(person);
        mine(token, "/me").andExpect(status().isOk());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(person.id()).update();
        mine(token, "/bills").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PORTAL_ACCESS_ENDED"));
        jdbc.sql("update patient.patient set restricted = false where id = ?::uuid").param(person.id()).update();
        mine(token, "/me").andExpect(status().isOk());
        call(POST, "/api/v1/patients/%s/portal/disable".formatted(person.id()), reception).andExpect(status().isOk());
        mine(token, "/me").andExpect(status().isForbidden());
    }

    private String smsCodeFor(Person p) {
        String body = jdbc.sql("select body_enc from integration.message where patient_id = ?::uuid and secret order by created_at desc limit 1")
                .param(p.id()).query(String.class).single();
        Matcher m = Pattern.compile("\\d{6}").matcher(crypto.decrypt(body));
        assertThat(m.find()).isTrue();
        return m.group();
    }

    private long codesSent(Person p) {
        return jdbc.sql("select count(*) from integration.message where patient_id = ?::uuid and secret").param(p.id()).query(Long.class).single();
    }

    @Test
    void anSmsCodeNeedsBothTheNumberAndThePhoneAndWorksOnce() throws Exception {
        Person p = patient();
        open("/sms-code", "{\"mrn\":\"%s\",\"phone\":\"9000000000\"}".formatted(p.mrn())).andExpect(status().isAccepted());
        open("/sms-code", "{\"mrn\":\"NOPE-00-00000000\",\"phone\":\"%s\"}".formatted(p.phone())).andExpect(status().isAccepted());
        assertThat(codesSent(p)).isZero();

        open("/sms-code", "{\"mrn\":\"%s\",\"phone\":\"%s\"}".formatted(p.mrn(), p.phone())).andExpect(status().isAccepted());
        assertThat(codesSent(p)).isEqualTo(1);
        String code = smsCodeFor(p);
        open("/sms-sign-in", "{\"mrn\":\"%s\",\"code\":\"000000\"}".formatted(p.mrn())).andExpect(status().isUnauthorized());
        open("/sms-sign-in", "{\"mrn\":\"%s\",\"code\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), code, PASSWORD))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").exists());
        open("/sms-sign-in", "{\"mrn\":\"%s\",\"code\":\"%s\"}".formatted(p.mrn(), code)).andExpect(status().isUnauthorized());
        open("/sign-in", "{\"mrn\":\"%s\",\"password\":\"%s\"}".formatted(p.mrn(), PASSWORD)).andExpect(status().isOk());

        // No flooding of one person's phone.
        open("/sms-code", "{\"mrn\":\"%s\",\"phone\":\"%s\"}".formatted(p.mrn(), p.phone())).andExpect(status().isAccepted());
        open("/sms-code", "{\"mrn\":\"%s\",\"phone\":\"%s\"}".formatted(p.mrn(), p.phone())).andExpect(status().isAccepted());
        open("/sms-code", "{\"mrn\":\"%s\",\"phone\":\"%s\"}".formatted(p.mrn(), p.phone())).andExpect(status().isAccepted());
        assertThat(codesSent(p)).isEqualTo(3);
        // Staff cannot read the code from the messages list.
        assertThat(call(GET, "/api/v1/integrations/messages", admin).andReturn().getResponse().getContentAsString()).doesNotContain(smsCodeFor(p));
    }

    @Test
    void aBillIsPaidOnceThroughTheStandInGateway() throws Exception {
        Person p = patient();
        String token = signIn(p);
        UUID bill = bill(p, 500);
        String intent = read(send(token, "/bills/%s/pay".formatted(bill), null).andExpect(status().isOk()), "$.intentId");
        send(token, "/payments/%s/demo-confirm".formatted(intent), null).andExpect(status().isOk());
        send(token, "/payments/%s/demo-confirm".formatted(intent), null).andExpect(status().isOk());
        assertThat(jdbc.sql("select count(*) from billing.payment where bill_id = ? and mode = 'ONLINE'").param(bill).query(Long.class).single())
                .isEqualTo(1);
        mine(token, "/bills").andExpect(jsonPath("$[0].status").value("PAID")).andExpect(jsonPath("$[0].receipts[0].number").exists());
        send(token, "/bills/%s/pay".formatted(bill), null).andExpect(jsonPath("$.code").value("NOTHING_TO_PAY"));
    }

    @Test
    void consentsAreGivenWithdrawnAndEveryViewIsRecorded() throws Exception {
        Person p = patient();
        String token = signIn(p);
        String id = read(send(token, "/consents", "{\"purpose\":\"SMS_WHATSAPP\",\"granted\":true}").andExpect(status().isCreated()), "$.id");
        mine(token, "/consents").andExpect(jsonPath("$[0].purpose").value("SMS_WHATSAPP")).andExpect(jsonPath("$[0].active").value(true));
        send(token, "/consents/%s/withdraw".formatted(id), null).andExpect(status().isOk());
        mine(token, "/consents").andExpect(jsonPath("$[0].active").value(false));
        mine(token, "/reports").andExpect(status().isOk());
        send(token, "/consents", "{\"purpose\":\"NOT_A_PURPOSE\",\"granted\":true}").andExpect(status().isBadRequest());
        assertThat(jdbc.sql("select count(*) from audit.audit_log where patient_id = ?::uuid and actor_id = ?::uuid and action like 'PORTAL_%'")
                .params(p.id(), p.id()).query(Long.class).single()).isGreaterThanOrEqualTo(3);
    }
}
