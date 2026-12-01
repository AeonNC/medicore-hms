package com.medicore.hms;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MyWorkIT extends WorkforceTest {

    private static final String MY = "/api/v1/my-work";

    @Test
    void staffSeeOnlyPublishedShiftsAndOnlyTheirOwnLeave() throws Exception {
        LocalDate tomorrow = LocalDate.now(ZONE).plusDays(1);
        call(POST, "/api/v1/hr/roster", hr, roster(staffId, shift("09:00", "17:00"), tomorrow)).andExpect(status().isCreated());
        call(GET, MY, nurse).andExpect(status().isOk()).andExpect(jsonPath("$.shifts.length()").value(0));
        call(POST, "/api/v1/hr/roster/publish", hr, "{\"facilityId\":\"%s\",\"from\":\"%s\",\"to\":\"%s\"}"
                .formatted(facility, tomorrow, tomorrow)).andExpect(status().isOk());
        call(GET, MY, nurse).andExpect(jsonPath("$.shifts.length()").value(1));

        String type = leaveType(true, "null");
        String other = staff(null);
        LocalDate june = LocalDate.of(2028, 6, 5);
        String theirs = read(call(POST, "/api/v1/hr/leave", hr, leave(other, type, june, june, false))
                .andExpect(status().isCreated()), "$.id");
        call(POST, MY + "/leave/%s/cancel".formatted(theirs), nurse).andExpect(status().isNotFound());
        // A staff id in the body is ignored: the request is always for the signed-in person.
        String mine = read(call(POST, MY + "/leave", nurse, leave(other, type, june.plusDays(1), june.plusDays(1), false))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.staffId").value(staffId)), "$.id");
        call(GET, MY, nurse).andExpect(jsonPath("$.leave.length()").value(1));
        call(POST, MY + "/leave/%s/cancel".formatted(mine), nurse).andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void selfMarkingIsOnlyForDailyMarkingAndOncePerDay() throws Exception {
        call(POST, MY + "/present", nurse).andExpect(jsonPath("$.code").value("SELF_MARK_NOT_USED"));
        jdbc.sql("insert into hr.attendance_method (facility_id, effective_from, method) values (?, '2000-01-01', 'DAILY')")
                .param(facility).update();
        call(POST, MY + "/present", nurse).andExpect(status().isOk()).andExpect(jsonPath("$.todayMark").value("PRESENT"));
        call(POST, MY + "/present", nurse).andExpect(jsonPath("$.code").value("ALREADY_MARKED"));
    }

    @Test
    void aLoginWithoutAStaffRecordOrWithSetUpPendingGetsNothing() throws Exception {
        call(GET, MY, bearer(user("CASHIER"))).andExpect(jsonPath("$.code").value("NO_STAFF_RECORD"));
        jdbc.sql("update iam.user_account set must_change_password = true where username = ?").param(nurseName).update();
        call(GET, MY, bearer(nurseName)).andExpect(status().isForbidden());
    }
}
