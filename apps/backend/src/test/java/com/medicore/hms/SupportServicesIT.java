package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Stage 11: housekeeping, diet and ambulance. */
class SupportServicesIT extends IntegrationTest {

    private UUID facility;
    private String admin, doctor, nurse, doctorId, patientId, ward, bed, admission;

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
                {"employeeCode":"D%s","fullName":"Dr Diet","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)), "$.id");
        ward = read(call(POST, "/api/v1/org/facilities/%s/wards".formatted(facility), admin,
                "{\"code\":\"W%s\",\"name\":\"Ward\",\"type\":\"GENERAL\"}".formatted(code())), "$.id");
        bed = bed("B1");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Diet" + code(), phone(), null)), "$.id");
        admission = read(call(POST, "/api/v1/inpatient/admissions", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"bedId\":\"%s\",\"reason\":\"Fever\"}".formatted(patientId, doctorId, bed))
                .andExpect(status().isCreated()), "$.id");
    }

    private String bed(String name) throws Exception {
        return read(call(POST, "/api/v1/org/wards/%s/beds".formatted(ward), admin, "{\"code\":\"%s\"}".formatted(name)), "$.id");
    }

    private String bedStatus(String id) {
        return jdbc.sql("select status from org.bed where id = ?::uuid").param(id).query(String.class).single();
    }

    private String tasks() {
        return "/api/v1/housekeeping/tasks?facilityId=" + facility;
    }

    // ---- housekeeping ------------------------------------------------------------------------------

