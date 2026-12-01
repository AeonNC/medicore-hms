package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BloodBankIT extends IntegrationTest {

    private static final String BASE = "/api/v1/blood-bank";

    private UUID facility;
    private String admin, tech, doctor, nurse, patientId, encounter;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private ResultActions donor(String sex, int age) throws Exception {
        return call(POST, BASE + "/donors", tech,
                "{\"facilityId\":\"%s\",\"name\":\"Donor %s\",\"sex\":\"%s\",\"dateOfBirth\":\"%s\",\"phone\":\"%s\"}"
                        .formatted(facility, code(), sex, LocalDate.now().minusYears(age), phone()));
    }

    private ResultActions donate(String donor, String component) throws Exception {
        return call(POST, BASE + "/donors/%s/donations".formatted(donor), tech,
                "{\"volumeMl\":450,\"components\":[\"%s\"]}".formatted(component));
    }

    private ResultActions screen(String donation, String abo, String rh, boolean hiv) throws Exception {
        return call(POST, BASE + "/donations/%s/screening".formatted(donation), tech,
                "{\"hivReactive\":%s,\"hbsagReactive\":false,\"hcvReactive\":false,\"syphilisReactive\":false,\"malariaReactive\":false,\"abo\":\"%s\",\"rh\":\"%s\"}"
                        .formatted(hiv, abo, rh));
    }

    /** A screened, available unit. */
    private String unit(String component, String abo, String rh) throws Exception {
        String donor = read(donor("MALE", 30).andExpect(status().isCreated()), "$.id");
        String donation = donate(donor, component).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        screen(JsonPath.read(donation, "$.id"), abo, rh, false).andExpect(status().isOk());
        return JsonPath.read(donation, "$.units[0].id");
    }

    private String request(String component) throws Exception {
        return read(call(POST, BASE + "/requests", doctor,
                "{\"encounterId\":\"%s\",\"component\":\"%s\",\"units\":2,\"urgency\":\"ROUTINE\",\"reason\":\"Anaemia\"}"
                        .formatted(encounter, component)).andExpect(status().isCreated()), "$.id");
    }

    private ResultActions crossmatch(String request, String unit, String abo, String rh, boolean compatible) throws Exception {
        return call(POST, BASE + "/requests/%s/crossmatch".formatted(request), tech,
                "{\"unitId\":\"%s\",\"patientAbo\":\"%s\",\"patientRh\":\"%s\",\"compatible\":%s}".formatted(unit, abo, rh, compatible));
    }

    private ResultActions issue(String request, String unit) throws Exception {
        return call(POST, BASE + "/requests/%s/issue".formatted(request), tech,
                "{\"unitId\":\"%s\",\"collectedBy\":\"Ward porter\"}".formatted(unit));
    }

    private String statusOf(String unit) {
        return jdbc.sql("select status from bloodbank.unit where id = ?::uuid").param(unit).query(String.class).single();
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        tech = bearer(user("BLOOD_BANK_TECH"));
        doctor = bearer(user("DOCTOR"));
        nurse = bearer(user("NURSE"));
        String doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Blood","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)).andExpect(status().isCreated()), "$.id");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Blood" + code(), phone(), null)), "$.id");
        String appointment = read(call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId)), "$.id");
        encounter = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointment), admin), "$.id");
    }

    @Test
    void donationScreeningCrossMatchIssueAndTransfusion() throws Exception {
        String unit = unit("PRBC", "O", "NEGATIVE");
        String request = request("PRBC");
        crossmatch(request, unit, "A", "POSITIVE", true).andExpect(status().isOk()).andExpect(jsonPath("$.patientGroup").value("A+"));
        assertThat(statusOf(unit)).isEqualTo("RESERVED");
        issue(request, unit).andExpect(status().isOk()).andExpect(jsonPath("$.units[0].status").value("ISSUED"));
        call(POST, BASE + "/units/%s/transfused".formatted(unit), nurse, "{\"note\":\"No reaction\"}").andExpect(status().isNoContent());
        assertThat(statusOf(unit)).isEqualTo("TRANSFUSED");
        call(GET, BASE + "/requests?encounterId=" + encounter, doctor).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void unscreenedAndReactiveBloodNeverReachesStock() throws Exception {
        String donor = read(donor("MALE", 30), "$.id");
        String donation = donate(donor, "PRBC").andReturn().getResponse().getContentAsString();
        String unit = JsonPath.read(donation, "$.units[0].id");
        String request = request("PRBC");
        crossmatch(request, unit, "O", "NEGATIVE", true).andExpect(jsonPath("$.code").value("UNIT_NOT_AVAILABLE"));
        issue(request, unit).andExpect(jsonPath("$.code").value("UNIT_NOT_AVAILABLE"));
        screen(JsonPath.read(donation, "$.id"), "O", "NEGATIVE", true).andExpect(status().isOk());
        assertThat(statusOf(unit)).isEqualTo("DISCARDED");
        issue(request, unit).andExpect(jsonPath("$.code").value("UNIT_NOT_AVAILABLE"));
        donate(donor, "PRBC").andExpect(jsonPath("$.code").value("DONOR_DEFERRED"));
        screen(JsonPath.read(donation, "$.id"), "O", "NEGATIVE", false).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void expiredIncompatibleOrUnmatchedUnitsAreRefused() throws Exception {
        String request = request("PRBC");
        String aPositive = unit("PRBC", "A", "POSITIVE");
        crossmatch(request, aPositive, "O", "POSITIVE", true).andExpect(jsonPath("$.code").value("INCOMPATIBLE_GROUP"));
        String oPositive = unit("PRBC", "O", "POSITIVE");
        crossmatch(request, oPositive, "O", "NEGATIVE", true).andExpect(jsonPath("$.code").value("INCOMPATIBLE_GROUP"));
        issue(request, oPositive).andExpect(jsonPath("$.code").value("CROSSMATCH_REQUIRED"));
        crossmatch(request, oPositive, "O", "POSITIVE", false).andExpect(status().isOk());
        issue(request, oPositive).andExpect(jsonPath("$.code").value("CROSSMATCH_REQUIRED"));
        // The patient was just grouped O+: a different group now means somebody has the wrong sample.
        crossmatch(request, aPositive, "A", "POSITIVE", true).andExpect(jsonPath("$.code").value("GROUP_MISMATCH"));
        String expired = unit("PRBC", "O", "POSITIVE");
        crossmatch(request, expired, "O", "POSITIVE", true).andExpect(status().isOk());
        jdbc.sql("update bloodbank.unit set expires_at = now() - interval '1 hour' where id = ?::uuid").param(expired).update();
        issue(request, expired).andExpect(jsonPath("$.code").value("UNIT_EXPIRED"));
        issue(request, unit("FFP", "AB", "POSITIVE")).andExpect(jsonPath("$.code").value("WRONG_COMPONENT"));
        String stale = unit("PRBC", "O", "POSITIVE");
        crossmatch(request, stale, "O", "POSITIVE", true);
        jdbc.sql("update bloodbank.crossmatch set tested_at = now() - interval '73 hours' where unit_id = ?::uuid").param(stale).update();
        issue(request, stale).andExpect(jsonPath("$.code").value("CROSSMATCH_REQUIRED"));
    }

    @Test
    void plasmaFollowsPlasmaCompatibility() throws Exception {
        String request = request("FFP");
        crossmatch(request, unit("FFP", "O", "POSITIVE"), "A", "POSITIVE", true).andExpect(jsonPath("$.code").value("INCOMPATIBLE_GROUP"));
        crossmatch(request, unit("FFP", "AB", "POSITIVE"), "A", "POSITIVE", true).andExpect(status().isOk());
    }

    @Test
    void ofSimultaneousIssuesOfOneUnitOnlyOneSucceeds() throws Exception {
        String unit = unit("PRBC", "O", "NEGATIVE");
        String request = request("PRBC");
        crossmatch(request, unit, "A", "POSITIVE", true);
        List<Integer> statuses = Stream.generate(() -> CompletableFuture.supplyAsync(() -> {
            try {
                return issue(request, unit).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        })).limit(5).toList().stream().map(CompletableFuture::join).toList();
        assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(4);
    }

    @Test
    void aReturnedUnitGoesBackOnlyIfQuickAndSealed() throws Exception {
        String request = request("PRBC");
        String quick = unit("PRBC", "O", "NEGATIVE");
        String late = unit("PRBC", "O", "NEGATIVE");
        for (String u : List.of(quick, late)) {
            crossmatch(request, u, "O", "NEGATIVE", true);
            issue(request, u);
        }
        String body = "{\"sealIntact\":true,\"reason\":\"Not needed\"}";
        call(POST, BASE + "/units/%s/return".formatted(quick), tech, body).andExpect(status().isNoContent());
        assertThat(statusOf(quick)).isEqualTo("AVAILABLE");
        jdbc.sql("update bloodbank.issue set issued_at = now() - interval '31 minutes' where unit_id = ?::uuid").param(late).update();
        call(POST, BASE + "/units/%s/return".formatted(late), tech, body).andExpect(status().isNoContent());
        assertThat(statusOf(late)).isEqualTo("DISCARDED");
    }

    @Test
    void donorEligibilityRolesAndFacilityApply() throws Exception {
        donor("MALE", 17).andExpect(jsonPath("$.code").value("DONOR_AGE"));
        donor("MALE", 66).andExpect(jsonPath("$.code").value("DONOR_AGE"));
        String donor = read(donor("FEMALE", 30), "$.id");
        donate(donor, "PRBC").andExpect(status().isCreated());
        donate(donor, "PRBC").andExpect(jsonPath("$.code").value("DONOR_DEFERRED"));
        call(GET, BASE + "/donors?facilityId=" + facility, doctor).andExpect(status().isForbidden()); // screening history
        call(GET, BASE + "/units?facilityId=" + facility, nurse).andExpect(status().isOk());
        String there = bearer(userAt(facility(), "BLOOD_BANK_TECH"));
        call(GET, BASE + "/units?facilityId=" + facility, there).andExpect(status().isForbidden());
        call(POST, BASE + "/donors/%s/donations".formatted(donor), there, "{\"volumeMl\":450,\"components\":[\"PRBC\"]}")
                .andExpect(status().isForbidden());
        String request = request("PRBC");
        call(POST, BASE + "/requests/%s/crossmatch".formatted(request), doctor,
                "{\"unitId\":\"%s\",\"patientAbo\":\"O\",\"patientRh\":\"NEGATIVE\",\"compatible\":true}".formatted(UUID.randomUUID()))
                .andExpect(status().isForbidden());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, BASE + "/requests/" + request, nurse).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
    }
}
