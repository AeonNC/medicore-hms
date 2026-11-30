package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Admission → rounds and medication record → transfer → discharge. */
class InpatientIT extends IntegrationTest {

    private UUID facility;
    private String admin, reception, nurse, doctor, doctorId, patientId, bed1, bed2;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String bed(String ward, String bedCode) throws Exception {
        return read(call(POST, "/api/v1/org/wards/%s/beds".formatted(ward), admin, "{\"code\":\"%s\"}".formatted(bedCode))
                .andExpect(status().isCreated()), "$.id");
    }

    private String patient(String name) throws Exception {
        return read(call(POST, "/api/v1/patients", reception,
                patientJson(facility, name + code(), phone(), null)).andExpect(status().isCreated()), "$.id");
    }

    private String admitBody(String patient, String bed) {
        return "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"bedId\":\"%s\",\"reason\":\"Pneumonia\"}".formatted(patient, doctorId, bed);
    }

    private String admit() throws Exception {
        return read(call(POST, "/api/v1/inpatient/admissions", reception, admitBody(patientId, bed1)).andExpect(status().isCreated()), "$.id");
    }

    private String bedStatus(String bed) {
        return jdbc.sql("select status from org.bed where id = ?::uuid").param(bed).query(String.class).single();
    }

    private String encounterOf(String admission) throws Exception {
        return read(call(GET, "/api/v1/inpatient/admissions/" + admission, doctor), "$.encounterId");
    }

    /** Issues a one-line prescription on the inpatient visit and returns its id. */
    private String prescribe(String encounter, String drug, String frequency) throws Exception {
        String body = """
                {"items":[{"drugName":"%s","form":"TABLET","route":"ORAL","dose":"1 tab","frequency":"%s","durationDays":5}]}"""
                .formatted(drug, frequency);
        String visit = call(POST, "/api/v1/encounters/%s/prescriptions".formatted(encounter), doctor, body)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        java.util.List<String> ids = com.jayway.jsonpath.JsonPath.read(visit, "$.prescriptions[?(@.items[0].drugName == '%s')].id".formatted(drug));
        return ids.getLast();
    }

