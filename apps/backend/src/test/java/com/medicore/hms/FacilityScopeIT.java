package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** A role granted at one facility gives nothing at another; a hospital-wide grant works everywhere. */
class FacilityScopeIT extends IntegrationTest {

    private UUID here, there;
    private String global, patientId, doctorThere, appointmentThere, encounterThere, billThere, storeHere, storeThere, departmentThere;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String store(UUID facility) throws Exception {
        return read(call(POST, "/api/v1/inventory/stores", global,
                "{\"facilityId\":\"%s\",\"code\":\"S-%s\",\"name\":\"Store\",\"type\":\"PHARMACY\"}".formatted(facility, code()))
                .andExpect(status().isCreated()), "$.id");
    }

    private static void forbidden(ResultActions result) throws Exception {
        result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    private UUID userId(String username) {
        return jdbc.sql("select id from iam.user_account where username = ?").param(username).query(UUID.class).single();
    }

    @BeforeEach
    void setUp() throws Exception {
        here = facility();
        there = facility();
        global = bearer(user("SUPER_ADMIN"));
        doctorThere = read(call(POST, "/api/v1/staff", global, """
                {"employeeCode":"D%s","fullName":"Dr There","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), there)).andExpect(status().isCreated()), "$.id");
        patientId = read(call(POST, "/api/v1/patients", global,
                patientJson(there, "Scope" + code(), phone(), null)), "$.id");
        appointmentThere = read(call(POST, "/api/v1/appointments/walk-in", global,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorThere))
                .andExpect(status().isCreated()), "$.id");
        encounterThere = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointmentThere), global), "$.id");
        billThere = read(call(POST, "/api/v1/bills", global,
                "{\"patientId\":\"%s\",\"facilityId\":\"%s\"}".formatted(patientId, there)).andExpect(status().isCreated()), "$.id");
        storeHere = store(here);
        storeThere = store(there);
        departmentThere = read(call(POST, "/api/v1/org/facilities/%s/departments".formatted(there), global,
                "{\"code\":\"CARD\",\"name\":\"Cardiology\",\"type\":\"CLINICAL\"}"), "$.id");
    }

    @Test
    void schedulingAndQueuesStayInTheGrantedFacility() throws Exception {
        String reception = bearer(userAt(here, "RECEPTIONIST"));
        call(GET, "/api/v1/appointments?facilityId=" + here, reception).andExpect(status().isOk());
        forbidden(call(GET, "/api/v1/appointments?facilityId=" + there, reception));
        call(GET, "/api/v1/appointments?doctorId=" + doctorThere, reception).andExpect(jsonPath("$.length()").value(0));
        forbidden(call(GET, "/api/v1/doctors/%s/availability".formatted(doctorThere), reception));
        forbidden(call(GET, "/api/v1/doctors/%s/slots?date=%s".formatted(doctorThere, LocalDate.now().plusDays(1)), reception));
        call(GET, "/api/v1/doctors/%s/queue".formatted(doctorThere), reception).andExpect(jsonPath("$.length()").value(0));
        forbidden(call(POST, "/api/v1/appointments/walk-in", reception,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorThere)));
        forbidden(call(POST, "/api/v1/appointments/%s/cancel".formatted(appointmentThere), reception, "{\"reason\":\"not mine\"}"));
        String token = jdbc.sql("select id from sched.queue_token where appointment_id = ?::uuid").param(appointmentThere)
                .query(UUID.class).single().toString();
        forbidden(call(POST, "/api/v1/queue/%s/call".formatted(token), reception));
        forbidden(call(GET, "/api/v1/dashboard/opd?facilityId=" + there, reception));
        forbidden(call(POST, "/api/v1/patients", reception, patientJson(there, "Other" + code(), "9812345670", null)));
    }

    @Test
    void visitsAndBillsOfAnotherFacilityAreClosed() throws Exception {
        String doctor = bearer(userAt(here, "DOCTOR"));
        forbidden(call(GET, "/api/v1/encounters?facilityId=" + there, doctor));
        call(GET, "/api/v1/encounters?patientId=" + patientId, doctor).andExpect(jsonPath("$.length()").value(0));
        forbidden(call(GET, "/api/v1/encounters/" + encounterThere, doctor));
        forbidden(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointmentThere), doctor));
        forbidden(call(POST, "/api/v1/encounters/%s/vitals".formatted(encounterThere), doctor, "{\"pulseBpm\":80}"));

        String cashier = bearer(userAt(here, "CASHIER"));
        forbidden(call(GET, "/api/v1/bills?facilityId=" + there, cashier));
        call(GET, "/api/v1/bills?patientId=" + patientId, cashier).andExpect(jsonPath("$.length()").value(0));
        forbidden(call(GET, "/api/v1/bills/" + billThere, cashier));
        forbidden(call(POST, "/api/v1/bills/%s/finalize".formatted(billThere), cashier));
        forbidden(call(POST, "/api/v1/bills", cashier, "{\"patientId\":\"%s\",\"facilityId\":\"%s\"}".formatted(patientId, there)));
    }

    @Test
    void storesOfAnotherFacilityAreClosed() throws Exception {
        String manager = bearer(userAt(here, "STORE_MANAGER"));
        call(GET, "/api/v1/inventory/stores/%s/stock".formatted(storeHere), manager).andExpect(status().isOk());
        forbidden(call(GET, "/api/v1/inventory/stores?facilityId=" + there, manager));
        forbidden(call(GET, "/api/v1/inventory/stores/%s/stock".formatted(storeThere), manager));
        forbidden(call(GET, "/api/v1/inventory/stores/%s/ledger".formatted(storeThere), manager));
        forbidden(call(GET, "/api/v1/inventory/stores/%s/alerts".formatted(storeThere), manager));
        forbidden(call(GET, "/api/v1/inventory/purchase-orders?storeId=" + storeThere, manager));
        forbidden(call(GET, "/api/v1/inventory/grns?storeId=" + storeThere, manager));
        forbidden(call(GET, "/api/v1/pharmacy/stores/%s/controlled-register".formatted(storeThere), manager));
        forbidden(call(POST, "/api/v1/inventory/stores", manager,
                "{\"facilityId\":\"%s\",\"code\":\"S-%s\",\"name\":\"X\",\"type\":\"WARD\"}".formatted(there, code())));
        forbidden(call(POST, "/api/v1/inventory/transfers", manager,
                "{\"fromStoreId\":\"%s\",\"toStoreId\":\"%s\",\"lines\":[{\"itemId\":\"%s\",\"quantity\":1}]}"
                        .formatted(storeHere, storeThere, UUID.randomUUID())));
        forbidden(call(GET, "/api/v1/pharmacy/prescriptions?facilityId=" + there, bearer(userAt(here, "PHARMACIST"))));
    }

    @Test
    void structureAndStaffChangesNeedTheFacility() throws Exception {
        String admin = bearer(userAt(here, "HOSPITAL_ADMIN"));
        call(GET, "/api/v1/org/facilities", admin).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(here.toString()));
        forbidden(call(GET, "/api/v1/org/facilities/%s/departments".formatted(there), admin));
        forbidden(call(DELETE, "/api/v1/org/departments/" + departmentThere, admin));
        forbidden(call(GET, "/api/v1/org/facilities/%s/wards".formatted(there), admin));
        forbidden(call(POST, "/api/v1/org/facilities/%s/wards".formatted(there), admin,
                "{\"code\":\"W1\",\"name\":\"W\",\"type\":\"GENERAL\"}"));
        String staff = "{\"employeeCode\":\"%s\",\"fullName\":\"N\",\"staffType\":\"NURSE\",\"facilityId\":\"%s\",\"active\":true,\"version\":0}";
        forbidden(call(POST, "/api/v1/staff", admin, staff.formatted("N" + code(), there)));
        // Moving someone out of another facility into mine is a change to that facility too.
        forbidden(call(PUT, "/api/v1/staff/" + doctorThere, admin, staff.formatted("N" + code(), here)));
        call(GET, "/api/v1/staff", admin).andExpect(jsonPath("$[?(@.id == '%s')]".formatted(doctorThere)).isEmpty());
    }

    @Test
    void permissionsAreScopedPerFacilityNotPooled() throws Exception {
        String name = userAt(here, "RECEPTIONIST");
        grantAt(name, there, "NURSE");
        String both = bearer(name);
        call(GET, "/api/v1/appointments?facilityId=" + there, both).andExpect(status().isOk());
        forbidden(call(POST, "/api/v1/appointments/walk-in", both,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorThere)));
    }

    @Test
    void scopedAdministratorsCannotGrantBeyondTheirFacility() throws Exception {
        String admin = bearer(userAt(here, "HOSPITAL_ADMIN"));
        String create = "{\"username\":\"%s\",\"displayName\":\"X\",\"password\":\"Long-enough-pass-1\",\"roles\":[\"NURSE\"]%s}";
        forbidden(call(POST, "/api/v1/admin/users", admin, create.formatted("g" + code(), "")));
        forbidden(call(POST, "/api/v1/admin/users", admin, create.formatted("t" + code(), ",\"facilityId\":\"" + there + "\"")));
        call(POST, "/api/v1/admin/users", admin, create.formatted("h" + code(), ",\"facilityId\":\"" + here + "\""))
                .andExpect(status().isCreated());

        UUID elsewhere = userId(userAt(there, "NURSE"));
        forbidden(call(PUT, "/api/v1/admin/users/%s/roles".formatted(elsewhere), admin,
                "{\"roles\":[\"NURSE\"],\"facilityId\":\"%s\"}".formatted(here)));
        assertThat(jdbc.sql("select facility_id from access.user_role where user_id = ? and deleted_at is null")
                .param(elsewhere).query(UUID.class).list()).containsExactly(there);
        forbidden(call(GET, "/api/v1/audit-logs", bearer(userAt(here, "AUDITOR"))));
    }

    @Test
    void sharedMasterListsNeedAHospitalWideGrant() throws Exception {
        String item = "{\"code\":\"I-%s\",\"kind\":\"CONSUMABLE\",\"name\":\"Gauze\",\"unit\":\"PIECE\",\"gstRate\":12,"
                + "\"schedule\":\"NONE\",\"reorderLevel\":0,\"active\":true,\"version\":0}";
        String tariff = "{\"code\":\"T-%s\",\"name\":\"Dressing\",\"category\":\"PROCEDURE\",\"price\":10,\"gstRate\":0}";
        String supplier = "{\"name\":\"Acme %s\"}";
        String localStore = bearer(userAt(here, "STORE_MANAGER"));
        String localBilling = bearer(userAt(here, "BILLING_SUPERVISOR"));
        String id = read(call(POST, "/api/v1/inventory/items", bearer(user("STORE_MANAGER")), item.formatted(code()))
                .andExpect(status().isCreated()), "$.id");

        forbidden(call(POST, "/api/v1/inventory/items", localStore, item.formatted(code())));
        forbidden(call(PUT, "/api/v1/inventory/items/" + id, localStore, item.formatted(code())));
        forbidden(call(POST, "/api/v1/inventory/suppliers", localStore, supplier.formatted(code())));
        forbidden(call(POST, "/api/v1/tariffs", localBilling, tariff.formatted(code())));
        // Reading them stays open, and a facility's own stores are still its business.
        call(GET, "/api/v1/inventory/items", localStore).andExpect(status().isOk());
        call(POST, "/api/v1/inventory/stores", localStore,
                "{\"facilityId\":\"%s\",\"code\":\"S-%s\",\"name\":\"Own\",\"type\":\"WARD\"}".formatted(here, code()))
                .andExpect(status().isCreated());
        call(POST, "/api/v1/inventory/suppliers", bearer(user("STORE_MANAGER")), supplier.formatted(code()))
                .andExpect(status().isCreated());
        call(POST, "/api/v1/tariffs", bearer(user("BILLING_SUPERVISOR")), tariff.formatted(code())).andExpect(status().isCreated());
    }

    @Test
    void witnessMustHoldTheRoleWhereTheStockIs() throws Exception {
        String manager = bearer(user("STORE_MANAGER"));
        String item = read(call(POST, "/api/v1/inventory/items", manager, """
                {"code":"I-%s","kind":"DRUG","name":"Morphine","genericName":"Morphine","unit":"AMP","gstRate":12,"schedule":"NDPS",
                 "reorderLevel":0,"active":true}""".formatted(code())), "$.id");
        UUID batch = UUID.randomUUID();
        jdbc.sql("insert into inventory.batch (id, item_id, batch_no, expiry_date, mrp, purchase_price) values (?, ?::uuid, 'M1', ?, 20, 10)")
                .params(batch, item, LocalDate.now().plusYears(1)).update();
        jdbc.sql("insert into inventory.stock (store_id, batch_id, item_id, quantity) values (?::uuid, ?, ?::uuid, 5)")
                .params(storeHere, batch, item).update();
        String wastage = "{\"storeId\":\"%s\",\"batchId\":\"%s\",\"quantity\":1,\"reason\":\"DAMAGED\","
                + "\"witness\":{\"username\":\"%s\",\"password\":\"%s\"}}";
        String pharmacist = bearer(userAt(here, "PHARMACIST"));
        call(POST, "/api/v1/inventory/wastage", pharmacist, wastage.formatted(storeHere, batch, userAt(there, "PHARMACIST"), PASSWORD))
                .andExpect(jsonPath("$.code").value("WITNESS_INVALID"));
        call(POST, "/api/v1/inventory/wastage", pharmacist, wastage.formatted(storeHere, batch, userAt(here, "NURSE"), PASSWORD))
                .andExpect(status().isNoContent());
    }
}
