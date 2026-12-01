package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class StayBillingIT extends IntegrationTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private UUID facility;
    private String admin, doctor, cashier, supervisor, patientId, doctorId, general, icu, generalBed, icuBed;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String ward(String type, Integer rate) throws Exception {
        String id = read(call(POST, "/api/v1/org/facilities/%s/wards".formatted(facility), admin,
                "{\"code\":\"W%s\",\"name\":\"%s ward\",\"type\":\"%s\"}".formatted(code(), type, type)).andExpect(status().isCreated()), "$.id");
        if (rate != null) {
            call(PUT, "/api/v1/org/wards/%s/rate".formatted(id), supervisor, "{\"dailyRate\":%d,\"gstRate\":0}".formatted(rate))
                    .andExpect(status().isNoContent());
        }
        return id;
    }

    private String bed(String ward) throws Exception {
        return read(call(POST, "/api/v1/org/wards/%s/beds".formatted(ward), admin, "{\"code\":\"B%s\"}".formatted(code())), "$.id");
    }

    private String admit(String bed) throws Exception {
        return read(call(POST, "/api/v1/inpatient/admissions", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"bedId\":\"%s\",\"reason\":\"Fever\"}".formatted(patientId, doctorId, bed))
                .andExpect(status().isCreated()), "$.id");
    }

    private static Timestamp daysAgo(int days) {
        return Timestamp.from(LocalDate.now(ZONE).minusDays(days).atTime(10, 0).atZone(ZONE).toInstant());
    }

    /** Pretends the stay began in the general bed three days ago and moved to intensive care yesterday. */
    private String threeNightStay() throws Exception {
        String admission = admit(generalBed);
        call(POST, "/api/v1/inpatient/admissions/%s/transfer".formatted(admission), admin,
                "{\"bedId\":\"%s\",\"reason\":\"Worse\"}".formatted(icuBed)).andExpect(status().isOk());
        jdbc.sql("update inpatient.admission set admitted_at = ? where id = ?::uuid").params(daysAgo(3), admission).update();
        jdbc.sql("update inpatient.bed_stay set from_at = ?, to_at = ? where admission_id = ?::uuid and bed_id = ?::uuid")
                .params(daysAgo(3), daysAgo(1), admission, generalBed).update();
        jdbc.sql("update inpatient.bed_stay set from_at = ? where admission_id = ?::uuid and bed_id = ?::uuid")
                .params(daysAgo(1), admission, icuBed).update();
        return admission;
    }

    private void discharge(String admission) throws Exception {
        String base = "/api/v1/inpatient/admissions/" + admission;
        call(PUT, base + "/discharge-summary", doctor, """
                {"outcome":"ROUTINE","diagnosisSummary":"Fever","courseInHospital":"Recovered","conditionAtDischarge":"Stable"}""")
                .andExpect(status().isOk());
        call(POST, base + "/discharge", doctor).andExpect(status().isOk());
    }

    private List<Number> billTotals() throws Exception {
        String bills = call(GET, "/api/v1/bills?patientId=" + patientId, admin).andReturn().getResponse().getContentAsString();
        return JsonPath.read(bills, "$[?(@.status != 'CANCELLED')].total");
    }

    private String charges(String admission) {
        return "/api/v1/inpatient/admissions/%s/charges".formatted(admission);
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        cashier = bearer(user("CASHIER"));
        supervisor = bearer(user("BILLING_SUPERVISOR"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Stay","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)).andExpect(status().isCreated()), "$.id");
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Stay" + code(), phone(), null)), "$.id");
        general = ward("GENERAL", 1000);
        icu = ward("ICU", 3000);
        generalBed = bed(general);
        icuBed = bed(icu);
    }

    @Test
    void eachNightIsChargedAtTheWardOccupiedAtMidnight() throws Exception {
        discharge(threeNightStay()); // nights: general, general, intensive care
        assertThat(billTotals()).extracting(Number::intValue).containsExactly(5000);
    }

    @Test
    void aSameDayStayIsOneNight() throws Exception {
        discharge(admit(generalBed));
        assertThat(billTotals()).extracting(Number::intValue).containsExactly(1000);
    }

    @Test
    void aNightIsBilledOnceUnlessItsBillIsCancelled() throws Exception {
        String admission = threeNightStay();
        String body = call(POST, charges(admission), cashier).andExpect(status().isOk()).andExpect(jsonPath("$.nights").value(3))
                .andExpect(jsonPath("$.total").value(5000)).andReturn().getResponse().getContentAsString();
        call(POST, charges(admission), cashier).andExpect(jsonPath("$.code").value("NOTHING_TO_BILL"));
        call(POST, "/api/v1/bills/%s/cancel".formatted(JsonPath.<String>read(body, "$.billId")), supervisor, "{\"reason\":\"Wrong\"}")
                .andExpect(status().isOk());
        call(POST, charges(admission), cashier).andExpect(jsonPath("$.total").value(5000));
        discharge(admission);
        assertThat(billTotals()).extracting(Number::intValue).containsExactly(5000);
    }

    @Test
    void nothingIsDueOnTheDayOfAdmissionAndUnpricedNightsAreReported() throws Exception {
        call(POST, charges(admit(bed(ward("PRIVATE", null)))), cashier).andExpect(jsonPath("$.code").value("NOTHING_TO_BILL"));
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Other" + code(), phone(), null)), "$.id");
        String unpriced = admit(bed(ward("PRIVATE", null)));
        jdbc.sql("update inpatient.admission set admitted_at = ? where id = ?::uuid").params(daysAgo(2), unpriced).update();
        jdbc.sql("update inpatient.bed_stay set from_at = ? where admission_id = ?::uuid").params(daysAgo(2), unpriced).update();
        call(POST, charges(unpriced), cashier).andExpect(jsonPath("$.unpricedNights").value(2))
                .andExpect(jsonPath("$.billId").doesNotExist());
        discharge(unpriced); // a missing price never blocks discharge
        assertThat(billTotals()).isEmpty();
    }

    @Test
    void ratesAndChargesNeedTheRightRoleAndFacility() throws Exception {
        String rate = "{\"dailyRate\":1,\"gstRate\":0}";
        // Whoever prices a ward must be able to see the wards.
        call(GET, "/api/v1/org/facilities/%s/wards".formatted(facility), supervisor).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].dailyRate").exists());
        call(PUT, "/api/v1/org/wards/%s/rate".formatted(general), cashier, rate).andExpect(status().isForbidden());
        call(PUT, "/api/v1/org/wards/%s/rate".formatted(general), bearer(userAt(facility(), "BILLING_SUPERVISOR")), rate)
                .andExpect(status().isForbidden());
        call(PUT, "/api/v1/org/wards/%s/rate".formatted(general), supervisor, "{\"dailyRate\":1,\"gstRate\":7}")
                .andExpect(jsonPath("$.code").value("INVALID_GST_RATE"));
        String admission = threeNightStay();
        call(POST, charges(admission), doctor).andExpect(status().isForbidden());
        call(POST, charges(admission), bearer(userAt(facility(), "CASHIER"))).andExpect(status().isForbidden());
        call(GET, "/api/v1/inpatient/admissions/" + admission, cashier).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary").doesNotExist());
    }

    @Test
    void refundsNeverExceedWhatWasPaid() throws Exception {
        discharge(admit(generalBed));
        String bill = read(call(GET, "/api/v1/bills?patientId=" + patientId, admin), "$[0].id");
        String refunds = "/api/v1/bills/%s/refunds".formatted(bill);
        String one = "{\"amount\":%d,\"mode\":\"CASH\",\"reason\":\"Overcharged\"}";
        call(POST, refunds, supervisor, one.formatted(1)).andExpect(jsonPath("$.code").value("REFUND_TOO_HIGH"));
        call(POST, "/api/v1/bills/%s/finalize".formatted(bill), cashier).andExpect(status().isOk());
        call(POST, "/api/v1/bills/%s/payments".formatted(bill), cashier, "{\"amount\":1000,\"mode\":\"CASH\"}").andExpect(status().isOk());
        call(POST, refunds, cashier, one.formatted(1)).andExpect(status().isForbidden());
        call(POST, refunds, supervisor, "{\"amount\":400,\"mode\":\"UPI\",\"reason\":\"x\"}")
                .andExpect(jsonPath("$.code").value("REFERENCE_REQUIRED"));
        call(POST, refunds, supervisor, one.formatted(600)).andExpect(status().isOk())
                .andExpect(jsonPath("$.refunded").value(600)).andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.refunds[0].refundNumber").exists());
        call(POST, refunds, supervisor, one.formatted(401)).andExpect(jsonPath("$.code").value("REFUND_TOO_HIGH"));
        call(GET, "/api/v1/dashboard/opd?facilityId=" + facility, admin).andExpect(jsonPath("$.collectedTotal").value(400));
        call(POST, refunds, supervisor, one.formatted(400)).andExpect(jsonPath("$.refunded").value(1000));
    }
}