    private static String dose(String prescription, String status, String note) {
        return "{\"prescriptionId\":\"%s\",\"line\":0,\"status\":\"%s\",\"note\":%s}"
                .formatted(prescription, status, note == null ? "null" : "\"" + note + "\"");
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        reception = bearer(user("RECEPTIONIST"));
        nurse = bearer(user("NURSE"));
        doctor = bearer(user("DOCTOR"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Ward","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)).andExpect(status().isCreated()), "$.id");
        String ward = read(call(POST, "/api/v1/org/facilities/%s/wards".formatted(facility), admin,
                "{\"code\":\"W%s\",\"name\":\"Ward\",\"type\":\"GENERAL\"}".formatted(code())).andExpect(status().isCreated()), "$.id");
        bed1 = bed(ward, "B1");
        bed2 = bed(ward, "B2");
        patientId = patient("Inpatient");
    }

    @Test
    void admissionOccupiesTheBedOnceAndStaysOutOfOutpatientLists() throws Exception {
        String admission = admit();
        assertThat(bedStatus(bed1)).isEqualTo("OCCUPIED");
        call(GET, "/api/v1/inpatient/admissions/" + admission, nurse)
                .andExpect(jsonPath("$.admissionNumber").value(org.hamcrest.Matchers.matchesPattern("ADM/\\d{4}-\\d{2}/\\d{6}")))
                .andExpect(jsonPath("$.bedCode").value("B1")).andExpect(jsonPath("$.status").value("ADMITTED"));
        call(POST, "/api/v1/inpatient/admissions", reception, admitBody(patient("Second"), bed1))
                .andExpect(jsonPath("$.code").value("BED_UNAVAILABLE"));
        call(POST, "/api/v1/inpatient/admissions", reception, admitBody(patientId, bed2))
                .andExpect(jsonPath("$.code").value("ALREADY_ADMITTED"));
        assertThat(bedStatus(bed2)).isEqualTo("AVAILABLE");
        call(GET, "/api/v1/inpatient/admissions?facilityId=" + facility, nurse).andExpect(jsonPath("$.length()").value(1));
        // The inpatient visit is part of the patient's history but not of the day's outpatient work.
        call(GET, "/api/v1/encounters?facilityId=" + facility, doctor).andExpect(jsonPath("$.length()").value(0));
        call(GET, "/api/v1/encounters?patientId=" + patientId, doctor).andExpect(jsonPath("$.length()").value(1));
        call(POST, "/api/v1/encounters/%s/finish".formatted(encounterOf(admission)), doctor, "{}")
                .andExpect(jsonPath("$.code").value("USE_DISCHARGE"));
    }

    @Test
    void transferMovesThePatientAndSendsTheOldBedForCleaning() throws Exception {
        String admission = admit();
        call(POST, "/api/v1/inpatient/admissions/%s/transfer".formatted(admission), nurse,
                "{\"bedId\":\"%s\",\"reason\":\"Closer to nurses\"}".formatted(bed2))
                .andExpect(jsonPath("$.bedCode").value("B2")).andExpect(jsonPath("$.stays.length()").value(2));
        assertThat(bedStatus(bed1)).isEqualTo("CLEANING");
        assertThat(bedStatus(bed2)).isEqualTo("OCCUPIED");
        call(POST, "/api/v1/inpatient/admissions/%s/transfer".formatted(admission), nurse,
                "{\"bedId\":\"%s\",\"reason\":\"Back again\"}".formatted(bed1))
                .andExpect(jsonPath("$.code").value("BED_UNAVAILABLE"));
        assertThat(bedStatus(bed2)).isEqualTo("OCCUPIED");
    }

    @Test
    void medicationRecordGuardsDosesAndIsAppendOnly() throws Exception {
        String admission = admit();
        String mar = "/api/v1/inpatient/admissions/%s/mar".formatted(admission);
        String rx = prescribe(encounterOf(admission), "Paracetamol", "BD");

        call(POST, mar, doctor, dose(rx, "GIVEN", null)).andExpect(status().isForbidden());
        call(POST, mar, nurse, dose(rx, "HELD", null)).andExpect(jsonPath("$.code").value("NOTE_REQUIRED"));
        call(POST, mar, nurse, dose(rx, "HELD", "Patient asleep")).andExpect(status().isCreated());
        call(POST, mar, nurse, dose(rx, "GIVEN", null)).andExpect(status().isCreated());
        call(POST, mar, nurse, dose(rx, "GIVEN", null)).andExpect(status().isCreated());
        call(POST, mar, nurse, dose(rx, "GIVEN", null)).andExpect(jsonPath("$.code").value("DOSE_LIMIT"));

        String record = jdbc.sql("""
                select id from inpatient.medication_administration where admission_id = ?::uuid and status = 'GIVEN'
                order by administered_at desc limit 1""").param(admission).query(UUID.class).single().toString();
        call(POST, mar + "/%s/error".formatted(record), nurse, "{\"reason\":\"Charted on wrong patient\"}").andExpect(status().isOk());
        call(POST, mar, nurse, dose(rx, "GIVEN", null)).andExpect(status().isCreated());
        call(GET, mar, nurse).andExpect(jsonPath("$[0].drugName").value("Paracetamol"))
                .andExpect(jsonPath("$[0].records.length()").value(4))
                .andExpect(jsonPath("$[0].givenToday").value(2));

        assertThatThrownBy(() -> jdbc.sql("update inpatient.medication_administration set status = 'HELD'").update())
                .rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("delete from inpatient.medication_administration").update())
                .rootCause().hasMessageContaining("append-only");
    }

    @Test
    void medicationRecordRefusesLateAllergiesAndCancelledOrders() throws Exception {
        String admission = admit();
        String mar = "/api/v1/inpatient/admissions/%s/mar".formatted(admission);
        String encounter = encounterOf(admission);
        String rx = prescribe(encounter, "Amoxicillin", "TDS");
        call(POST, "/api/v1/patients/%s/allergies".formatted(patientId), nurse,
                "{\"category\":\"DRUG\",\"substance\":\"amoxicillin\",\"severity\":\"SEVERE\"}").andExpect(status().isCreated());
        call(POST, mar, nurse, dose(rx, "GIVEN", null)).andExpect(jsonPath("$.code").value("ALLERGY_CONFLICT"));
        call(POST, mar, nurse, dose(rx, "HELD", "New allergy recorded")).andExpect(status().isCreated());

        String other = prescribe(encounter, "Cetirizine", "OD");
        call(POST, "/api/v1/encounters/%s/prescriptions/%s/cancel".formatted(encounter, other), doctor, "{\"reason\":\"Not needed\"}")
                .andExpect(status().isOk());
        call(POST, mar, nurse, dose(other, "GIVEN", null)).andExpect(jsonPath("$.code").value("ORDER_CANCELLED"));
    }

    @Test
    void dischargeNeedsASummaryThenClosesTheStay() throws Exception {
        String admission = admit();
        String base = "/api/v1/inpatient/admissions/" + admission;
        String rx = prescribe(encounterOf(admission), "Paracetamol", "BD");
        String summary = """
                {"outcome":"ROUTINE","diagnosisSummary":"Community acquired pneumonia","courseInHospital":"Improved on antibiotics",
                 "conditionAtDischarge":"Stable","advice":"Rest","followUpOn":null}""";

        call(PUT, base + "/discharge-summary", nurse, summary).andExpect(status().isForbidden());
        call(POST, base + "/discharge", doctor).andExpect(jsonPath("$.code").value("SUMMARY_INCOMPLETE"));
        call(PUT, base + "/discharge-summary", doctor, "{\"outcome\":\"ROUTINE\",\"advice\":\"Rest\"}").andExpect(status().isOk());
        call(POST, base + "/discharge", doctor).andExpect(jsonPath("$.code").value("SUMMARY_INCOMPLETE"));
        call(PUT, base + "/discharge-summary", doctor, summary).andExpect(status().isOk());
        call(GET, base, reception).andExpect(jsonPath("$.summary").doesNotExist());
        call(POST, base + "/discharge", doctor).andExpect(jsonPath("$.status").value("DISCHARGED"))
                .andExpect(jsonPath("$.summary.signedByName").value("Test user"));

        assertThat(bedStatus(bed1)).isEqualTo("CLEANING");
        call(PUT, base + "/discharge-summary", doctor, summary).andExpect(jsonPath("$.code").value("NOT_ADMITTED"));
        call(POST, base + "/mar", nurse, dose(rx, "GIVEN", null)).andExpect(jsonPath("$.code").value("NOT_ADMITTED"));
        call(GET, "/api/v1/inpatient/admissions?facilityId=" + facility, nurse).andExpect(jsonPath("$.length()").value(0));
        call(GET, "/api/v1/inpatient/admissions?patientId=" + patientId, nurse).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void anotherFacilitysInpatientsAreClosed() throws Exception {
        String admission = admit();
        String outsider = bearer(userAt(facility(), "DOCTOR", "NURSE"));
        call(GET, "/api/v1/inpatient/admissions?facilityId=" + facility, outsider).andExpect(status().isForbidden());
        call(GET, "/api/v1/inpatient/admissions?patientId=" + patientId, outsider).andExpect(jsonPath("$.length()").value(0));
        call(GET, "/api/v1/inpatient/admissions/" + admission, outsider).andExpect(status().isForbidden());
        call(GET, "/api/v1/inpatient/admissions/%s/mar".formatted(admission), outsider).andExpect(status().isForbidden());
        call(POST, "/api/v1/inpatient/admissions/%s/transfer".formatted(admission), outsider,
                "{\"bedId\":\"%s\",\"reason\":\"No\"}".formatted(bed2)).andExpect(status().isForbidden());
        call(POST, "/api/v1/inpatient/admissions", outsider, admitBody(patient("Other"), bed2)).andExpect(status().isForbidden());
    }

    @Test
    void aRestrictedPatientsStayHistoryNeedsRecordAccess() throws Exception {
        admit();
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, "/api/v1/inpatient/admissions?patientId=" + patientId, nurse)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, "/api/v1/inpatient/admissions?patientId=" + patientId, admin).andExpect(jsonPath("$.length()").value(1));
    }
}
