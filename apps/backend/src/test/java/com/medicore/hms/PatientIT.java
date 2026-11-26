package com.medicore.hms;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PatientIT extends IntegrationTest {

    private static String phone() {
        return "9" + String.valueOf(System.nanoTime()).substring(4, 13);
    }

    @Test
    void registerSearchAndViewWithEncryptionAtRestAndAccessAudit() throws Exception {
        String reception = bearer(user("RECEPTIONIST"));
        String phone = phone();
        var created = call(POST, "/api/v1/patients", reception, patientJson(facility(), "Asha", phone,
                "\"identifiers\":[{\"type\":\"ABHA_NUMBER\",\"value\":\"12-3456-7890-1234\"}]"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mrn").value(org.hamcrest.Matchers.matchesPattern("MC-\\d{2}-\\d{8}")))
                .andExpect(jsonPath("$.identifiers[0].maskedValue").value("**********1234"));
        String id = read(created, "$.id"), mrn = read(created, "$.mrn");

        call(POST, "/api/v1/patients/search", reception, "{\"query\":\"%s\"}".formatted(phone)).andExpect(jsonPath("$[0].id").value(id));
        call(POST, "/api/v1/patients/search", reception, "{\"query\":\"%s\"}".formatted(mrn)).andExpect(jsonPath("$[0].id").value(id));
        call(POST, "/api/v1/patients/search", reception, "{\"query\":\"12345678901234\"}").andExpect(jsonPath("$[0].id").value(id));
        call(POST, "/api/v1/patients/search", reception, "{\"query\":\"asha tes\"}").andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.hasItem(id)));
        call(GET, "/api/v1/patients/" + id, reception).andExpect(status().isOk()).andExpect(jsonPath("$.phone").value(phone));

        String stored = jdbc.sql("select phone_enc from patient.patient where id = ?::uuid").param(id).query(String.class).single();
        assertThat(stored).startsWith("v1:").doesNotContain(phone);
        assertThat(jdbc.sql("select count(*) from audit.audit_log where action = 'PATIENT_VIEW' and patient_id = ?::uuid")
                .param(id).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void likelyDuplicateNeedsExplicitConfirmation() throws Exception {
        String reception = bearer(user("RECEPTIONIST"));
        UUID facility = facility();
        String phone = phone();
        call(POST, "/api/v1/patients", reception, patientJson(facility, "Ravi", phone, null)).andExpect(status().isCreated());
        call(POST, "/api/v1/patients", reception, patientJson(facility, "Ravi", phone, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POSSIBLE_DUPLICATE"))
                .andExpect(jsonPath("$.candidates", hasSize(1)));
        call(POST, "/api/v1/patients", reception, patientJson(facility, "Ravi", phone, "\"confirmNotDuplicate\":true"))
                .andExpect(status().isCreated());
    }

    @Test
    void fullAadhaarNumbersAreRefused() throws Exception {
        call(POST, "/api/v1/patients", bearer(user("RECEPTIONIST")), patientJson(facility(), "Meera", phone(),
                "\"identifiers\":[{\"type\":\"AADHAAR_LAST4\",\"value\":\"123412341234\"}]"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDENTIFIER"));
    }

    @Test
    void restrictedRecordNeedsBreakGlassWhichIsAudited() throws Exception {
        String reception = bearer(user("RECEPTIONIST"));
        String id = read(call(POST, "/api/v1/patients", reception, patientJson(facility(), "Kiran", phone(), "\"restricted\":true")), "$.id");

        String doctor = bearer(user("DOCTOR"));
        call(GET, "/api/v1/patients/" + id, doctor).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(POST, "/api/v1/patients/%s/break-glass".formatted(id), doctor,
                "{\"reasonCode\":\"EMERGENCY_CARE\",\"reason\":\"Unconscious patient brought to casualty\"}").andExpect(status().isNoContent());
        call(GET, "/api/v1/patients/" + id, doctor).andExpect(status().isOk());
        assertThat(jdbc.sql("select count(*) from audit.audit_log where action = 'BREAK_GLASS' and patient_id = ?::uuid")
                .param(id).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void onlyClinicalStaffRecordAllergiesAndStaleEditsAreRejected() throws Exception {
        String reception = bearer(user("RECEPTIONIST"));
        UUID facility = facility();
        String id = read(call(POST, "/api/v1/patients", reception, patientJson(facility, "Sunil", phone(), null)), "$.id");
        String allergy = "{\"substance\":\"Penicillin\",\"category\":\"DRUG\",\"severity\":\"SEVERE\",\"reaction\":\"Anaphylaxis\"}";

        call(POST, "/api/v1/patients/%s/allergies".formatted(id), reception, allergy).andExpect(status().isForbidden());
        call(POST, "/api/v1/patients/%s/allergies".formatted(id), bearer(user("NURSE")), allergy).andExpect(status().isCreated());
        call(GET, "/api/v1/patients/" + id, reception).andExpect(jsonPath("$.allergies[0].substance").value("Penicillin"));

        String stale = patientJson(facility, "Sunil", phone(), "\"version\":99");
        call(PUT, "/api/v1/patients/" + id, reception, stale).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
    }
}
