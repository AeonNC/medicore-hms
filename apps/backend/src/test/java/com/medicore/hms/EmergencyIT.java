package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EmergencyIT extends IntegrationTest {

    private static final String BASE = "/api/v1/emergency/visits";

    private UUID facility;
    private String admin, doctor, nurse, reception, doctorId, patientId;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String patient(String name) throws Exception {
        return read(call(POST, "/api/v1/patients", admin, patientJson(facility, name + code(), phone(), null))
                .andExpect(status().isCreated()), "$.id");
    }

    private ResultActions arrive(String body) throws Exception {
        return call(POST, BASE, reception,
                "{\"facilityId\":\"%s\",\"doctorId\":\"%s\",\"complaint\":\"Chest pain\",\"arrivalMode\":\"WALK_IN\",%s}"
                        .formatted(facility, doctorId, body));
    }

    private String known(String patient) throws Exception {
        return read(arrive("\"patientId\":\"%s\"".formatted(patient)).andExpect(status().isCreated()), "$.id");
    }

    private String unknown() throws Exception {
        return read(arrive("\"unidentified\":{\"sex\":\"MALE\",\"ageYears\":40,\"description\":\"Blue shirt\"}")
                .andExpect(status().isCreated()), "$.id");
    }

    private ResultActions step(String visit, String action, String who, String body) throws Exception {
        return call(POST, BASE + "/%s/%s".formatted(visit, action), who, body);
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        nurse = bearer(user("NURSE"));
        reception = bearer(user("RECEPTIONIST"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Casualty","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)).andExpect(status().isCreated()), "$.id");
        patientId = patient("Casualty");
    }

    @Test
    void anArrivalIsTriagedTreatedAndEndsWithOneOutcome() throws Exception {
        String visit = known(patientId);
        step(visit, "triage", nurse, "{\"category\":\"VERY_URGENT\"}").andExpect(jsonPath("$.category").value("VERY_URGENT"));
        step(visit, "start", doctor, "{\"bay\":\"Resus 1\"}").andExpect(jsonPath("$.status").value("IN_TREATMENT"));
        String encounter = read(call(GET, BASE + "/" + visit, doctor), "$.encounterId");
        call(POST, "/api/v1/encounters/%s/vitals".formatted(encounter), nurse, "{\"pulseBpm\":110}").andExpect(status().isCreated());
        // The visit ends through the emergency workflow only.
        call(POST, "/api/v1/encounters/%s/finish".formatted(encounter), doctor, "{}").andExpect(jsonPath("$.code").value("USE_OUTCOME"));
        step(visit, "close", doctor, "{\"outcome\":\"DISCHARGED\",\"note\":\"Pain settled\"}")
                .andExpect(jsonPath("$.status").value("CLOSED")).andExpect(jsonPath("$.outcome").value("DISCHARGED"));
        step(visit, "close", doctor, "{\"outcome\":\"TRANSFERRED\",\"note\":\"x\"}").andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(GET, "/api/v1/encounters/" + encounter, doctor).andExpect(jsonPath("$.status").value("FINISHED"));
    }

    @Test
    void theBoardShowsUntriagedFirstThenByCategory() throws Exception {
        String standard = known(patientId);
        step(standard, "triage", nurse, "{\"category\":\"STANDARD\"}");
        String immediate = known(patient("Second"));
        step(immediate, "triage", nurse, "{\"category\":\"IMMEDIATE\"}");
        String waiting = known(patient("Third"));
        call(GET, BASE + "?facilityId=" + facility, nurse).andExpect(jsonPath("$[0].id").value(waiting))
                .andExpect(jsonPath("$[1].id").value(immediate)).andExpect(jsonPath("$[2].id").value(standard));
    }

    @Test
    void onePatientHasOneOpenVisitAndAdmittedNeedsAnAdmission() throws Exception {
        String visit = known(patientId);
        arrive("\"patientId\":\"%s\"".formatted(patientId)).andExpect(jsonPath("$.code").value("ALREADY_IN_EMERGENCY"));
        step(visit, "close", doctor, "{\"outcome\":\"ADMITTED\",\"note\":\"To ward\"}").andExpect(jsonPath("$.code").value("NOT_ADMITTED"));
        String ward = read(call(POST, "/api/v1/org/facilities/%s/wards".formatted(facility), admin,
                "{\"code\":\"W%s\",\"name\":\"Ward\",\"type\":\"GENERAL\"}".formatted(code())), "$.id");
        String bed = read(call(POST, "/api/v1/org/wards/%s/beds".formatted(ward), admin, "{\"code\":\"B1\"}"), "$.id");
        call(POST, "/api/v1/inpatient/admissions", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"bedId\":\"%s\",\"reason\":\"ACS\"}".formatted(patientId, doctorId, bed))
                .andExpect(status().isCreated());
        step(visit, "close", doctor, "{\"outcome\":\"ADMITTED\",\"note\":\"To ward\"}").andExpect(status().isOk());
        known(patientId); // a closed visit does not block the next one
    }

    @Test
    void anUnidentifiedPatientCanBeRegisteredAndLaterMatched() throws Exception {
        call(POST, "/api/v1/patients/%s/allergies".formatted(patientId), doctor,
                "{\"substance\":\"Penicillin\",\"category\":\"DRUG\",\"severity\":\"SEVERE\"}").andExpect(status().isCreated());
        String visit = unknown();
        unknown(); // two unknown patients are two people
        String unknownPatient = read(call(GET, BASE + "/" + visit, doctor).andExpect(jsonPath("$.unidentified").value(true))
                .andExpect(jsonPath("$.patient.name").value(startsWith("Unknown"))), "$.patient.id");
        step(visit, "identify", reception, "{\"patientId\":\"%s\"}".formatted(unknownPatient)).andExpect(jsonPath("$.code").value("SAME_RECORD"));
        step(visit, "identify", reception, "{\"patientId\":\"%s\"}".formatted(patientId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.matchedTo.id").value(patientId));
        call(GET, "/api/v1/patients/" + unknownPatient, doctor).andExpect(jsonPath("$.allergies[0].substance").value("Penicillin"));
        step(visit, "identify", reception, "{\"patientId\":\"%s\"}".formatted(patientId)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        step(known(patient("Named")), "identify", reception, "{\"patientId\":\"%s\"}".formatted(patientId))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void rolesFacilityAndRestrictedRecordsApply() throws Exception {
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        String visit = known(patientId); // care is not blocked by a restricted record
        call(GET, BASE + "?facilityId=" + facility, reception).andExpect(jsonPath("$[0].complaint").value("Restricted"))
                .andExpect(jsonPath("$[0].patient.name").value("Restricted record"));
        call(GET, BASE + "/" + visit, nurse).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        step(visit, "triage", reception, "{\"category\":\"URGENT\"}").andExpect(status().isForbidden());
        step(visit, "close", nurse, "{\"outcome\":\"DISCHARGED\",\"note\":\"x\"}").andExpect(status().isForbidden());
        call(GET, BASE + "?facilityId=" + facility, bearer(user("CASHIER"))).andExpect(status().isForbidden());
        String elsewhere = bearer(userAt(facility(), "DOCTOR"));
        call(GET, BASE + "?facilityId=" + facility, elsewhere).andExpect(status().isForbidden());
        step(visit, "triage", elsewhere, "{\"category\":\"URGENT\"}").andExpect(status().isForbidden());
    }

    @Test
    void matchingToARestrictedRecordNeedsAccessAndKeepsItRestricted() throws Exception {
        call(POST, "/api/v1/patients/%s/allergies".formatted(patientId), doctor,
                "{\"substance\":\"Sulfa\",\"category\":\"DRUG\",\"severity\":\"SEVERE\"}").andExpect(status().isCreated());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        String visit = unknown();
        String unknownPatient = read(call(GET, BASE + "/" + visit, doctor), "$.patient.id");
        String match = "{\"patientId\":\"%s\"}".formatted(patientId);

        // Otherwise anyone could read a restricted record's allergies by matching it to an open one.
        step(visit, "identify", reception, match).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, "/api/v1/patients/" + unknownPatient, doctor).andExpect(jsonPath("$.allergies.length()").value(0));

        call(POST, "/api/v1/patients/%s/break-glass".formatted(patientId), nurse,
                "{\"reasonCode\":\"EMERGENCY_CARE\",\"reason\":\"Brought in unconscious\"}").andExpect(status().isNoContent());
        step(visit, "identify", nurse, match).andExpect(status().isOk());
        // What was copied from a restricted record stays protected.
        call(GET, "/api/v1/patients/" + unknownPatient, bearer(user("NURSE")))
                .andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, "/api/v1/patients/" + unknownPatient, admin).andExpect(jsonPath("$.allergies[0].substance").value("Sulfa"));
    }
}