    @Test
    void aVacatedBedRaisesATaskAndFinishingItFreesTheBed() throws Exception {
        String second = bed("B2");
        call(POST, "/api/v1/inpatient/admissions/%s/transfer".formatted(admission), admin,
                "{\"bedId\":\"%s\",\"reason\":\"Closer to the desk\"}".formatted(second)).andExpect(status().isOk());
        String task = read(call(GET, tasks(), nurse).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].bedCode").value("B1")).andExpect(jsonPath("$[0].status").value("OPEN")), "$[0].id");

        String cleaner = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"S%s","fullName":"Clean Person","staffType":"SUPPORT","facilityId":"%s","active":true}"""
                .formatted(code(), facility)), "$.id");
        String supervisor = bearer(userAt(facility, "HOUSEKEEPING_SUPERVISOR"));
        call(POST, "/api/v1/housekeeping/tasks/%s/assign".formatted(task), supervisor, "{\"staffId\":\"%s\"}".formatted(cleaner))
                .andExpect(jsonPath("$.status").value("ASSIGNED")).andExpect(jsonPath("$.assignedTo").value("Clean Person"));
        call(POST, "/api/v1/housekeeping/tasks/%s/done".formatted(task), supervisor).andExpect(jsonPath("$.status").value("DONE"));
        assertThat(bedStatus(bed)).isEqualTo("AVAILABLE");
        call(POST, "/api/v1/housekeeping/tasks/%s/done".formatted(task), supervisor).andExpect(jsonPath("$.code").value("TASK_CLOSED"));
        call(GET, tasks(), bearer(userAt(facility(), "HOUSEKEEPING_SUPERVISOR"))).andExpect(status().isForbidden());
        call(GET, tasks(), bearer(user("CASHIER"))).andExpect(status().isForbidden());
    }

    @Test
    void freeingABedFromTheBoardClosesItsTask() throws Exception {
        call(POST, "/api/v1/inpatient/admissions/%s/cancel".formatted(admission), admin, "{\"reason\":\"Wrong person\"}")
                .andExpect(status().isOk());
        long version = jdbc.sql("select version from org.bed where id = ?::uuid").param(bed).query(Long.class).single();
        call(POST, "/api/v1/org/beds/%s/status".formatted(bed), nurse, "{\"status\":\"AVAILABLE\",\"version\":%d}".formatted(version))
                .andExpect(status().isOk());
        call(GET, tasks(), nurse).andExpect(jsonPath("$[0].status").value("CLOSED"));
    }

    // ---- diet --------------------------------------------------------------------------------------

    private String diet(String type) {
        return "{\"admissionId\":\"%s\",\"dietType\":\"%s\",\"instructions\":\"No sugar\"}".formatted(admission, type);
    }

    private String wardList() {
        return "/api/v1/diet/ward-list?facilityId=" + facility;
    }

    @Test
    void aDietOrderAppearsOnTheWardListAndEachMealIsDeliveredOnce() throws Exception {
        call(POST, "/api/v1/patients/%s/allergies".formatted(patientId), doctor,
                "{\"substance\":\"Peanut\",\"category\":\"FOOD\",\"severity\":\"SEVERE\"}").andExpect(status().isCreated());
        call(GET, wardList(), nurse).andExpect(jsonPath("$[0].orderId").doesNotExist());
        call(POST, "/api/v1/diet/orders", nurse, diet("NORMAL")).andExpect(status().isForbidden());
        call(POST, "/api/v1/diet/orders", doctor, diet("NORMAL")).andExpect(status().isCreated());
        String dietitian = bearer(userAt(facility, "DIETITIAN"));
        String order = read(call(POST, "/api/v1/diet/orders", dietitian, diet("DIABETIC")).andExpect(status().isCreated()), "$.orderId");
        call(GET, wardList(), nurse).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].dietType").value("DIABETIC"))
                .andExpect(jsonPath("$[0].foodAllergies[0]").value("Peanut"));

        String meals = "/api/v1/diet/orders/%s/meals".formatted(order);
        call(POST, meals, nurse, "{\"meal\":\"LUNCH\"}").andExpect(status().isOk()).andExpect(jsonPath("$.delivered[0]").value("LUNCH"));
        call(POST, meals, nurse, "{\"meal\":\"LUNCH\"}").andExpect(jsonPath("$.code").value("ALREADY_DELIVERED"));

        // A replaced order cannot be served, and what was already delivered today still shows.
        String nil = read(call(POST, "/api/v1/diet/orders", doctor, diet("NIL_BY_MOUTH")), "$.orderId");
        call(POST, meals, nurse, "{\"meal\":\"DINNER\"}").andExpect(jsonPath("$.code").value("ORDER_ENDED"));
        call(POST, "/api/v1/diet/orders/%s/meals".formatted(nil), nurse, "{\"meal\":\"DINNER\"}")
                .andExpect(jsonPath("$.code").value("NIL_BY_MOUTH"));
        call(GET, wardList(), nurse).andExpect(jsonPath("$[0].delivered[0]").value("LUNCH"));
        call(GET, wardList(), bearer(userAt(facility(), "NURSE"))).andExpect(status().isForbidden());
    }

    @Test
    void aRestrictedRecordKeepsItsInstructionsOffTheList() throws Exception {
        call(POST, "/api/v1/diet/orders", doctor, diet("RENAL")).andExpect(status().isCreated());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, wardList(), nurse).andExpect(jsonPath("$[0].dietType").value("RENAL"))
                .andExpect(jsonPath("$[0].instructions").doesNotExist()).andExpect(jsonPath("$[0].withheld").value(true));
        call(POST, "/api/v1/diet/orders", doctor, diet("SOFT")).andExpect(status().isForbidden());
    }

    // ---- ambulance ---------------------------------------------------------------------------------

    private String vehicle(String coordinator) throws Exception {
        return read(call(POST, "/api/v1/ambulance/vehicles", coordinator,
                "{\"facilityId\":\"%s\",\"registration\":\"KA%s\",\"type\":\"BASIC\"}".formatted(facility, code()))
                .andExpect(status().isCreated()), "$.id");
    }

    private String trip(String coordinator, String phone) throws Exception {
        return read(call(POST, "/api/v1/ambulance/trips", coordinator, """
                {"facilityId":"%s","callerName":"Caller","callerPhone":"%s","pickup":"12 Lake Road","destination":"Main campus",
                 "priority":"EMERGENCY"}""".formatted(facility, phone)).andExpect(status().isCreated()), "$.id");
    }

    @Test
    void oneVehicleCannotHoldTwoActiveTrips() throws Exception {
        String coordinator = bearer(userAt(facility, "AMBULANCE_COORDINATOR"));
        String vehicle = vehicle(coordinator), first = trip(coordinator, "9876543210"), second = trip(coordinator, "9876543211");
        String assign = "{\"vehicleId\":\"%s\",\"driverName\":\"Ravi\"}".formatted(vehicle);
        String status = "/api/v1/ambulance/trips/%s/status";
        call(POST, status.formatted(first), coordinator, "{\"status\":\"EN_ROUTE\"}").andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(POST, "/api/v1/ambulance/trips/%s/assign".formatted(first), coordinator, assign)
                .andExpect(jsonPath("$.status").value("ASSIGNED"));
        call(POST, "/api/v1/ambulance/trips/%s/assign".formatted(second), coordinator, assign)
                .andExpect(jsonPath("$.code").value("VEHICLE_BUSY"));
        for (String next : new String[]{"EN_ROUTE", "ARRIVED", "COMPLETED"}) {
            call(POST, status.formatted(first), coordinator, "{\"status\":\"%s\"}".formatted(next)).andExpect(jsonPath("$.status").value(next));
        }
        call(POST, "/api/v1/ambulance/trips/%s/assign".formatted(second), coordinator, assign).andExpect(status().isOk());
        call(POST, "/api/v1/ambulance/trips/%s/cancel".formatted(second), coordinator, "{\"reason\":\"Went by car\"}")
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        call(POST, "/api/v1/ambulance/trips/%s/cancel".formatted(first), coordinator, "{\"reason\":\"x\"}")
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));

        // Stored encrypted, shown to those who run the service.
        assertThat(jdbc.sql("select caller_phone_enc || pickup_enc from ambulance.trip where id = ?::uuid").param(first)
                .query(String.class).single()).doesNotContain("9876543210").doesNotContain("Lake Road");
        call(GET, "/api/v1/ambulance/trips?facilityId=" + facility, coordinator).andExpect(jsonPath("$[0].pickup").value("12 Lake Road"));
        call(GET, "/api/v1/ambulance/trips?facilityId=" + facility, nurse).andExpect(status().isForbidden());
        call(GET, "/api/v1/ambulance/trips?facilityId=" + facility, bearer(userAt(facility(), "AMBULANCE_COORDINATOR")))
                .andExpect(status().isForbidden());
    }
}
