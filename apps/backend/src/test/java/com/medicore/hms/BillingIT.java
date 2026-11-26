package com.medicore.hms;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BillingIT extends IntegrationTest {

    private String tariff(String admin, String name, String price, int gst) throws Exception {
        return read(call(POST, "/api/v1/tariffs", admin, """
                {"code":"T-%s","name":"%s","category":"PROCEDURE","price":%s,"gstRate":%d}"""
                .formatted(UUID.randomUUID().toString().substring(0, 8).toUpperCase(), name, price, gst)).andExpect(status().isCreated()), "$.id");
    }

    @Test
    void gstOnDiscountedValueDiscountPermissionNumberingAndPayments() throws Exception {
        UUID facility = facility();
        String supervisor = bearer(user("BILLING_SUPERVISOR"));
        String cashier = bearer(user("CASHIER"));
        String dressing = tariff(supervisor, "Wound dressing", "1000.00", 18);
        String consult = tariff(supervisor, "Consultation", "500.00", 0);
        call(POST, "/api/v1/tariffs", supervisor, "{\"code\":\"BAD-GST\",\"name\":\"x\",\"category\":\"OTHER\",\"price\":1,\"gstRate\":7}")
                .andExpect(jsonPath("$.code").value("INVALID_GST_RATE"));

        String patient = read(call(POST, "/api/v1/patients", bearer(user("RECEPTIONIST")),
                patientJson(facility, "Bill", "9" + String.valueOf(System.nanoTime()).substring(4, 13), null)), "$.id");
        String bill = read(call(POST, "/api/v1/bills", cashier, "{\"patientId\":\"%s\",\"facilityId\":\"%s\"}".formatted(patient, facility)), "$.id");
        String path = "/api/v1/bills/" + bill;
        call(POST, path + "/items", cashier, "{\"tariffId\":\"%s\",\"quantity\":2}".formatted(dressing));
        call(POST, path + "/items", cashier, "{\"tariffId\":\"%s\",\"quantity\":1}".formatted(consult));

        String discount = "{\"amount\":100.00,\"reason\":\"Staff family concession\"}";
        call(POST, path + "/items/0/discount", cashier, discount).andExpect(status().isForbidden());
        // 2 x 1000 = 2000, less 100 = 1900 taxable, 18% GST = 342.00 -> 2242.00; plus 500 exempt = 2742.00
        call(POST, path + "/items/0/discount", supervisor, discount)
                .andExpect(jsonPath("$.subtotal").value(2500.00))
                .andExpect(jsonPath("$.discountTotal").value(100.00))
                .andExpect(jsonPath("$.taxTotal").value(342.00))
                .andExpect(jsonPath("$.total").value(2742.00));

        call(POST, path + "/payments", cashier, "{\"amount\":100,\"mode\":\"CASH\"}").andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(POST, path + "/finalize", cashier)
                .andExpect(jsonPath("$.billNumber").value(org.hamcrest.Matchers.matchesPattern("INV/\\d{4}-\\d{2}/\\d{6}")));
        call(POST, path + "/items", cashier, "{\"tariffId\":\"%s\",\"quantity\":1}".formatted(consult)).andExpect(status().isConflict());

        call(POST, path + "/payments", cashier, "{\"amount\":1000.00,\"mode\":\"CASH\"}")
                .andExpect(jsonPath("$.status").value("FINAL")).andExpect(jsonPath("$.balance").value(1742.00));
        call(POST, path + "/payments", cashier, "{\"amount\":1742.00,\"mode\":\"UPI\"}").andExpect(jsonPath("$.code").value("REFERENCE_REQUIRED"));
        call(POST, path + "/payments", cashier, "{\"amount\":5000.00,\"mode\":\"CASH\"}").andExpect(jsonPath("$.code").value("OVERPAYMENT"));
        call(POST, path + "/payments", cashier, "{\"amount\":1742.00,\"mode\":\"UPI\",\"reference\":\"UPI-4711\"}")
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.payments.length()").value(2))
                .andExpect(jsonPath("$.payments[1].receiptNumber").value(org.hamcrest.Matchers.matchesPattern("RCP/\\d{4}-\\d{2}/\\d{6}")));
        call(POST, path + "/cancel", supervisor, "{\"reason\":\"Entered twice\"}").andExpect(status().isConflict());
    }
}
