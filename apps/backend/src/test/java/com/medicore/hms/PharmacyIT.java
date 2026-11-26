package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Purchasing → stock → FEFO → dispensing → billing → returns, plus the controlled-drug rules. */
class PharmacyIT extends IntegrationTest {

    private UUID facility;
    private String manager, pharmacist, central, pharmacy, supplier, paracetamol, amoxicillin, morphine;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String item(String name, String generic, String form, String unit, String schedule) throws Exception {
        return read(call(POST, "/api/v1/inventory/items", manager, """
                {"code":"I-%s","kind":"DRUG","name":"%s","genericName":"%s","form":"%s","strength":"500 mg","unit":"%s",
                 "gstRate":12,"schedule":"%s","reorderLevel":50,"active":true}""".formatted(code(), name, generic, form, unit, schedule))
                .andExpect(status().isCreated()), "$.id");
    }

    private String store(String type) throws Exception {
        return read(call(POST, "/api/v1/inventory/stores", manager,
                "{\"facilityId\":\"%s\",\"code\":\"S-%s\",\"name\":\"%s store\",\"type\":\"%s\"}".formatted(facility, code(), type, type)), "$.id");
    }

    private void grn(String store, String item, String batch, LocalDate expiry, int qty) throws Exception {
        call(POST, "/api/v1/inventory/grns", manager, """
                {"supplierId":"%s","storeId":"%s","invoiceNumber":"INV-1","lines":[{"itemId":"%s","batchNo":"%s","expiryDate":"%s",
                 "quantity":%d,"purchasePrice":1.50,"mrp":2.24}]}""".formatted(supplier, store, item, batch, expiry, qty))
                .andExpect(status().isCreated());
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        manager = bearer(user("STORE_MANAGER"));
        pharmacist = bearer(user("PHARMACIST"));
        central = store("CENTRAL");
        pharmacy = store("PHARMACY");
        supplier = read(call(POST, "/api/v1/inventory/suppliers", manager, "{\"name\":\"Demo Distributors\",\"gstin\":\"29ABCDE1234F1Z5\"}"), "$.id");
        paracetamol = item("Calpol 500", "Paracetamol", "TABLET", "TAB", "NONE");
        amoxicillin = item("Mox 500", "Amoxicillin", "CAPSULE", "CAP", "H");
        morphine = item("Morphine 10 mg/ml", "Morphine", "INJECTION", "AMP", "NDPS");
    }

    @Test
    void purchaseOrderReceiptFefoAndNoNegativeStock() throws Exception {
        String po = read(call(POST, "/api/v1/inventory/purchase-orders", manager, """
                {"supplierId":"%s","storeId":"%s","lines":[{"itemId":"%s","quantity":100,"unitPrice":1.50}]}"""
                .formatted(supplier, central, paracetamol)), "$.id");
        call(POST, "/api/v1/inventory/purchase-orders/%s/order".formatted(po), manager)
                .andExpect(jsonPath("$.poNumber").value(org.hamcrest.Matchers.matchesPattern("PO/\\d{4}-\\d{2}/\\d{6}")));
        String receipt = """
                {"purchaseOrderId":"%s","supplierId":"%s","storeId":"%s","invoiceNumber":"SUP-77","lines":[{"itemId":"%s","batchNo":"B-LATE",
                 "expiryDate":"%s","quantity":%d,"purchasePrice":1.50,"mrp":2.24}]}""";
        call(POST, "/api/v1/inventory/grns", manager, receipt.formatted(po, supplier, central, paracetamol, LocalDate.now().plusYears(2), 150))
                .andExpect(jsonPath("$.code").value("OVER_RECEIPT"));
        call(POST, "/api/v1/inventory/grns", manager, receipt.formatted(po, supplier, central, paracetamol, LocalDate.now().plusYears(2), 100))
                .andExpect(status().isCreated());
        grn(central, paracetamol, "B-EARLY", LocalDate.now().plusMonths(2), 30);
        // An expired batch still on the shelf must never be issued.
        String expired = UUID.randomUUID().toString();
        jdbc.sql("insert into inventory.batch (id, item_id, batch_no, expiry_date, mrp, purchase_price) values (?::uuid, ?::uuid, 'B-OLD', ?, 2.24, 1.5)")
                .params(expired, paracetamol, LocalDate.now().minusDays(1)).update();
        jdbc.sql("insert into inventory.stock (store_id, batch_id, item_id, quantity) values (?::uuid, ?::uuid, ?::uuid, 40)")
                .params(central, expired, paracetamol).update();

        call(POST, "/api/v1/inventory/transfers", manager, """
                {"fromStoreId":"%s","toStoreId":"%s","lines":[{"itemId":"%s","quantity":50}]}""".formatted(central, pharmacy, paracetamol))
                .andExpect(jsonPath("$[0].batchNo").value("B-EARLY")).andExpect(jsonPath("$[0].quantity").value(30))
                .andExpect(jsonPath("$[1].batchNo").value("B-LATE")).andExpect(jsonPath("$[1].quantity").value(20));
        call(POST, "/api/v1/inventory/transfers", manager, """
                {"fromStoreId":"%s","toStoreId":"%s","lines":[{"itemId":"%s","quantity":81}]}""".formatted(central, pharmacy, paracetamol))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK")).andExpect(jsonPath("$.available").value(80));
        call(GET, "/api/v1/inventory/stores/%s/alerts".formatted(central), manager)
                .andExpect(jsonPath("$[?(@.kind == 'EXPIRED')].batchNo").value("B-OLD"));
        assertThatThrownBy(() -> jdbc.sql("update inventory.stock_ledger set quantity = 1").update()).rootCause().hasMessageContaining("append-only");
    }

