package com.medicore.hms;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AttendanceIT extends WorkforceTest {

    private static final String ATTENDANCE = "/api/v1/hr/attendance";

    private final LocalDate monday = pastMonday();

    private String markJson(String staff, LocalDate day, String status) {
        return "{\"staffId\":\"%s\",\"date\":\"%s\",\"status\":\"%s\"}".formatted(staff, day, status);
    }

    private void mark(LocalDate day, String status) throws Exception {
        call(PUT, ATTENDANCE, hr, markJson(staffId, day, status)).andExpect(status().isOk());
    }

    private void approvedLeave(boolean paid, LocalDate day, boolean half) throws Exception {
        String id = read(call(POST, "/api/v1/hr/leave", hr, leave(staffId, leaveType(paid, "null"), day, day, half))
                .andExpect(status().isCreated()), "$.id");
        call(POST, "/api/v1/hr/leave/%s/decision".formatted(id), hr, "{\"approve\":true}").andExpect(status().isOk());
    }

    private String month() {
        return ATTENDANCE + "/month?facilityId=%s&month=%s".formatted(facility, YearMonth.from(monday));
    }

    private void expectUnpaid(double days) throws Exception {
        call(GET, month(), hr).andExpect(status().isOk()).andExpect(jsonPath("$.staff[0].unpaidDays").value(days));
    }

    private void method(String method) {
        jdbc.sql("insert into hr.attendance_method (facility_id, effective_from, method) values (?, ?, ?)")
                .params(facility, YearMonth.from(monday).atDay(1), method).update();
    }

    @Test
    void rosterMethodDeductsOnlyMarkedRosteredDaysAndUnpaidLeave() throws Exception {
        String shift = shift("09:00", "17:00");
        for (int i = 0; i < 4; i++) {
            call(POST, "/api/v1/hr/roster", hr, roster(staffId, shift, monday.plusDays(i))).andExpect(status().isCreated());
        }
        call(POST, "/api/v1/hr/roster/publish", hr, "{\"facilityId\":\"%s\",\"from\":\"%s\",\"to\":\"%s\"}"
                .formatted(facility, monday, monday.plusDays(6))).andExpect(status().isOk());
        mark(monday, "ABSENT");                       // 1
        mark(monday.plusDays(1), "HALF_DAY");         // 0.5
        mark(monday.plusDays(4), "ABSENT");           // not rostered: not deducted
        approvedLeave(false, monday.plusDays(2), false);
        mark(monday.plusDays(2), "ABSENT");           // covered by the full day of unpaid leave: 1, once
        approvedLeave(true, monday.plusDays(3), true);
        mark(monday.plusDays(3), "ABSENT");           // the other half of a paid half day: 0.5
        expectUnpaid(3.0);
    }

    @Test
    void dailyMethodCountsEveryUnmarkedWorkingDay() throws Exception {
        method("DAILY");
        call(PUT, "/api/v1/hr/profiles/" + staffId, hr, "{\"weeklyOff\":[7],\"joinedOn\":\"%s\",\"leftOn\":\"%s\"}"
                .formatted(monday, monday.plusDays(6))).andExpect(status().isOk());
        mark(monday, "PRESENT");
        mark(monday.plusDays(1), "HALF_DAY");           // 0.5
        approvedLeave(true, monday.plusDays(2), false); // paid
        approvedLeave(false, monday.plusDays(3), true); // 0.5 unpaid leave, other half unmarked 0.5
        // Friday and Saturday unmarked: 2. Sunday is off.
        expectUnpaid(3.5);
        call(GET, month(), hr).andExpect(jsonPath("$.staff[0].employedDays").value(7))
                .andExpect(jsonPath("$.staff[0].unmarked.length()").value(3));
    }

    @Test
    void totalsMethodStartsFromUnpaidLeaveOnly() throws Exception {
        method("TOTALS");
        mark(monday, "ABSENT");
        approvedLeave(false, monday.plusDays(1), false);
        call(POST, "/api/v1/hr/leave", hr, leave(staffId, leaveType(false, "null"), monday.plusDays(2), monday.plusDays(2), false))
                .andExpect(status().isCreated());
        expectUnpaid(1.0);
        call(GET, month(), hr).andExpect(jsonPath("$.method").value("TOTALS")).andExpect(jsonPath("$.staff[0].pendingLeave").value(1));
    }

    @Test
    void aMethodChangeWaitsForNextMonthAndALockedMonthIsClosed() throws Exception {
        call(PUT, ATTENDANCE + "/method", hr, "{\"facilityId\":\"%s\",\"method\":\"DAILY\"}".formatted(facility))
                .andExpect(status().isOk()).andExpect(jsonPath("$.current").value("ROSTER")).andExpect(jsonPath("$.next").value("DAILY"));
        jdbc.sql("insert into hr.locked_month (facility_id, month, method) values (?, ?, 'ROSTER')")
                .params(facility, YearMonth.from(monday).atDay(1)).update();
        method("DAILY");
        call(GET, month(), hr).andExpect(jsonPath("$.method").value("ROSTER"));
        call(PUT, ATTENDANCE, hr, markJson(staffId, monday, "ABSENT")).andExpect(jsonPath("$.code").value("MONTH_LOCKED"));
        call(POST, "/api/v1/hr/leave", hr, leave(staffId, leaveType(true, "null"), monday, monday, false))
                .andExpect(jsonPath("$.code").value("MONTH_LOCKED"));
    }

    @Test
    void marksAreForTodayOrEarlierAndNotForOneself() throws Exception {
        call(PUT, ATTENDANCE, hr, markJson(staffId, LocalDate.now(ZONE).plusDays(1), "PRESENT"))
                .andExpect(jsonPath("$.code").value("FUTURE_DATE"));
        String ownName = userAt(facility, "HR_MANAGER");
        String own = staff(ownName);
        call(PUT, ATTENDANCE, bearer(ownName), markJson(own, monday, "PRESENT")).andExpect(jsonPath("$.code").value("OWN_RECORD"));
        mark(monday, "ABSENT");
        call(GET, ATTENDANCE + "?facilityId=%s&date=%s".formatted(facility, monday), hr)
                .andExpect(jsonPath("$[?(@.staffId == '%s')].mark".formatted(staffId)).value("ABSENT"));
        call(GET, month(), nurse).andExpect(status().isForbidden());
    }
}
