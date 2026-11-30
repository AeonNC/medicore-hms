package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LabIT extends IntegrationTest {

    private UUID facility;
    private String admin, doctor, nurse, tech, pathologist, patientId, encounter, potassium, haemoglobin, glucoseUrine;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String test(String name, String specimen, String extra) throws Exception {
        return read(call(POST, "/api/v1/lab/tests", pathologist,
                "{\"code\":\"L-%s\",\"name\":\"%s\",\"specimen\":\"%s\",\"price\":150,\"gstRate\":0%s}"
                        .formatted(code(), name, specimen, extra)).andExpect(status().isCreated()), "$.id");
    }

    private String order(String... tests) throws Exception {
        return call(POST, "/api/v1/lab/orders", doctor, "{\"encounterId\":\"%s\",\"priority\":\"ROUTINE\",\"testIds\":[\"%s\"]}"
                .formatted(encounter, String.join("\",\"", tests)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    private String orderOne(String test) throws Exception {
        return JsonPath.read(order(test), "$[0].id");
    }

    private String step(String order, String action, String who) throws Exception {
        return call(POST, "/api/v1/lab/orders/%s/%s".formatted(order, action), who)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private String itemOf(String order) throws Exception {
        return read(call(GET, "/api/v1/lab/orders/" + order, tech), "$.items[0].id");
    }

    private void result(String order, String value) throws Exception {
        call(POST, "/api/v1/lab/orders/%s/results".formatted(order), tech,
                "{\"itemId\":\"%s\",\"value\":\"%s\"}".formatted(itemOf(order), value)).andExpect(status().isOk());
    }

    private String resulted(String test, String value) throws Exception {
        String order = orderOne(test);
        step(order, "collect", nurse);
        step(order, "receive", tech);
        result(order, value);
        return order;
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        nurse = bearer(user("NURSE"));
        tech = bearer(user("LAB_TECH"));
        pathologist = bearer(user("PATHOLOGIST"));
        String doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Lab","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)).andExpect(status().isCreated()), "$.id");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Lab" + code(), phone(), null)), "$.id");
        String appointment = read(call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId)), "$.id");
        encounter = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointment), admin), "$.id");
        potassium = test("Potassium", "BLOOD", ",\"unit\":\"mmol/L\",\"refLow\":3.5,\"refHigh\":5.1,\"criticalLow\":2.8,\"criticalHigh\":6.2");
        haemoglobin = test("Haemoglobin", "BLOOD", ",\"unit\":\"g/dL\",\"refLow\":12,\"refHigh\":16");
        glucoseUrine = test("Urine glucose", "URINE", "");
    }

    @Test
    void anOrderMovesFromSampleToValidatedReport() throws Exception {
        String placed = order(potassium, haemoglobin, glucoseUrine);
        List<String> specimens = JsonPath.read(placed, "$[*].specimen");
        assertThat(specimens).containsExactlyInAnyOrder("BLOOD", "URINE"); // one order per specimen
        List<String> urine = JsonPath.read(placed, "$[?(@.specimen == 'URINE')].id");
        String order = urine.getFirst();

        String collected = step(order, "collect", nurse);
        assertThat((String) JsonPath.read(collected, "$.sampleNumber")).startsWith("LAB/");
        step(order, "receive", tech);
        result(order, "Negative");
        step(order, "validate", pathologist);

        call(GET, "/api/v1/lab/orders/" + order, doctor).andExpect(jsonPath("$.status").value("VALIDATED"))
                .andExpect(jsonPath("$.items[0].result.value").value("Negative"))
                .andExpect(jsonPath("$.items[0].result.validatedBy").exists());
        call(GET, "/api/v1/lab/orders?encounterId=" + encounter, doctor).andExpect(jsonPath("$.length()").value(2));
        call(GET, "/api/v1/lab/orders?facilityId=" + facility, tech).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void unvalidatedValuesAreHiddenFromEveryoneOutsideTheLab() throws Exception {
        String order = resulted(haemoglobin, "13.5");
        call(GET, "/api/v1/lab/orders/" + order, doctor).andExpect(jsonPath("$.status").value("RESULTED"))
                .andExpect(jsonPath("$.items[0].result").doesNotExist());
        call(GET, "/api/v1/lab/orders/" + order, tech).andExpect(jsonPath("$.items[0].result.value").value("13.5"))
                .andExpect(jsonPath("$.items[0].result.flag").value("NORMAL"));
        call(POST, "/api/v1/lab/orders/%s/validate".formatted(order), tech).andExpect(status().isForbidden());
        step(order, "validate", pathologist);
        call(GET, "/api/v1/lab/orders/" + order, doctor).andExpect(jsonPath("$.items[0].result.value").value("13.5"));
    }

    @Test
    void aCriticalValueRaisesAnAlertBeforeValidationUntilAcknowledged() throws Exception {
        String order = resulted(potassium, "7.1");
        String alerts = call(GET, "/api/v1/lab/alerts?facilityId=" + facility, doctor)
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].value").value("7.1"))
                .andExpect(jsonPath("$[0].orderId").value(order)).andReturn().getResponse().getContentAsString();
        String alert = JsonPath.read(alerts, "$[0].id");
        call(POST, "/api/v1/lab/alerts/%s/acknowledge".formatted(alert), doctor, "{\"note\":\"Repeat sample, treating\"}")
                .andExpect(status().isNoContent());
        call(GET, "/api/v1/lab/alerts?facilityId=" + facility, doctor).andExpect(jsonPath("$.length()").value(0));
        call(POST, "/api/v1/lab/alerts/%s/acknowledge".formatted(alert), doctor, "{\"note\":\"again\"}")
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        resulted(potassium, "5.5"); // high but not critical
        call(GET, "/api/v1/lab/alerts?facilityId=" + facility, doctor).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void aCorrectionNeedsAReasonKeepsTheOriginalAndIsValidatedAgain() throws Exception {
        String order = resulted(haemoglobin, "11.0");
        step(order, "validate", pathologist);
        String item = itemOf(order);
        String path = "/api/v1/lab/orders/%s/results".formatted(order);
        call(POST, path, tech, "{\"itemId\":\"%s\",\"value\":\"12.4\"}".formatted(item))
                .andExpect(jsonPath("$.code").value("REASON_REQUIRED"));
        call(POST, path, tech, "{\"itemId\":\"%s\",\"value\":\"12.4\",\"correctionReason\":\"Transcription error\"}".formatted(item))
                .andExpect(status().isOk());
        // Until the correction is validated, others still see the validated value.
        call(GET, "/api/v1/lab/orders/" + order, doctor).andExpect(jsonPath("$.items[0].result.value").value("11.0"));
        step(order, "validate", pathologist);
        call(GET, "/api/v1/lab/orders/" + order, doctor).andExpect(jsonPath("$.items[0].result.value").value("12.4"))
                .andExpect(jsonPath("$.items[0].result.correctionReason").value("Transcription error"))
                .andExpect(jsonPath("$.items[0].result.previousValue").value("11.0"));
        assertThat(jdbc.sql("select count(*) from lab.result where item_id = ?::uuid").param(item).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void stepsCannotBeSkippedOrRepeated() throws Exception {
        String order = orderOne(potassium);
        call(POST, "/api/v1/lab/orders/%s/receive".formatted(order), tech).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(POST, "/api/v1/lab/orders/%s/results".formatted(order), tech, "{\"itemId\":\"%s\",\"value\":\"4\"}".formatted(itemOf(order)))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        step(order, "collect", nurse);
        call(POST, "/api/v1/lab/orders/%s/collect".formatted(order), nurse).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(POST, "/api/v1/lab/orders/%s/cancel".formatted(order), doctor, "{\"reason\":\"No\"}")
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        step(order, "receive", tech);
        call(POST, "/api/v1/lab/orders/%s/validate".formatted(order), pathologist).andExpect(jsonPath("$.code").value("RESULTS_MISSING"));
        call(POST, "/api/v1/lab/orders/%s/results".formatted(order), tech, "{\"itemId\":\"%s\",\"value\":\"abc\"}".formatted(itemOf(order)))
                .andExpect(jsonPath("$.code").value("NUMBER_REQUIRED"));
    }

    @Test
    void collectingTheSampleChargesTheTests() throws Exception {
        String order = orderOne(potassium);
        String bills = "/api/v1/bills?patientId=" + patientId;
        call(GET, bills, admin).andExpect(jsonPath("$[?(@.total == 150)]").isEmpty());
        step(order, "collect", nurse);
        call(GET, bills, admin).andExpect(jsonPath("$[?(@.total == 150)]").isNotEmpty());
    }

    @Test
    void permissionsFacilityAndRestrictedRecordsApply() throws Exception {
        String order = orderOne(potassium);
        String body = "{\"encounterId\":\"%s\",\"priority\":\"ROUTINE\",\"testIds\":[\"%s\"]}".formatted(encounter, potassium);
        call(POST, "/api/v1/lab/orders", nurse, body).andExpect(status().isForbidden());
        call(POST, "/api/v1/lab/orders/%s/collect".formatted(order), doctor).andExpect(status().isForbidden());
        call(GET, "/api/v1/lab/orders?facilityId=" + facility, bearer(user("RECEPTIONIST"))).andExpect(status().isForbidden());

        String elsewhere = bearer(userAt(facility(), "LAB_TECH"));
        call(GET, "/api/v1/lab/orders?facilityId=" + facility, elsewhere).andExpect(status().isForbidden());
        call(GET, "/api/v1/lab/orders/" + order, elsewhere).andExpect(status().isForbidden());
        call(POST, "/api/v1/lab/orders/%s/collect".formatted(order), elsewhere).andExpect(status().isForbidden());
        call(POST, "/api/v1/lab/tests", bearer(userAt(facility, "PATHOLOGIST")),
                "{\"code\":\"L-%s\",\"name\":\"x\",\"specimen\":\"BLOOD\",\"price\":1,\"gstRate\":0}".formatted(code()))
                .andExpect(status().isForbidden());

        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, "/api/v1/lab/orders/" + order, nurse).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, "/api/v1/lab/orders?patientId=" + patientId, nurse).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
    }

    @Test
    void listsHideWhatARestrictedPatientWasTestedForFromThoseWithoutAccess() throws Exception {
        resulted(potassium, "7.1");
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        String alerts = "/api/v1/lab/alerts?facilityId=" + facility;
        String worklist = "/api/v1/lab/orders?facilityId=" + facility;
        // The alert stays, so a critical result is never silently lost; its content does not.
        call(GET, alerts, nurse).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].testName").value("Restricted"))
                .andExpect(jsonPath("$[0].value").doesNotExist());
        call(GET, worklist, nurse).andExpect(jsonPath("$[0].tests[0]").value("Restricted"));
        call(GET, alerts, admin).andExpect(jsonPath("$[0].value").value("7.1")); // holds patient.read.restricted
        call(GET, worklist, admin).andExpect(jsonPath("$[0].tests[0]").value("Potassium"));
    }

    @Test
    void anOrderedTestCanBeCancelledWithAReason() throws Exception {
        String order = orderOne(potassium);
        call(POST, "/api/v1/lab/orders/%s/cancel".formatted(order), doctor, "{\"reason\":\"Ordered twice\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        call(GET, "/api/v1/lab/orders/" + order, doctor).andExpect(jsonPath("$.orderNumber").value(startsWith("LO/")));
    }
}
