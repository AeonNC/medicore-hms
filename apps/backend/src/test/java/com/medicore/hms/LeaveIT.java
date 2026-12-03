package com.medicore.hms;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LeaveIT extends WorkforceTest {

    private static final String LEAVE = "/api/v1/hr/leave";
    private static final LocalDate MONDAY = LocalDate.of(2028, 6, 5);

    @Test
    void weeklyOffsAndHolidaysAreNotCountedAndOverlapsAreRefused() throws Exception {
        String type = leaveType(true, "null");
        call(POST, "/api/v1/hr/holidays", hr, "{\"facilityId\":\"%s\",\"day\":\"%s\",\"name\":\"H\"}"
                .formatted(facility, MONDAY.plusDays(1))).andExpect(status().isCreated());
        // Saturday to Tuesday: Sunday is off, Tuesday a holiday.
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY.minusDays(2), MONDAY.plusDays(1), false))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.days").value(2.0));
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY, MONDAY, true)).andExpect(jsonPath("$.code").value("LEAVE_OVERLAP"));
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY.plusDays(6), MONDAY.plusDays(6), false))
                .andExpect(jsonPath("$.code").value("NO_WORKING_DAYS"));
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY.plusDays(2), MONDAY.plusDays(3), true))
                .andExpect(jsonPath("$.code").value("HALF_DAY_ONE_DATE"));
    }

    @Test
    void anAllowanceCannotBeExceeded() throws Exception {
        String type = leaveType(true, "2");
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY, MONDAY.plusDays(2), false)).andExpect(jsonPath("$.code").value("ALLOWANCE_EXCEEDED"));
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY, MONDAY, false)).andExpect(status().isCreated());
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY.plusDays(2), MONDAY.plusDays(2), true)).andExpect(status().isCreated());
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY.plusDays(3), MONDAY.plusDays(3), false))
                .andExpect(jsonPath("$.code").value("ALLOWANCE_EXCEEDED"));
        call(GET, LEAVE + "/balances?staffId=" + staffId, hr).andExpect(status().isOk());
    }

    @Test
    void unusedDaysAreCarriedIntoTheNextYearUpToTheLimit() throws Exception {
        String type = read(call(POST, "/api/v1/hr/leave-types", admin,
                "{\"name\":\"C%s\",\"paid\":true,\"yearlyDays\":5,\"carryForwardDays\":3,\"active\":true}".formatted(code()))
                .andExpect(status().isCreated()), "$.id");
        // One approved and two waiting days in the leave year before MONDAY's: two unused, so two are carried.
        String old = read(call(POST, LEAVE, hr, leave(staffId, type, MONDAY.minusDays(364), MONDAY.minusDays(364), false))
                .andExpect(status().isCreated()), "$.id");
        call(POST, LEAVE + "/%s/decision".formatted(old), hr, "{\"approve\":true}").andExpect(status().isOk());
        LocalDate oldMonday = MONDAY.minusDays(364);
        call(POST, LEAVE, hr, leave(staffId, type, oldMonday.plusDays(1), oldMonday.plusDays(2), false)).andExpect(status().isCreated());
        call(GET, LEAVE + "/balances?staffId=" + staffId + "&day=" + MONDAY, hr).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.typeId == '%s')].carriedIn".formatted(type)).value(2.0));
        // Six working days are more than the five of the year, but within five plus the two carried in.
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY, MONDAY.plusDays(5), false)).andExpect(status().isCreated());
        call(POST, LEAVE, hr, leave(staffId, type, MONDAY.plusDays(7), MONDAY.plusDays(9), false))
                .andExpect(jsonPath("$.code").value("ALLOWANCE_EXCEEDED"));
    }

    @Test
    void aNewJoinerCarriesNothingForward() throws Exception {
        String type = read(call(POST, "/api/v1/hr/leave-types", admin,
                "{\"name\":\"N%s\",\"paid\":true,\"yearlyDays\":5,\"carryForwardDays\":3,\"active\":true}".formatted(code()))
                .andExpect(status().isCreated()), "$.id");
        jdbc.sql("insert into hr.work_profile (staff_id, joined_on) values (?::uuid, ?) on conflict (staff_id) do update set joined_on = excluded.joined_on")
                .params(staffId, MONDAY.minusDays(100)).update();
        call(GET, LEAVE + "/balances?staffId=" + staffId + "&day=" + MONDAY, hr).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.typeId == '%s')].carriedIn".formatted(type)).value(0));
    }

    @Test
    void decisionsAreMadeOnceAndNeverOnOnesOwnLeave() throws Exception {
        String type = leaveType(false, "null");
        String ownName = userAt(facility, "HR_MANAGER");
        String own = staff(ownName), ownHr = bearer(ownName);
        String mine = read(call(POST, LEAVE, ownHr, leave(own, type, MONDAY, MONDAY, false)), "$.id");
        call(POST, LEAVE + "/%s/decision".formatted(mine), ownHr, "{\"approve\":true}").andExpect(jsonPath("$.code").value("OWN_LEAVE"));
        call(POST, LEAVE + "/%s/decision".formatted(mine), hr, "{\"approve\":true}").andExpect(jsonPath("$.status").value("APPROVED"));
        call(POST, LEAVE + "/%s/decision".formatted(mine), hr, "{\"approve\":false}").andExpect(jsonPath("$.code").value("NOT_PENDING"));
        call(POST, LEAVE + "/%s/cancel".formatted(mine), ownHr).andExpect(jsonPath("$.code").value("OWN_LEAVE"));
        call(POST, LEAVE + "/%s/cancel".formatted(mine), hr).andExpect(jsonPath("$.status").value("CANCELLED"));
        call(GET, LEAVE + "?facilityId=" + facility, bearer(userAt(facility(), "HR_MANAGER"))).andExpect(status().isForbidden());
    }

    @Test
    void twoOverlappingRequestsAtOnceCannotBothBeSaved() throws Exception {
        String body = leave(staffId, leaveType(true, "null"), MONDAY, MONDAY, false);
        Callable<Integer> request = () -> call(POST, LEAVE, hr, body).andReturn().getResponse().getStatus();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.of(request, request));
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(201, 409);
        }
    }
}