    @Test
    void concurrentIssuesOfTheLastUnitsHaveOneWinner() throws Exception {
        grn(central, paracetamol, "B-ONE", LocalDate.now().plusYears(1), 5);
        String transfer = "{\"fromStoreId\":\"%s\",\"toStoreId\":\"%s\",\"lines\":[{\"itemId\":\"%s\",\"quantity\":5}]}".formatted(central, pharmacy, paracetamol);
        Callable<Integer> attempt = () -> call(POST, "/api/v1/inventory/transfers", manager, transfer).andReturn().getResponse().getStatus();
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Integer> results = pool.invokeAll(Collections.nCopies(6, attempt)).stream().map(f -> {
                try { return f.get(); } catch (Exception e) { throw new IllegalStateException(e); }
            }).toList();
            assertThat(results).filteredOn(s -> s == 200).hasSize(1);
            assertThat(results).filteredOn(s -> s == 409).hasSize(5);
        }
    }

    /** Doctor prescribes in an OPD visit; returns the prescription id. */
    private String prescribe(String doctor, String items) throws Exception {
        String doctorStaff = read(call(POST, "/api/v1/staff", bearer(user("HOSPITAL_ADMIN")), """
                {"employeeCode":"D%s","fullName":"Dr Rx","staffType":"DOCTOR","facilityId":"%s","active":true}""".formatted(code(), facility)), "$.id");
        String reception = bearer(user("RECEPTIONIST"));
        String patient = read(call(POST, "/api/v1/patients", reception,
                patientJson(facility, "Rx", "9" + String.valueOf(System.nanoTime()).substring(4, 13), null)), "$.id");
        String appointment = read(call(POST, "/api/v1/appointments/walk-in", reception,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patient, doctorStaff)), "$.id");
        String encounter = read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointment), doctor), "$.id");
        return read(call(POST, "/api/v1/encounters/%s/prescriptions".formatted(encounter), doctor, "{\"items\":[" + items + "]}")
                .andExpect(status().isCreated()), "$.prescriptions[0].id");
    }

    @Test
    void partialDispenseSubstitutionGstFromMrpAndReturns() throws Exception {
        grn(pharmacy, paracetamol, "P-1", LocalDate.now().plusYears(1), 100);
        grn(pharmacy, amoxicillin, "A-1", LocalDate.now().plusYears(1), 100);
        String rx = prescribe(bearer(user("DOCTOR")), """
                {"drugName":"Paracetamol","strength":"500 mg","form":"TABLET","route":"ORAL","dose":"1","frequency":"BD","durationDays":5},
                {"drugName":"Amoxicillin","strength":"500 mg","form":"CAPSULE","route":"ORAL","dose":"1","frequency":"TDS","durationDays":5}""");
        call(GET, "/api/v1/pharmacy/prescriptions/" + rx, pharmacist)
                .andExpect(jsonPath("$.prescription.lines[0].expectedQuantity").value(10))
                .andExpect(jsonPath("$.prescription.lines[1].expectedQuantity").value(15));

        String first = read(call(POST, "/api/v1/pharmacy/dispenses", pharmacist, """
                {"prescriptionId":"%s","storeId":"%s","lines":[{"prescriptionLine":0,"itemId":"%s","quantity":6}]}"""
                .formatted(rx, pharmacy, paracetamol)).andExpect(status().isCreated()), "$.id");
        String billId = jdbc.sql("select bill_id::text from pharmacy.dispense where id = ?::uuid").param(first).query(String.class).single();
        // MRP 2.24 includes 12% GST: taxable 2.00 + 0.24 tax per tablet, so 6 tablets bill at exactly 13.44.
        call(GET, "/api/v1/bills/" + billId, bearer(user("CASHIER")))
                .andExpect(jsonPath("$.items[0].unitPrice").value(2.00)).andExpect(jsonPath("$.total").value(13.44));
        assertThat(jdbc.sql("select status from clinical.prescription where id = ?::uuid").param(rx).query(String.class).single())
                .isEqualTo("PARTIALLY_DISPENSED");

        call(POST, "/api/v1/pharmacy/dispenses", pharmacist, """
                {"prescriptionId":"%s","storeId":"%s","lines":[{"prescriptionLine":1,"itemId":"%s","quantity":15}]}"""
                .formatted(rx, pharmacy, paracetamol)).andExpect(jsonPath("$.code").value("SUBSTITUTION_REASON"));
        call(POST, "/api/v1/pharmacy/dispenses", pharmacist, """
                {"prescriptionId":"%s","storeId":"%s","lines":[{"prescriptionLine":0,"itemId":"%s","quantity":4},
                 {"prescriptionLine":1,"itemId":"%s","quantity":15}]}""".formatted(rx, pharmacy, paracetamol, amoxicillin))
                .andExpect(status().isCreated());
        assertThat(jdbc.sql("select status from clinical.prescription where id = ?::uuid").param(rx).query(String.class).single())
                .isEqualTo("DISPENSED");

        call(POST, "/api/v1/pharmacy/dispenses/%s/lines/0/return".formatted(first), pharmacist, "{\"quantity\":7,\"reason\":\"Unused\"}")
                .andExpect(jsonPath("$.code").value("RETURN_TOO_MANY"));
        call(POST, "/api/v1/pharmacy/dispenses/%s/lines/0/return".formatted(first), pharmacist, "{\"quantity\":2,\"reason\":\"Unused\"}")
                .andExpect(jsonPath("$.lines[0].returned").value(2));
        call(GET, "/api/v1/inventory/stores/%s/stock".formatted(pharmacy), manager)
                .andExpect(jsonPath("$[?(@.itemId == '%s')].total".formatted(paracetamol)).value(92));
    }

    @Test
    void controlledDrugsNeedAValidWitnessAndNoSelfDispensing() throws Exception {
        grn(pharmacy, morphine, "M-1", LocalDate.now().plusYears(1), 10);
        String morphineRx = "{\"drugName\":\"Morphine\",\"strength\":\"10 mg\",\"form\":\"INJECTION\",\"route\":\"IV\",\"dose\":\"5 mg\",\"frequency\":\"STAT\",\"durationDays\":1}";
        String rx = prescribe(bearer(user("DOCTOR")), morphineRx);
        String body = """
                {"prescriptionId":"%s","storeId":"%s","lines":[{"prescriptionLine":0,"itemId":"%s","quantity":1}]%s}""";
        String nurse = user("NURSE");
        String pharmacistName = user("PHARMACIST");
        String me = bearer(pharmacistName);

        call(POST, "/api/v1/pharmacy/dispenses", me, body.formatted(rx, pharmacy, morphine, "")).andExpect(jsonPath("$.code").value("WITNESS_REQUIRED"));
        call(POST, "/api/v1/pharmacy/dispenses", me, body.formatted(rx, pharmacy, morphine,
                ",\"witness\":{\"username\":\"%s\",\"password\":\"wrong-password\"}".formatted(nurse))).andExpect(jsonPath("$.code").value("WITNESS_INVALID"));
        call(POST, "/api/v1/pharmacy/dispenses", me, body.formatted(rx, pharmacy, morphine,
                ",\"witness\":{\"username\":\"%s\",\"password\":\"%s\"}".formatted(pharmacistName, PASSWORD))).andExpect(jsonPath("$.code").value("WITNESS_INVALID"));
        call(POST, "/api/v1/pharmacy/dispenses", me, body.formatted(rx, pharmacy, morphine,
                ",\"witness\":{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user("CASHIER"), PASSWORD))).andExpect(jsonPath("$.code").value("WITNESS_INVALID"));
        call(POST, "/api/v1/pharmacy/dispenses", me, body.formatted(rx, pharmacy, morphine,
                ",\"witness\":{\"username\":\"%s\",\"password\":\"%s\"}".formatted(nurse, PASSWORD))).andExpect(status().isCreated());
        call(GET, "/api/v1/pharmacy/stores/%s/controlled-register".formatted(pharmacy), me)
                .andExpect(jsonPath("$[0].movement").value("DISPENSE_OUT"))
                .andExpect(jsonPath("$[0].balanceAfter").value(9))
                .andExpect(jsonPath("$[0].witnessName").value("Test user"));
        assertThat(jdbc.sql("select count(*) from audit.audit_log where action = 'WITNESS_FAILED'").query(Long.class).single()).isPositive();

        String both = bearer(user("DOCTOR", "PHARMACIST"));
        String ownRx = prescribe(both, morphineRx);
        call(POST, "/api/v1/pharmacy/dispenses", both, body.formatted(ownRx, pharmacy, morphine,
                ",\"witness\":{\"username\":\"%s\",\"password\":\"%s\"}".formatted(nurse, PASSWORD))).andExpect(jsonPath("$.code").value("SELF_DISPENSE"));
    }
}
