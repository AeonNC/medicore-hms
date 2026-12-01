package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = "medicore.access.restrict-doctors=true")
class DoctorAccessIT extends IntegrationTest {

    private UUID facility, medicine, surgery;
    private String admin, treating, colleague, outsider, unlinked, patientId, treatingStaff;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private UUID department(String name) throws Exception {
        return UUID.fromString(read(call(POST, "/api/v1/org/facilities/%s/departments".formatted(facility), admin,
                "{\"code\":\"%s\",\"name\":\"%s\",\"type\":\"CLINICAL\"}".formatted(name, name)), "$.id"));
    }

    /** A doctor login linked to a staff profile in the department. Returns {bearer, staffId}. */
    private String[] doctorIn(UUID department) throws Exception {
        String login = user("DOCTOR");
        String staff = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr %s","staffType":"DOCTOR","facilityId":"%s","departmentId":"%s","active":true}"""
                .formatted(code(), code(), facility, department)).andExpect(status().isCreated()), "$.id");
        jdbc.sql("update hr.staff set user_id = (select id from iam.user_account where username = ?) where id = ?::uuid")
                .params(login, staff).update();
        return new String[]{bearer(login), staff};
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        medicine = department("MED");
        surgery = department("SUR");
        String[] first = doctorIn(medicine);
        treating = first[0];
        treatingStaff = first[1];
        colleague = doctorIn(medicine)[0];
        outsider = doctorIn(surgery)[0];
        unlinked = bearer(user("DOCTOR"));
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Care" + code(), phone(), null)), "$.id");
        call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, treatingStaff))
                .andExpect(status().isCreated());
    }

    @Test
    void aDoctorOpensOnlyTheirDepartmentsPatientsUnlessTheyBreakTheGlass() throws Exception {
        String path = "/api/v1/patients/" + patientId;
        call(GET, path, treating).andExpect(status().isOk());
        call(GET, path, colleague).andExpect(status().isOk());
        call(GET, path, outsider).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, path, unlinked).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, path, bearer(user("NURSE"))).andExpect(status().isOk()); // the limit is for doctors
        call(GET, path, admin).andExpect(status().isOk());
        call(POST, path + "/break-glass", outsider, "{\"reasonCode\":\"EMERGENCY_CARE\",\"reason\":\"Seen on the ward\"}")
                .andExpect(status().isNoContent());
        call(GET, path, outsider).andExpect(status().isOk());
    }

    @Test
    void aReferralOpensTheRecordToThatDepartment() throws Exception {
        String encounter = read(call(GET, "/api/v1/encounters?patientId=" + patientId, treating), "$[0].id");
        call(POST, "/api/v1/encounters/%s/referrals".formatted(encounter), treating,
                "{\"toDepartmentId\":\"%s\",\"urgency\":\"ROUTINE\",\"reason\":\"Opinion\"}".formatted(surgery)).andExpect(status().isCreated());
        call(GET, "/api/v1/patients/" + patientId, outsider).andExpect(status().isOk());
    }
}
