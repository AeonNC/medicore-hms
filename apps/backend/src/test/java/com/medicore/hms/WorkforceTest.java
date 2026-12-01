package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;

import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A facility with an HR manager and one staff member who has a login. */
abstract class WorkforceTest extends IntegrationTest {

    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    UUID facility;
    String admin, hr, nurseName, nurse, staffId;

    @BeforeEach
    void workforce() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        hr = bearer(userAt(facility, "HR_MANAGER"));
        nurseName = user("NURSE");
        nurse = bearer(nurseName);
        staffId = staff(nurseName);
    }

    static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    /** @param username login to link, or null */
    String staff(String username) throws Exception {
        String userId = username == null ? "null" : "\"" + jdbc.sql("select id from iam.user_account where username = ?")
                .param(username).query(UUID.class).single() + "\"";
        return read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"E%s","fullName":"Sister Roster","staffType":"NURSE","facilityId":"%s","userId":%s,"active":true}"""
                .formatted(code(), facility, userId)).andExpect(status().isCreated()), "$.id");
    }

    String shift(String start, String end) throws Exception {
        return read(call(POST, "/api/v1/hr/shifts", hr, "{\"facilityId\":\"%s\",\"name\":\"S%s\",\"startTime\":\"%s\",\"endTime\":\"%s\"}"
                .formatted(facility, code(), start, end)).andExpect(status().isCreated()), "$.id");
    }

    static String roster(String staff, String shift, LocalDate date) {
        return "{\"staffId\":\"%s\",\"shiftId\":\"%s\",\"date\":\"%s\"}".formatted(staff, shift, date);
    }

    String leaveType(boolean paid, String yearlyDays) throws Exception {
        return read(call(POST, "/api/v1/hr/leave-types", admin, "{\"name\":\"L%s\",\"paid\":%s,\"yearlyDays\":%s,\"active\":true}"
                .formatted(code(), paid, yearlyDays)).andExpect(status().isCreated()), "$.id");
    }

    static String leave(String staff, String type, LocalDate from, LocalDate to, boolean halfDay) {
        return "{%s\"typeId\":\"%s\",\"from\":\"%s\",\"to\":\"%s\",\"halfDay\":%s}"
                .formatted(staff == null ? "" : "\"staffId\":\"" + staff + "\",", type, from, to, halfDay);
    }

    /** The first Monday of last month: it and the following days are in the past and in one month. */
    static LocalDate pastMonday() {
        LocalDate day = YearMonth.now(ZONE).minusMonths(1).atDay(1);
        while (day.getDayOfWeek().getValue() != 1) day = day.plusDays(1);
        return day;
    }
}
