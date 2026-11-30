package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ReturnsAndAssetsIT extends IntegrationTest {

    private UUID facility;
    private String manager, store, supplier, item;
    private UUID batch;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String supplier() throws Exception {
        return read(call(POST, "/api/v1/inventory/suppliers", manager, "{\"name\":\"Supplier %s\"}".formatted(code()))
                .andExpect(status().isCreated()), "$.id");
    }

    private int onHand() {
        return jdbc.sql("select quantity from inventory.stock where store_id = ?::uuid and batch_id = ?").params(store, batch)
                .query(Integer.class).single();
    }

    private String returnOf(String toSupplier, int quantity) {
        return "{\"supplierId\":\"%s\",\"storeId\":\"%s\",\"reason\":\"Recall\",\"lines\":[{\"batchId\":\"%s\",\"quantity\":%d}]}"
                .formatted(toSupplier, store, batch, quantity);
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        manager = bearer(user("STORE_MANAGER"));
        store = read(call(POST, "/api/v1/inventory/stores", manager,
                "{\"facilityId\":\"%s\",\"code\":\"S-%s\",\"name\":\"Central\",\"type\":\"CENTRAL\"}".formatted(facility, code()))
                .andExpect(status().isCreated()), "$.id");
        supplier = supplier();
        item = read(call(POST, "/api/v1/inventory/items", manager, """
                {"code":"I-%s","kind":"CONSUMABLE","name":"Syringe","unit":"PIECE","gstRate":12,"schedule":"NONE","reorderLevel":0,"active":true}"""
                .formatted(code())).andExpect(status().isCreated()), "$.id");
        batch = UUID.randomUUID();
        jdbc.sql("""
                insert into inventory.batch (id, item_id, batch_no, expiry_date, mrp, purchase_price, supplier_id)
                values (?, ?::uuid, 'B1', ?, 10, 4, ?::uuid)""").params(batch, item, LocalDate.now().plusYears(1), supplier).update();
        jdbc.sql("insert into inventory.stock (store_id, batch_id, item_id, quantity) values (?::uuid, ?, ?::uuid, 20)")
                .params(store, batch, item).update();
    }

    @Test
    void returningToTheSupplierTakesStockOutAndRecordsItsValue() throws Exception {
        call(POST, "/api/v1/inventory/supplier-returns", manager, returnOf(supplier, 5)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.returnNumber").value(startsWith("SRN/"))).andExpect(jsonPath("$.value").value(20));
        assertThat(onHand()).isEqualTo(15);
        assertThat(jdbc.sql("select movement from inventory.stock_ledger where store_id = ?::uuid and quantity = -5").param(store)
                .query(String.class).single()).isEqualTo("SUPPLIER_RETURN_OUT");
        call(GET, "/api/v1/inventory/supplier-returns?storeId=" + store, manager).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void aReturnCannotExceedStockGoElsewhereOrBeMadeByOthers() throws Exception {
        String path = "/api/v1/inventory/supplier-returns";
        call(POST, path, manager, returnOf(supplier, 21)).andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        call(POST, path, manager, returnOf(supplier(), 1)).andExpect(jsonPath("$.code").value("WRONG_SUPPLIER"));
        call(POST, path, bearer(user("PHARMACIST")), returnOf(supplier, 1)).andExpect(status().isForbidden());
        call(POST, path, bearer(userAt(facility(), "STORE_MANAGER")), returnOf(supplier, 1)).andExpect(status().isForbidden());
        assertThat(onHand()).isEqualTo(20);
    }

    @Test
    void anAssetKeepsItsHistoryUntilItIsRetired() throws Exception {
        String asset = call(POST, "/api/v1/assets", manager, """
                {"facilityId":"%s","name":"Ventilator","category":"EQUIPMENT","location":"ICU","serialNumber":"V-1",
                 "purchasedOn":"2025-01-10","cost":450000,"warrantyUntil":"2028-01-09"}""".formatted(facility))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.tag").value(startsWith("AST/")))
                .andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(asset, "$.id");
        String events = "/api/v1/assets/%s/events".formatted(id);
        call(POST, events, manager, "{\"type\":\"REPAIR\",\"note\":\"Alarm fault\"}").andExpect(jsonPath("$.status").value("UNDER_REPAIR"));
        call(POST, events, manager, "{\"type\":\"SERVICE\",\"note\":\"Fixed\",\"nextServiceDue\":\"2027-06-01\"}")
                .andExpect(jsonPath("$.status").value("IN_USE")).andExpect(jsonPath("$.nextServiceDue").value("2027-06-01"));
        call(POST, events, manager, "{\"type\":\"MOVE\",\"note\":\"Moved\",\"location\":\"Ward 2\"}")
                .andExpect(jsonPath("$.location").value("Ward 2"));
        call(POST, events, manager, "{\"type\":\"RETIRE\",\"note\":\"Beyond repair\"}").andExpect(jsonPath("$.status").value("RETIRED"))
                .andExpect(jsonPath("$.history.length()").value(4));
        call(POST, events, manager, "{\"type\":\"SERVICE\",\"note\":\"x\"}").andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(GET, "/api/v1/assets?facilityId=" + facility, manager).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void assetsNeedTheRoleAtTheirFacility() throws Exception {
        String body = "{\"facilityId\":\"%s\",\"name\":\"Bed\",\"category\":\"FURNITURE\"}".formatted(facility);
        call(POST, "/api/v1/assets", bearer(user("NURSE")), body).andExpect(status().isForbidden());
        call(POST, "/api/v1/assets", bearer(userAt(facility(), "STORE_MANAGER")), body).andExpect(status().isForbidden());
        call(GET, "/api/v1/assets?facilityId=" + facility, bearer(userAt(facility(), "STORE_MANAGER"))).andExpect(status().isForbidden());
    }
}
