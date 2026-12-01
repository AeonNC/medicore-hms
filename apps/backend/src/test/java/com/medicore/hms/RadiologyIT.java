package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RadiologyIT extends IntegrationTest {

    private UUID facility;
    private String admin, doctor, tech, radiologist, patientId, encounter, chest;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String order() throws Exception {
        return read(call(POST, "/api/v1/radiology/orders", doctor,
                "{\"encounterId\":\"%s\",\"procedureId\":\"%s\",\"priority\":\"ROUTINE\",\"clinicalNotes\":\"Cough\"}"
                        .formatted(encounter, chest)).andExpect(status().isCreated()), "$.id");
    }

    private ResultActions step(String order, String action, String who) throws Exception {
        return call(POST, "/api/v1/radiology/orders/%s/%s".formatted(order, action), who);
    }

    private ResultActions schedule(String order) throws Exception {
        return call(POST, "/api/v1/radiology/orders/%s/schedule".formatted(order), tech,
                "{\"scheduledAt\":\"%s\"}".formatted(Instant.now().plusSeconds(3600)));
    }

    private ResultActions report(String order, String impression, boolean critical, String reason) throws Exception {
        return call(PUT, "/api/v1/radiology/orders/%s/report".formatted(order), radiologist,
                "{\"findings\":\"Findings text\",\"impression\":\"%s\",\"critical\":%s,\"addendumReason\":%s}"
                        .formatted(impression, critical, reason == null ? "null" : "\"" + reason + "\""));
    }

    private String performed() throws Exception {
        String order = order();
        schedule(order).andExpect(status().isOk());
        step(order, "perform", tech).andExpect(status().isOk());
        return order;
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        tech = bearer(user("RADIOLOGY_TECH"));
        radiologist = bearer(user("RADIOLOGIST"));
        String doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Ray","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)).andExpect(status().isCreated()), "$.id");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Rad" + code(), phone(), null)), "$.id");
        String appointment = read(call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId)), "$.id");
        encounter = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointment), admin), "$.id");
        chest = read(call(POST, "/api/v1/radiology/procedures", radiologist,
                "{\"code\":\"R-%s\",\"name\":\"Chest X-ray\",\"modality\":\"XRAY\",\"price\":400,\"gstRate\":0}".formatted(code()))
                .andExpect(status().isCreated()), "$.id");
    }

    @Test
    void anOrderIsScheduledPerformedReportedAndSigned() throws Exception {
        String order = order();
        schedule(order).andExpect(jsonPath("$.status").value("SCHEDULED")).andExpect(jsonPath("$.accessionNumber").value(startsWith("RAD/")));
        step(order, "perform", tech).andExpect(jsonPath("$.status").value("PERFORMED")).andExpect(jsonPath("$.studyUid").exists());
        report(order, "Normal chest", false, null).andExpect(jsonPath("$.status").value("REPORTED"));
        call(GET, "/api/v1/radiology/orders/" + order, doctor).andExpect(jsonPath("$.report").doesNotExist());
        call(GET, "/api/v1/radiology/orders/" + order, tech).andExpect(jsonPath("$.report").doesNotExist());
        step(order, "sign", radiologist).andExpect(jsonPath("$.status").value("SIGNED"));
        call(GET, "/api/v1/radiology/orders/" + order, doctor).andExpect(jsonPath("$.report.impression").value("Normal chest"))
                .andExpect(jsonPath("$.report.signedBy").exists());
        call(GET, "/api/v1/radiology/orders?facilityId=" + facility, tech).andExpect(jsonPath("$.length()").value(1));
        call(GET, "/api/v1/radiology/orders?encounterId=" + encounter, doctor).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void aSignedReportOnlyChangesThroughASignedAddendum() throws Exception {
        String order = performed();
        report(order, "Normal", false, null);
        report(order, "Normal chest", false, null).andExpect(status().isOk()); // still a draft
        step(order, "sign", radiologist).andExpect(status().isOk());
        report(order, "Nodule", false, null).andExpect(jsonPath("$.code").value("REASON_REQUIRED"));
        report(order, "Nodule", false, "Missed on first read").andExpect(jsonPath("$.status").value("REPORTED"));
        call(GET, "/api/v1/radiology/orders/" + order, doctor).andExpect(jsonPath("$.report.impression").value("Normal chest"));
        step(order, "sign", radiologist).andExpect(status().isOk());
        call(GET, "/api/v1/radiology/orders/" + order, doctor).andExpect(jsonPath("$.report.impression").value("Nodule"))
                .andExpect(jsonPath("$.report.addendumReason").value("Missed on first read"))
                .andExpect(jsonPath("$.report.previousImpression").value("Normal chest"));
        assertThat(jdbc.sql("select count(*) from radiology.report where order_id = ?::uuid").param(order).query(Long.class).single())
                .isEqualTo(2);
    }

    @Test
    void aCriticalFindingAlertsAtOnceAndStaysUntilAcknowledged() throws Exception {
        String order = performed();
        report(order, "Tension pneumothorax", true, null);
        report(order, "Tension pneumothorax, left", false, null); // unticking does not withdraw it
        String alerts = call(GET, "/api/v1/radiology/alerts?facilityId=" + facility, doctor)
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].impression").value("Tension pneumothorax, left"))
                .andReturn().getResponse().getContentAsString();
        String alert = JsonPath.read(alerts, "$[0].reportId");
        call(POST, "/api/v1/radiology/alerts/%s/acknowledge".formatted(alert), doctor, "{\"note\":\"Chest drain\"}")
                .andExpect(status().isNoContent());
        call(GET, "/api/v1/radiology/alerts?facilityId=" + facility, doctor).andExpect(jsonPath("$.length()").value(0));
        call(POST, "/api/v1/radiology/alerts/%s/acknowledge".formatted(alert), doctor, "{\"note\":\"x\"}")
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void listsHideWhatARestrictedPatientHadFromThoseWithoutAccess() throws Exception {
        report(performed(), "Tension pneumothorax", true, null);
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        String alerts = "/api/v1/radiology/alerts?facilityId=" + facility;
        String worklist = "/api/v1/radiology/orders?facilityId=" + facility;
        call(GET, alerts, doctor).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].procedureName").value("Restricted"))
                .andExpect(jsonPath("$[0].impression").doesNotExist());
        call(GET, worklist, tech).andExpect(jsonPath("$[0].procedureName").value("Restricted"));
        call(GET, alerts, admin).andExpect(jsonPath("$[0].impression").value("Tension pneumothorax"));
    }

    @Test
    void stepsCannotBeSkippedAndPerformingCharges() throws Exception {
        String order = order();
        step(order, "perform", tech).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        report(order, "x", false, null).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        step(order, "sign", radiologist).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        schedule(order);
        String bills = "/api/v1/bills?patientId=" + patientId;
        call(GET, bills, admin).andExpect(jsonPath("$[?(@.total == 400)]").isEmpty());
        step(order, "perform", tech);
        call(GET, bills, admin).andExpect(jsonPath("$[?(@.total == 400)]").isNotEmpty());
        call(POST, "/api/v1/radiology/orders/%s/cancel".formatted(order), doctor, "{\"reason\":\"No\"}")
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(POST, "/api/v1/radiology/orders/%s/cancel".formatted(order()), doctor, "{\"reason\":\"Duplicate\"}")
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void permissionsFacilityAndRestrictedRecordsApply() throws Exception {
        String order = performed();
        call(PUT, "/api/v1/radiology/orders/%s/report".formatted(order), tech,
                "{\"findings\":\"f\",\"impression\":\"i\",\"critical\":false}").andExpect(status().isForbidden());
        step(order, "sign", doctor).andExpect(status().isForbidden());
        call(GET, "/api/v1/radiology/orders?facilityId=" + facility, bearer(user("RECEPTIONIST"))).andExpect(status().isForbidden());
        String elsewhere = bearer(userAt(facility(), "RADIOLOGIST"));
        call(GET, "/api/v1/radiology/orders/" + order, elsewhere).andExpect(status().isForbidden());
        step(order, "sign", elsewhere).andExpect(status().isForbidden());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, "/api/v1/radiology/orders/" + order, tech).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
    }
}
