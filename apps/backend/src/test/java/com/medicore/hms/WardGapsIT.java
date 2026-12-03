package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WardGapsIT extends IntegrationTest {

    private static final String BASE = "/api/v1/inpatient/admissions";

    private UUID facility;
    private String admin, doctor, nurse, doctorId, patientId, bed, admission, encounter;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String prescribe(String drug, String frequency) throws Exception {
        String visit = call(POST, "/api/v1/encounters/%s/prescriptions".formatted(encounter), doctor,
                "{\"items\":[{\"drugName\":\"%s\",\"form\":\"TABLET\",\"route\":\"ORAL\",\"dose\":\"1 tab\",\"frequency\":\"%s\",\"durationDays\":10}]}"
                        .formatted(drug, frequency)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(visit, "$.prescriptions[?(@.items[0].drugName == '%s')].id".formatted(drug));
        return ids.getLast();
    }

    private String dose(String prescription, String extra) {
        return "{\"prescriptionId\":\"%s\",\"line\":0,\"status\":\"GIVEN\"%s}".formatted(prescription, extra);
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        nurse = bearer(user("NURSE"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Ward","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)), "$.id");
        String ward = read(call(POST, "/api/v1/org/facilities/%s/wards".formatted(facility), admin,
                "{\"code\":\"W%s\",\"name\":\"Ward\",\"type\":\"GENERAL\"}".formatted(code())), "$.id");
        bed = read(call(POST, "/api/v1/org/wards/%s/beds".formatted(ward), admin, "{\"code\":\"B1\"}"), "$.id");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Ward" + code(), phone(), null)), "$.id");
        admission = read(call(POST, BASE, admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"bedId\":\"%s\",\"reason\":\"Fever\"}".formatted(patientId, doctorId, bed))
                .andExpect(status().isCreated()), "$.id");
        encounter = read(call(GET, BASE + "/" + admission, doctor), "$.encounterId");
    }

    @Test
    void anAdmissionMadeByMistakeCanBeCancelled() throws Exception {
        String cancel = BASE + "/%s/cancel".formatted(admission);
        call(POST, cancel, bearer(user("CASHIER")), "{\"reason\":\"x\"}").andExpect(status().isForbidden());
        call(POST, cancel, admin, "{\"reason\":\"Wrong patient\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        call(GET, BASE + "?facilityId=" + facility, nurse).andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.sql("select status from org.bed where id = ?::uuid").param(bed).query(String.class).single()).isEqualTo("CLEANING");
        call(GET, "/api/v1/encounters/" + encounter, doctor).andExpect(jsonPath("$.status").value("CANCELLED"));
        call(POST, cancel, admin, "{\"reason\":\"again\"}").andExpect(jsonPath("$.code").value("NOT_ADMITTED"));
    }

    @Test
    void anAdmissionWithCareRecordedCannotBeCancelled() throws Exception {
        call(POST, "/api/v1/encounters/%s/vitals".formatted(encounter), nurse, "{\"pulseBpm\":90}").andExpect(status().isCreated());
        call(POST, BASE + "/%s/cancel".formatted(admission), admin, "{\"reason\":\"x\"}").andExpect(jsonPath("$.code").value("CARE_RECORDED"));
    }

    @Test
    void missedDosesAreListedUntilSomethingIsRecorded() throws Exception {
        String rx = prescribe("Paracetamol", "TDS");
        String list = BASE + "/overdue-doses?facilityId=" + facility;
        jdbc.sql("update clinical.prescription set created_at = now() - interval '3 days' where id = ?::uuid").param(rx).update();
        call(GET, list, nurse).andExpect(jsonPath("$[0].drugName").value("Paracetamol")).andExpect(jsonPath("$[0].missed").value(3));
        call(POST, BASE + "/%s/mar".formatted(admission), nurse, dose(rx, "")).andExpect(status().isCreated());
        call(GET, list, nurse).andExpect(jsonPath("$[0].missed").value(2));
        call(GET, list, bearer(userAt(facility(), "NURSE"))).andExpect(status().isForbidden());
    }

    @Test
    void givingAControlledDrugNeedsAWitness() throws Exception {
        String generic = "morphix" + code().toLowerCase();
        call(POST, "/api/v1/inventory/items", bearer(user("STORE_MANAGER")), """
                {"code":"I-%s","kind":"DRUG","name":"%s 10","genericName":"%s","form":"INJECTION","unit":"AMP","gstRate":12,"schedule":"NDPS",
                 "reorderLevel":0,"active":true}""".formatted(code(), generic, generic)).andExpect(status().isCreated());
        String rx = prescribe(generic, "OD");
        String mar = BASE + "/%s/mar".formatted(admission);
        call(POST, mar, nurse, dose(rx, "")).andExpect(jsonPath("$.code").value("WITNESS_REQUIRED"));
        String me = user("NURSE");
        String witness = ",\"witness\":{\"username\":\"%s\",\"password\":\"%s\"}";
        call(POST, mar, bearer(me), dose(rx, witness.formatted(me, PASSWORD))).andExpect(jsonPath("$.code").value("WITNESS_INVALID"));
        call(POST, mar, nurse, dose(rx, witness.formatted(user("NURSE"), PASSWORD))).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].records[0].witnessName").value("Test user"));
    }

    @Test
    void aControlledDoseGivenOnTheWardLeavesTheWardStock() throws Exception {
        String generic = "fentanix" + code().toLowerCase();
        String manager = bearer(user("STORE_MANAGER"));
        String item = read(call(POST, "/api/v1/inventory/items", manager, """
                {"code":"I-%s","kind":"DRUG","name":"%s 50","genericName":"%s","form":"INJECTION","unit":"AMP","gstRate":12,"schedule":"NDPS",
                 "reorderLevel":0,"active":true}""".formatted(code(), generic, generic)).andExpect(status().isCreated()), "$.id");
        String store = read(call(POST, "/api/v1/inventory/stores", manager,
                "{\"facilityId\":\"%s\",\"code\":\"WS-%s\",\"name\":\"Ward store\",\"type\":\"WARD\"}".formatted(facility, code())), "$.id");
        String supplier = read(call(POST, "/api/v1/inventory/suppliers", manager, "{\"name\":\"Demo Distributors\"}"), "$.id");
        call(POST, "/api/v1/inventory/grns", manager, """
                {"supplierId":"%s","storeId":"%s","invoiceNumber":"INV-W","lines":[{"itemId":"%s","batchNo":"WB-1","expiryDate":"%s",
                 "quantity":2,"purchasePrice":1.50,"mrp":2.24}]}""".formatted(supplier, store, item, java.time.LocalDate.now().plusYears(1)))
                .andExpect(status().isCreated());
        String rx = prescribe(generic, "TDS");
        String mar = BASE + "/%s/mar".formatted(admission);
        String witness = ",\"witness\":{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user("NURSE"), PASSWORD);
        String left = "select coalesce(sum(quantity), 0) from inventory.stock where store_id = ?::uuid and item_id = ?::uuid";
        call(POST, mar, nurse, dose(rx, witness)).andExpect(status().isCreated());
        assertThat(jdbc.sql(left).params(store, item).query(Integer.class).single()).isEqualTo(1);
        call(POST, mar, nurse, dose(rx, witness)).andExpect(status().isCreated());
        assertThat(jdbc.sql(left).params(store, item).query(Integer.class).single()).isZero();
        // The ward has none left, and a ward that keeps stock cannot chart a dose it does not have.
        call(POST, mar, nurse, dose(rx, witness)).andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
    }

    @Test
    void nursingNotesAndFluidsAreKeptAndTotalled() throws Exception {
        String nursing = BASE + "/%s/nursing".formatted(admission);
        call(POST, nursing + "/notes", nurse, "{\"text\":\"Comfortable overnight\"}").andExpect(status().isCreated());
        call(POST, nursing + "/fluids", nurse, "{\"direction\":\"IN\",\"kind\":\"Oral\",\"volumeMl\":250}").andExpect(status().isCreated());
        call(POST, nursing + "/fluids", nurse, "{\"direction\":\"OUT\",\"kind\":\"Urine\",\"volumeMl\":100}");
        String body = call(POST, nursing + "/fluids", nurse, "{\"direction\":\"IN\",\"kind\":\"IV\",\"volumeMl\":5000}")
                .andReturn().getResponse().getContentAsString();
        List<String> wrong = JsonPath.read(body, "$.fluids[?(@.volumeMl == 5000)].id");
        call(POST, nursing + "/fluids/%s/error".formatted(wrong.getFirst()), nurse, "{\"reason\":\"Typed 500 as 5000\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.intakeToday").value(250)).andExpect(jsonPath("$.outputToday").value(100))
                .andExpect(jsonPath("$.notes[0].text").value("Comfortable overnight"));
        call(POST, nursing + "/notes", bearer(user("RECEPTIONIST")), "{\"text\":\"x\"}").andExpect(status().isForbidden());
        call(POST, BASE + "/%s/cancel".formatted(admission), admin, "{\"reason\":\"x\"}").andExpect(jsonPath("$.code").value("CARE_RECORDED"));
    }
}
