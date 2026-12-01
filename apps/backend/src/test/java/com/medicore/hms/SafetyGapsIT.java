package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SafetyGapsIT extends IntegrationTest {

    private UUID facility;
    private String admin, doctor, nurse, doctorId, patientId, appointment, encounter;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        nurse = bearer(user("NURSE"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Safe","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)), "$.id");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Safe" + code(), phone(), null)), "$.id");
        appointment = read(call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId)), "$.id");
        encounter = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointment), admin), "$.id");
    }

    @Test
    void anAllergyIsMatchedThroughTheGenericNameOfABrand() throws Exception {
        String brand = "Brandamox" + code();
        String generic = "genericillin" + code().toLowerCase();
        call(POST, "/api/v1/inventory/items", bearer(user("STORE_MANAGER")), """
                {"code":"I-%s","kind":"DRUG","name":"%s 500","genericName":"%s","form":"TABLET","unit":"TAB","gstRate":12,"schedule":"H",
                 "reorderLevel":0,"active":true}""".formatted(code(), brand, generic)).andExpect(status().isCreated());
        call(POST, "/api/v1/patients/%s/allergies".formatted(patientId), doctor,
                "{\"substance\":\"%s\",\"category\":\"DRUG\",\"severity\":\"SEVERE\"}".formatted(generic)).andExpect(status().isCreated());
        call(POST, "/api/v1/encounters/%s/prescriptions".formatted(encounter), doctor,
                "{\"items\":[{\"drugName\":\"%s\",\"form\":\"TABLET\",\"route\":\"ORAL\",\"dose\":\"1\",\"frequency\":\"BD\",\"durationDays\":3}]}"
                        .formatted(brand)).andExpect(jsonPath("$.code").value("ALLERGY_CONFLICT"));
    }

    @Test
    void aFinishedVisitBooksItsFollowUpIntoTheDoctorsSlot() throws Exception {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(7);
        call(PUT, "/api/v1/doctors/%s/availability".formatted(doctorId), admin,
                "[{\"dayOfWeek\":%d,\"startTime\":\"10:00\",\"endTime\":\"11:00\",\"slotMinutes\":30}]".formatted(day.getDayOfWeek().getValue()))
                .andExpect(status().isOk());
        String slot = read(call(GET, "/api/v1/doctors/%s/slots?date=%s".formatted(doctorId, day), doctor), "$[0].startAt");
        String path = "/api/v1/encounters/%s/follow-up".formatted(encounter);
        String body = "{\"startAt\":\"%s\"}".formatted(slot);
        call(POST, path, doctor, body).andExpect(jsonPath("$.code").value("INVALID_STATE")); // finish the visit first
        call(PUT, "/api/v1/encounters/%s/note".formatted(encounter), doctor, "{\"assessment\":\"Review\"}").andExpect(status().isOk());
        String note = read(call(GET, "/api/v1/encounters/" + encounter, doctor), "$.notes[0].id");
        call(POST, "/api/v1/encounters/%s/notes/%s/sign".formatted(encounter, note), doctor).andExpect(status().isOk());
        call(POST, "/api/v1/encounters/%s/finish".formatted(encounter), doctor, "{\"followUpOn\":\"%s\"}".formatted(day))
                .andExpect(status().isOk());
        call(POST, path, nurse, body).andExpect(status().isForbidden());
        call(POST, path, doctor, body).andExpect(status().isNoContent());
        call(GET, "/api/v1/appointments?doctorId=%s&date=%s".formatted(doctorId, day), admin)
                .andExpect(jsonPath("$[0].type").value("FOLLOW_UP"));
        call(POST, path, doctor, body).andExpect(jsonPath("$.code").value("SLOT_UNAVAILABLE"));
    }

    @Test
    void listsWithholdTheComplaintOfARestrictedPatient() throws Exception {
        call(POST, "/api/v1/encounters/%s/triage".formatted(encounter), nurse, "{\"priority\":\"URGENT\",\"chiefComplaint\":\"Private matter\"}");
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        String list = "/api/v1/encounters?facilityId=" + facility;
        call(GET, list, nurse).andExpect(jsonPath("$[0].chiefComplaint").value("Restricted"));
        call(GET, list, admin).andExpect(jsonPath("$[0].chiefComplaint").value("Private matter"));
    }

    @Test
    void aDeferredDonorCannotRegisterAgainAndLookAlikesAreFlagged() throws Exception {
        String tech = bearer(user("BLOOD_BANK_TECH"));
        String name = "Donor " + code();
        String body = "{\"facilityId\":\"%s\",\"name\":\"%s\",\"sex\":\"MALE\",\"dateOfBirth\":\"1990-01-01\"%s}";
        call(POST, "/api/v1/blood-bank/donors", tech, body.formatted(facility, name, "")).andExpect(status().isCreated());
        call(POST, "/api/v1/blood-bank/donors", tech, body.formatted(facility, name.toUpperCase(), ""))
                .andExpect(jsonPath("$.code").value("POSSIBLE_DUPLICATE_DONOR"));
        call(POST, "/api/v1/blood-bank/donors", tech, body.formatted(facility, name, ",\"confirmNotDuplicate\":true"))
                .andExpect(status().isCreated());
        jdbc.sql("update bloodbank.donor set deferred = true where name = ?").param(name).update();
        call(POST, "/api/v1/blood-bank/donors", tech, body.formatted(facility, name, ",\"confirmNotDuplicate\":true"))
                .andExpect(jsonPath("$.code").value("DONOR_DEFERRED"));
    }
}
