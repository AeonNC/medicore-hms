package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Check-in → triage/vitals → consultation → diagnosis → prescription → finish, with the safety rules on the way. */
class OpdFlowIT extends IntegrationTest {

    private UUID facility;
    private String reception, nurse, doctor, patientId, encounterId;

    @BeforeEach
    void checkInAWalkIn() throws Exception {
        facility = facility();
        jdbc.sql("insert into billing.tariff (id, code, name, category, price) values (?, ?, 'OPD consultation', 'CONSULTATION', 500)")
                .params(UUID.randomUUID(), "C-" + UUID.randomUUID().toString().substring(0, 8)).update();
        String doctorId = read(call(POST, "/api/v1/staff", bearer(user("HOSPITAL_ADMIN")), """
                {"employeeCode":"D%s","fullName":"Dr Flow","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(UUID.randomUUID().toString().substring(0, 8).toUpperCase(), facility)), "$.id");
        reception = bearer(user("RECEPTIONIST"));
        nurse = bearer(user("NURSE"));
        doctor = bearer(user("DOCTOR"));
        patientId = read(call(POST, "/api/v1/patients", reception,
                patientJson(facility, "Flow", phone(), null)), "$.id");
        String appointmentId = read(call(POST, "/api/v1/appointments/walk-in", reception,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId)), "$.id");
        encounterId = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointmentId), doctor)
                .andExpect(jsonPath("$.status").value("OPEN")), "$.id");
    }

    private String enc(String suffix) {
        return "/api/v1/encounters/" + encounterId + suffix;
    }

    @Test
    void checkInOpensAVisitAndADraftConsultationBill() throws Exception {
        call(GET, "/api/v1/bills?patientId=" + patientId, reception)
                .andExpect(jsonPath("$[0].status").value("DRAFT"))
                .andExpect(jsonPath("$[0].total").value(500.00));
    }

    @Test
    void nursesRecordTriageAndPlausibleVitals() throws Exception {
        call(POST, enc("/triage"), nurse, "{\"priority\":\"URGENT\",\"chiefComplaint\":\"Fever for 3 days\"}")
                .andExpect(jsonPath("$.triagePriority").value("URGENT"));
        call(POST, enc("/vitals"), nurse, "{\"temperatureC\":38.6,\"pulseBpm\":104,\"systolicMmhg\":124,\"diastolicMmhg\":82,\"spo2Pct\":97}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.vitals[0].pulseBpm").value(104));
        call(POST, enc("/vitals"), nurse, "{\"systolicMmhg\":80,\"diastolicMmhg\":90}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IMPLAUSIBLE_BP"));
        call(POST, enc("/vitals"), nurse, "{\"spo2Pct\":120}").andExpect(status().isBadRequest());
        call(POST, enc("/vitals"), nurse, "{}").andExpect(jsonPath("$.code").value("EMPTY_VITALS"));
    }

    @Test
    void onlyDoctorsWriteDiagnosesAndCodesMustExist() throws Exception {
        String dx = "{\"code\":\"I10\",\"kind\":\"FINAL\",\"primary\":true}";
        call(POST, enc("/diagnoses"), reception, dx).andExpect(status().isForbidden());
        call(POST, enc("/diagnoses"), bearer(user("PHARMACIST")), dx).andExpect(status().isForbidden());
        call(POST, enc("/diagnoses"), doctor, dx).andExpect(status().isCreated())
                .andExpect(jsonPath("$.diagnoses[0].title").value("Essential (primary) hypertension"));
        call(POST, enc("/diagnoses"), doctor, "{\"code\":\"Q99.9\",\"kind\":\"FINAL\"}")
                .andExpect(jsonPath("$.code").value("UNKNOWN_ICD10"));
        call(GET, "/api/v1/icd10?q=diabetes", doctor).andExpect(jsonPath("$[0].code").value("E11.9"));
    }

    @Test
    void signedNotesAreLockedAndChangedOnlyByAmendment() throws Exception {
        call(POST, enc("/finish"), doctor, "{}").andExpect(jsonPath("$.code").value("NOTE_REQUIRED"));
        String noteId = read(call(PUT, enc("/note"), doctor, "{\"history\":\"Fever 3 days\",\"assessment\":\"Viral fever\"}"), "$.notes[0].id");
        call(POST, enc("/notes/%s/sign".formatted(noteId)), doctor).andExpect(jsonPath("$.notes[0].status").value("SIGNED"));
        call(PUT, enc("/note"), doctor, "{\"noteId\":\"%s\",\"history\":\"changed\"}".formatted(noteId))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOTE_LOCKED"));

        String amendment = read(call(POST, enc("/notes/%s/amend".formatted(noteId)), doctor), "$.notes[1].id");
        call(POST, enc("/finish"), doctor, "{}").andExpect(jsonPath("$.code").value("DRAFT_OPEN"));
        call(PUT, enc("/note"), doctor, "{\"noteId\":\"%s\",\"history\":\"Fever 4 days\",\"assessment\":\"Viral fever\"}".formatted(amendment));
        call(POST, enc("/notes/%s/sign".formatted(amendment)), doctor)
                .andExpect(jsonPath("$.notes[0].status").value("AMENDED"))
                .andExpect(jsonPath("$.notes[1].status").value("SIGNED"));
    }

    @Test
    void allergyClashNeedsAWrittenOverrideAndFinishingClosesTheVisit() throws Exception {
        call(POST, "/api/v1/patients/%s/allergies".formatted(patientId), nurse,
                "{\"substance\":\"Penicillin\",\"category\":\"DRUG\",\"severity\":\"SEVERE\"}").andExpect(status().isCreated());
        String rx = """
                {"items":[{"drugName":"Penicillin V","strength":"250 mg","form":"TABLET","route":"ORAL","dose":"1 tab",
                "frequency":"TDS","durationDays":5}]%s}""";
        call(POST, enc("/prescriptions"), doctor, rx.formatted(""))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALLERGY_CONFLICT"));
        call(POST, enc("/prescriptions"), doctor, rx.formatted(",\"allergyOverride\":\"Tolerated penicillin V last year, mild rash only\""))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.prescriptions[0].items[0].frequency").value("TDS"));
        assertThat(jdbc.sql("select count(*) from audit.audit_log where action = 'ALLERGY_OVERRIDE' and patient_id = ?::uuid")
                .param(patientId).query(Long.class).single()).isEqualTo(1);

        String noteId = read(call(PUT, enc("/note"), doctor, "{\"assessment\":\"Tonsillitis\"}"), "$.notes[0].id");
        call(POST, enc("/notes/%s/sign".formatted(noteId)), doctor);
        call(POST, enc("/finish"), doctor, "{\"followUpOn\":\"%s\",\"followUpAdvice\":\"Review if fever persists\"}"
                .formatted(LocalDate.now().plusDays(7))).andExpect(jsonPath("$.status").value("FINISHED"));
        call(POST, enc("/vitals"), nurse, "{\"pulseBpm\":80}").andExpect(jsonPath("$.code").value("ENCOUNTER_CLOSED"));
        call(GET, "/api/v1/appointments?facilityId=" + facility, reception).andExpect(jsonPath("$[0].status").value("COMPLETED"));
        call(GET, "/api/v1/dashboard/opd?facilityId=" + facility, reception).andExpect(jsonPath("$.visitsFinished").value(1));
    }

    @Test
    void aRestrictedPatientsVisitsAndBillsNeedRecordAccess() throws Exception {
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, "/api/v1/encounters?patientId=" + patientId, nurse)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, "/api/v1/bills?patientId=" + patientId, reception)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        String superAdmin = bearer(user("SUPER_ADMIN"));
        call(GET, "/api/v1/encounters?patientId=" + patientId, superAdmin).andExpect(jsonPath("$.length()").value(1));
        call(GET, "/api/v1/bills?patientId=" + patientId, superAdmin).andExpect(jsonPath("$.length()").value(1));
    }
}
