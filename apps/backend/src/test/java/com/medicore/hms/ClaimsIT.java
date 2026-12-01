package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ClaimsIT extends IntegrationTest {

    private UUID facility;
    private String admin, cashier, supervisor, patientId, dressing, ecg;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String tariff(String name, int price) throws Exception {
        return read(call(POST, "/api/v1/tariffs", supervisor,
                "{\"code\":\"T-%s\",\"name\":\"%s\",\"category\":\"PROCEDURE\",\"price\":%d,\"gstRate\":0}".formatted(code(), name, price))
                .andExpect(status().isCreated()), "$.id");
    }

    private String insuredPatient(String insurer) throws Exception {
        String body = patientJson(facility, "Claim" + code(), phone(), null).replace("\"insurance\":[]",
                "\"insurance\":[{\"scheme\":\"PRIVATE\",\"payerName\":\"%s\",\"policyNumber\":\"POL12345\"}]".formatted(insurer));
        return read(call(POST, "/api/v1/patients", admin, body).andExpect(status().isCreated()), "$.id");
    }

    private String draft(Object... tariffAndQuantity) throws Exception {
        String bill = read(call(POST, "/api/v1/bills", cashier, "{\"patientId\":\"%s\",\"facilityId\":\"%s\"}".formatted(patientId, facility))
                .andExpect(status().isCreated()), "$.id");
        for (int i = 0; i < tariffAndQuantity.length; i += 2) {
            call(POST, "/api/v1/bills/%s/items".formatted(bill), cashier,
                    "{\"tariffId\":\"%s\",\"quantity\":%d}".formatted(tariffAndQuantity[i], tariffAndQuantity[i + 1])).andExpect(status().isOk());
        }
        return bill;
    }

    private String finalBill(String tariff, int quantity) throws Exception {
        String bill = draft(tariff, quantity);
        call(POST, "/api/v1/bills/%s/finalize".formatted(bill), cashier).andExpect(status().isOk());
        return bill;
    }

    private String claim(String insurer) throws Exception {
        return read(call(POST, "/api/v1/insurance/claims", cashier,
                "{\"patientId\":\"%s\",\"facilityId\":\"%s\",\"insurerName\":\"%s\"}".formatted(patientId, facility, insurer))
                .andExpect(status().isCreated()), "$.id");
    }

    private ResultActions step(String claim, String action, String body) throws Exception {
        return call(POST, "/api/v1/insurance/claims/%s/%s".formatted(claim, action), cashier, body);
    }

    private ResultActions settle(String claim, String reference) throws Exception {
        return call(POST, "/api/v1/insurance/claims/%s/settle".formatted(claim), supervisor, "{\"reference\":\"%s\"}".formatted(reference));
    }

    private static String bills(String... ids) {
        return "{\"billIds\":[\"%s\"]}".formatted(String.join("\",\"", ids));
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        cashier = bearer(user("CASHIER"));
        supervisor = bearer(user("BILLING_SUPERVISOR"));
        dressing = tariff("Dressing", 200);
        ecg = tariff("ECG", 300);
        patientId = insuredPatient("Acme Health");
    }

    @Test
    void aClaimGoesFromPreAuthorisationToSettlementAndPaysTheBills() throws Exception {
        String claim = claim("Acme Health");
        step(claim, "preauth", "{\"amount\":1000}").andExpect(jsonPath("$.status").value("PREAUTH_REQUESTED"));
        step(claim, "preauth-decision", "{\"amount\":800,\"reference\":\"AUTH-1\"}").andExpect(jsonPath("$.status").value("PREAUTH_APPROVED"));
        String first = finalBill(dressing, 2); // 400
        String second = finalBill(ecg, 2);     // 600
        step(claim, "submit", bills(first, second)).andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.claimedAmount").value(1000));
        step(claim, "decision", "{\"approvedAmount\":1001}").andExpect(jsonPath("$.code").value("APPROVED_TOO_HIGH"));
        step(claim, "decision", "{\"approvedAmount\":700,\"note\":\"Co-pay applied\"}").andExpect(jsonPath("$.status").value("APPROVED"));
        step(claim, "settle", "{\"reference\":\"NEFT-9\"}").andExpect(status().isForbidden()); // not whoever raised and decided it
        settle(claim, "NEFT-9").andExpect(jsonPath("$.status").value("SETTLED"));
        call(GET, "/api/v1/bills/" + first, cashier).andExpect(jsonPath("$.paid").value(400)).andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.payments[0].mode").value("INSURANCE"));
        call(GET, "/api/v1/bills/" + second, cashier).andExpect(jsonPath("$.paid").value(300)).andExpect(jsonPath("$.balance").value(300));
        settle(claim, "NEFT-9").andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(GET, "/api/v1/insurance/claims?facilityId=" + facility, cashier).andExpect(jsonPath("$[0].status").value("SETTLED"));
    }

    @Test
    void onlyRecordedInsurersAndClaimableBillsAreAccepted() throws Exception {
        call(POST, "/api/v1/insurance/claims", cashier,
                "{\"patientId\":\"%s\",\"facilityId\":\"%s\",\"insurerName\":\"Other Co\"}".formatted(patientId, facility))
                .andExpect(jsonPath("$.code").value("NOT_INSURER"));
        call(GET, "/api/v1/insurance/insurers?patientId=" + patientId, cashier).andExpect(jsonPath("$").value(contains("Acme Health")));
        String bill = finalBill(ecg, 1);
        String claim = claim("Acme Health");
        step(claim, "submit", bills(draft(ecg, 1))).andExpect(jsonPath("$.code").value("BILL_NOT_CLAIMABLE"));
        step(claim, "submit", bills(bill)).andExpect(status().isOk());
        step(claim("Acme Health"), "submit", bills(bill)).andExpect(jsonPath("$.code").value("BILL_NOT_CLAIMABLE"));
        step(claim, "decision", "{\"approvedAmount\":0,\"note\":\"Not covered\"}").andExpect(jsonPath("$.status").value("REJECTED"));
        step(claim("Acme Health"), "submit", bills(bill)).andExpect(status().isOk()); // a rejected claim frees its bills
        String mine = patientId;
        patientId = insuredPatient("Acme Health");
        step(claim("Acme Health"), "submit", bills(finalBillOf(mine))).andExpect(jsonPath("$.code").value("BILL_NOT_CLAIMABLE"));
    }

    private String finalBillOf(String patient) throws Exception {
        String keep = patientId;
        patientId = patient;
        String bill = finalBill(ecg, 1);
        patientId = keep;
        return bill;
    }

    @Test
    void aSettlementNeverOverpaysAndInsuranceCannotBeTakenByHand() throws Exception {
        String bill = finalBill(ecg, 1);
        String pay = "/api/v1/bills/%s/payments".formatted(bill);
        call(POST, pay, cashier, "{\"amount\":300,\"mode\":\"INSURANCE\",\"reference\":\"x\"}").andExpect(jsonPath("$.code").value("MODE_NOT_ALLOWED"));
        String claim = claim("Acme Health");
        step(claim, "submit", bills(bill));
        step(claim, "decision", "{\"approvedAmount\":300}");
        call(POST, pay, cashier, "{\"amount\":100,\"mode\":\"CASH\"}").andExpect(status().isOk());
        settle(claim, "NEFT-1").andExpect(jsonPath("$.code").value("SETTLEMENT_EXCEEDS_BALANCE"));
        call(GET, "/api/v1/bills/" + bill, cashier).andExpect(jsonPath("$.paid").value(100));
    }

    @Test
    void insurerMoneyIsNeverRefundedToThePatient() throws Exception {
        String bill = finalBill(ecg, 2); // 600
        call(POST, "/api/v1/bills/%s/payments".formatted(bill), cashier, "{\"amount\":100,\"mode\":\"CASH\"}").andExpect(status().isOk());
        String claim = claim("Acme Health");
        step(claim, "submit", bills(bill));
        step(claim, "decision", "{\"approvedAmount\":500}");
        settle(claim, "NEFT-2").andExpect(status().isOk());
        String refunds = "/api/v1/bills/%s/refunds".formatted(bill);
        String one = "{\"amount\":%d,\"mode\":\"CASH\",\"reason\":\"x\"}";
        call(POST, refunds, supervisor, one.formatted(101)).andExpect(jsonPath("$.code").value("REFUND_TOO_HIGH"));
        call(POST, refunds, supervisor, one.formatted(100)).andExpect(status().isOk()); // what the patient paid
        call(POST, refunds, supervisor, one.formatted(1)).andExpect(jsonPath("$.code").value("REFUND_TOO_HIGH"));
    }

    @Test
    void claimsNeedTheRightRoleAndFacility() throws Exception {
        String claim = claim("Acme Health");
        call(GET, "/api/v1/insurance/claims?facilityId=" + facility, bearer(user("NURSE"))).andExpect(status().isForbidden());
        String elsewhere = bearer(userAt(facility(), "CASHIER"));
        call(GET, "/api/v1/insurance/claims?facilityId=" + facility, elsewhere).andExpect(status().isForbidden());
        call(POST, "/api/v1/insurance/claims/%s/preauth".formatted(claim), elsewhere, "{\"amount\":1}").andExpect(status().isForbidden());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, "/api/v1/insurance/claims/" + claim, cashier).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
    }

    @Test
    void aPackageReplacesTheLinesItCovers() throws Exception {
        String body = "{\"code\":\"P-%s\",\"name\":\"Cardiac check\",\"price\":450,\"gstRate\":0,\"items\":[{\"tariffId\":\"%s\",\"quantity\":1},{\"tariffId\":\"%s\",\"quantity\":1}]}";
        call(POST, "/api/v1/packages", cashier, body.formatted(code(), dressing, ecg)).andExpect(status().isForbidden());
        call(POST, "/api/v1/packages", bearer(userAt(facility, "BILLING_SUPERVISOR")), body.formatted(code(), dressing, ecg))
                .andExpect(status().isForbidden());
        String pack = read(call(POST, "/api/v1/packages", supervisor, body.formatted(code(), dressing, ecg))
                .andExpect(status().isCreated()), "$.id");
        String bill = draft(dressing, 3, ecg, 1);
        call(POST, "/api/v1/bills/%s/package".formatted(bill), cashier, "{\"packageId\":\"%s\"}".formatted(pack))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(850)) // 2 dressings left + package
                .andExpect(jsonPath("$.items.length()").value(2));
        String discounted = draft(ecg, 1);
        call(POST, "/api/v1/bills/%s/items/0/discount".formatted(discounted), supervisor, "{\"amount\":10,\"reason\":\"x\"}");
        call(POST, "/api/v1/bills/%s/package".formatted(discounted), cashier, "{\"packageId\":\"%s\"}".formatted(pack))
                .andExpect(jsonPath("$.code").value("DISCOUNTED_LINE"));
    }

    @Test
    void statementLinesMatchEachReceiptAndRefundOnce() throws Exception {
        String bill = finalBill(ecg, 2);
        call(POST, "/api/v1/bills/%s/payments".formatted(bill), cashier, "{\"amount\":500,\"mode\":\"UPI\",\"reference\":\"UPI-A\"}");
        call(POST, "/api/v1/bills/%s/payments".formatted(bill), cashier, "{\"amount\":100,\"mode\":\"CASH\"}");
        call(POST, "/api/v1/bills/%s/refunds".formatted(bill), supervisor, "{\"amount\":50,\"mode\":\"UPI\",\"reference\":\"UPI-R\",\"reason\":\"x\"}");
        String list = "/api/v1/reconciliation?facilityId=" + facility;
        call(GET, list, supervisor).andExpect(jsonPath("$.length()").value(2)); // cash is counted at the desk, not matched
        call(GET, list, cashier).andExpect(status().isForbidden());
        String statement = "{\"facilityId\":\"%s\",\"lines\":[{\"reference\":\"UPI-A\",\"amount\":500},{\"reference\":\"UPI-R\",\"amount\":-50},{\"reference\":\"NOPE\",\"amount\":10}]}"
                .formatted(facility);
        String result = call(POST, "/api/v1/reconciliation/match", supervisor, statement).andExpect(jsonPath("$.matched").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(result, "$.unmatched[0].reference")).isEqualTo("NOPE");
        call(GET, list, supervisor).andExpect(jsonPath("$.length()").value(0));
        call(POST, "/api/v1/reconciliation/match", supervisor, statement).andExpect(jsonPath("$.matched").value(0));
    }
}
