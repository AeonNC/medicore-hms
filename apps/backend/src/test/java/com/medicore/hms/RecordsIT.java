package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Stage 12: birth and death records. */
class RecordsIT extends IntegrationTest {

    private static final String RECORDS = "/api/v1/records";

    private UUID facility;
    private String admin, doctor, registrar, patientId;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        registrar = bearer(userAt(facility, "MEDICAL_RECORDS"));
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Rec" + code(), phone(), null)), "$.id");
    }

    private static String yesterday() {
        return LocalDateTime.now(ZoneId.of("Asia/Kolkata")).minusDays(1).truncatedTo(ChronoUnit.MINUTES).toString();
    }

    private String birth(String child, String when) {
        return """
                {"facilityId":"%s","kind":"BIRTH","birth":{"childName":"%s","sex":"FEMALE","bornAt":"%s","place":"Labour ward",
                 "motherName":"Asha","address":"4 Hill Street","weightGrams":3100,"deliveryType":"NORMAL","attendedBy":"Dr Rao"}}"""
                .formatted(facility, child, when);
    }

    private String death(String patient) {
        return """
                {"facilityId":"%s","kind":"DEATH","patientId":%s,"death":{"name":"Mohan","sex":"MALE","ageYears":71,"diedAt":"%s",
                 "place":"ICU","causeImmediate":"Cardiac arrest","manner":"NATURAL","address":"9 Park Road","certifiedBy":"Dr Rao"}}"""
                .formatted(facility, patient == null ? "null" : "\"" + patient + "\"", yesterday());
    }

    private String draft(String body) throws Exception {
        return read(call(POST, RECORDS, doctor, body).andExpect(status().isCreated()), "$.id");
    }

    private String register(String id) throws Exception {
        return read(call(POST, RECORDS + "/%s/register".formatted(id), registrar).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REGISTERED")), "$.number");
    }

    private static int serial(String number) {
        return Integer.parseInt(number.substring(number.lastIndexOf('/') + 1));
    }

    @Test
    void numbersAreConsecutiveAndGivenOnlyOnRegistration() throws Exception {
        String first = draft(birth("Anu", yesterday()));
        call(GET, RECORDS + "/" + first, doctor).andExpect(jsonPath("$.number").doesNotExist()).andExpect(jsonPath("$.status").value("DRAFT"));
        String cancelled = draft(birth("Dup", yesterday()));
        call(POST, RECORDS + "/%s/cancel".formatted(cancelled), doctor, "{\"reason\":\"Entered twice\"}")
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        String one = register(first), two = register(draft(birth("Binu", yesterday())));
        assertThat(one).startsWith("BR/");
        assertThat(serial(two)).isEqualTo(serial(one) + 1);
        // Deaths have their own series.
        assertThat(register(draft(death(null)))).startsWith("DR/");
    }

    @Test
    void aSecondPersonRegistersAndNothingRegisteredCanChangeOrBeDeleted() throws Exception {
        String name = userAt(facility, "MEDICAL_RECORDS");
        String self = bearer(name);
        String id = read(call(POST, RECORDS, self, birth("Anu", yesterday())).andExpect(status().isCreated()), "$.id");
        call(POST, RECORDS + "/%s/register".formatted(id), self).andExpect(jsonPath("$.code").value("OWN_ENTRY"));
        call(POST, RECORDS + "/%s/register".formatted(id), doctor).andExpect(status().isForbidden());
        register(id);

        call(PUT, RECORDS + "/" + id, doctor, birth("Changed", yesterday())).andExpect(jsonPath("$.code").value("NOT_DRAFT"));
        call(POST, RECORDS + "/%s/cancel".formatted(id), doctor, "{\"reason\":\"x\"}").andExpect(jsonPath("$.code").value("NOT_DRAFT"));
        for (String sql : new String[]{"delete from registry.event where id = ?::uuid",
                "update registry.event set details = '{}' where id = ?::uuid",
                "update registry.event set number = 'BR/x' where id = ?::uuid"}) {
            assertThatThrownBy(() -> jdbc.sql(sql).param(id).update()).isInstanceOf(DataAccessException.class);
        }
        String draftOnly = draft(birth("Dup", yesterday()));
        assertThatThrownBy(() -> jdbc.sql("delete from registry.event where id = ?::uuid").param(draftOnly).update())
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void aCorrectionIsANewEntryThatReplacesTheOldOne() throws Exception {
        String original = draft(birth("Ann", yesterday()));
        call(POST, RECORDS + "/%s/corrections".formatted(original), doctor, "{\"reason\":\"Spelling\"}")
                .andExpect(jsonPath("$.code").value("NOT_REGISTERED"));
        String first = register(original);
        String correction = read(call(POST, RECORDS + "/%s/corrections".formatted(original), doctor, "{\"reason\":\"Spelling\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.birth.childName").value("Ann")), "$.id");
        call(POST, RECORDS + "/%s/corrections".formatted(original), doctor, "{\"reason\":\"Again\"}")
                .andExpect(jsonPath("$.code").value("CORRECTION_OPEN"));
        call(PUT, RECORDS + "/" + correction, doctor, birth("Anne", yesterday())).andExpect(status().isOk());
        assertThat(register(correction)).isNotEqualTo(first);
        call(GET, RECORDS + "/" + original, doctor).andExpect(jsonPath("$.status").value("SUPERSEDED"))
                .andExpect(jsonPath("$.number").value(first)).andExpect(jsonPath("$.birth.childName").value("Ann"));
        call(GET, RECORDS + "/" + correction, doctor).andExpect(jsonPath("$.correctsNumber").value(first));
    }

    @Test
    void aDeceasedPatientCannotBeBooked() throws Exception {
        String doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Rec","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)), "$.id");
        String walkIn = "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId);
        String id = draft(death(patientId));
        call(POST, "/api/v1/appointments/walk-in", admin, walkIn).andExpect(status().isCreated()); // a draft does not count
        register(id);
        call(POST, "/api/v1/appointments/walk-in", admin, walkIn).andExpect(jsonPath("$.code").value("PATIENT_DECEASED"));
        call(POST, "/api/v1/appointments", admin, "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"startAt\":\"%s\",\"type\":\"NEW\"}"
                .formatted(patientId, doctorId, Instant.now().plus(3, ChronoUnit.DAYS))).andExpect(jsonPath("$.code").value("PATIENT_DECEASED"));
        // One death per person.
        String again = draft(death(patientId));
        call(POST, RECORDS + "/%s/register".formatted(again), registrar).andExpect(jsonPath("$.code").value("DEATH_ALREADY_REGISTERED"));
    }

    @Test
    void entriesAreCheckedAndLimitedToTheFacilityAndThoseWhoMaySeeThem() throws Exception {
        String future = LocalDateTime.now(ZoneId.of("Asia/Kolkata")).plusDays(2).truncatedTo(ChronoUnit.MINUTES).toString();
        call(POST, RECORDS, doctor, birth("Anu", future)).andExpect(jsonPath("$.code").value("FUTURE_DATE"));
        call(POST, RECORDS, doctor, "{\"facilityId\":\"%s\",\"kind\":\"BIRTH\"}".formatted(facility))
                .andExpect(jsonPath("$.code").value("DETAILS_REQUIRED"));
        String id = draft(death(patientId));
        call(GET, RECORDS + "?facilityId=" + facility, bearer(user("NURSE"))).andExpect(status().isForbidden());
        String elsewhere = bearer(userAt(facility(), "MEDICAL_RECORDS"));
        call(GET, RECORDS + "/" + id, elsewhere).andExpect(status().isForbidden());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, RECORDS + "?facilityId=" + facility, registrar).andExpect(jsonPath("$[0].withheld").value(true))
                .andExpect(jsonPath("$[0].death").doesNotExist());
        call(GET, RECORDS + "/" + id, registrar).andExpect(status().isForbidden());
    }
}
