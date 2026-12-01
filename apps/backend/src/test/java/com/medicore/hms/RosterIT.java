package com.medicore.hms;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RosterIT extends WorkforceTest {

    private static final String HR = "/api/v1/hr";
    private static final LocalDate MONDAY = LocalDate.of(2028, 6, 5);

    private String week() {
        return HR + "/roster?facilityId=%s&from=%s&to=%s".formatted(facility, MONDAY, MONDAY.plusDays(6));
    }

    private String publish() {
        return "{\"facilityId\":\"%s\",\"from\":\"%s\",\"to\":\"%s\"}".formatted(facility, MONDAY, MONDAY.plusDays(6));
    }

    @Test
    void oneCannotWorkTwoShiftsAtOnceEvenOvernight() throws Exception {
        String night = shift("20:00", "08:00"), early = shift("06:00", "14:00"), day = shift("09:00", "17:00");
        call(POST, HR + "/roster", hr, roster(staffId, night, MONDAY)).andExpect(status().isCreated());
        call(POST, HR + "/roster", hr, roster(staffId, early, MONDAY.plusDays(1))).andExpect(jsonPath("$.code").value("SHIFT_CLASH"));
        call(POST, HR + "/roster", hr, roster(staffId, day, MONDAY.plusDays(1))).andExpect(status().isCreated());
        call(GET, week(), hr).andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].published").value(false));
        call(POST, HR + "/roster/publish", hr, publish()).andExpect(status().isOk());
        call(GET, week(), hr).andExpect(jsonPath("$[0].published").value(true)).andExpect(jsonPath("$[1].published").value(true));
    }

    @Test
    void rosterIsLimitedToTheGrantsFacilityAndLockedMonthsStayAsTheyWere() throws Exception {
        String day = shift("09:00", "17:00");
        String elsewhere = bearer(userAt(facility(), "HR_MANAGER"));
        call(GET, week(), elsewhere).andExpect(status().isForbidden());
        call(POST, HR + "/roster", elsewhere, roster(staffId, day, MONDAY)).andExpect(status().isForbidden());
        call(POST, HR + "/roster", nurse, roster(staffId, day, MONDAY)).andExpect(status().isForbidden());
        jdbc.sql("insert into hr.locked_month (facility_id, month, method) values (?, '2028-06-01', 'ROSTER')").param(facility).update();
        call(POST, HR + "/roster", hr, roster(staffId, day, MONDAY)).andExpect(jsonPath("$.code").value("MONTH_LOCKED"));
    }

    @Test
    void workProfileLimitsRosteringAndNobodyEditsTheirOwn() throws Exception {
        call(PUT, HR + "/profiles/" + staffId, hr, "{\"weeklyOff\":[6,7],\"joinedOn\":\"2028-06-06\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.weeklyOff.length()").value(2));
        call(POST, HR + "/roster", hr, roster(staffId, shift("09:00", "17:00"), MONDAY))
                .andExpect(jsonPath("$.code").value("NOT_EMPLOYED"));
        String ownName = userAt(facility, "HR_MANAGER");
        String own = staff(ownName);
        call(PUT, HR + "/profiles/" + own, bearer(ownName), "{\"weeklyOff\":[]}").andExpect(jsonPath("$.code").value("OWN_RECORD"));
    }

    @Test
    void nobodyRemovesTheirOwnPastShift() throws Exception {
        String ownName = userAt(facility, "HR_MANAGER");
        String own = staff(ownName);
        String entry = read(call(POST, HR + "/roster", hr, roster(own, shift("09:00", "17:00"), pastMonday()))
                .andExpect(status().isCreated()), "$.id");
        // Under roster plus exceptions, removing it would remove the deduction for an absence.
        call(DELETE, HR + "/roster/" + entry, bearer(ownName)).andExpect(jsonPath("$.code").value("OWN_RECORD"));
        call(DELETE, HR + "/roster/" + entry, hr).andExpect(status().isNoContent());
    }

    @Test
    void aWeekCrossingAFinalisedMonthStillPublishesItsOpenDays() throws Exception {
        String day = shift("09:00", "17:00");
        LocalDate lastOfJune = LocalDate.of(2028, 6, 30), firstOfJuly = lastOfJune.plusDays(1);
        call(POST, HR + "/roster", hr, roster(staffId, day, lastOfJune)).andExpect(status().isCreated());
        call(POST, HR + "/roster", hr, roster(staffId, day, firstOfJuly)).andExpect(status().isCreated());
        jdbc.sql("insert into hr.locked_month (facility_id, month, method) values (?, '2028-06-01', 'ROSTER')").param(facility).update();
        call(POST, HR + "/roster/publish", hr, "{\"facilityId\":\"%s\",\"from\":\"%s\",\"to\":\"%s\"}"
                .formatted(facility, lastOfJune, firstOfJuly)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].published").value(false)).andExpect(jsonPath("$[1].published").value(true));
    }

    @Test
    void holidaysAreListedPerFacility() throws Exception {
        String id = read(call(POST, HR + "/holidays", hr, "{\"facilityId\":\"%s\",\"day\":\"2028-06-07\",\"name\":\"Founders\"}"
                .formatted(facility)).andExpect(status().isCreated()), "$.id");
        call(GET, HR + "/holidays?facilityId=" + facility, hr).andExpect(jsonPath("$[0].name").value("Founders"));
        call(DELETE, HR + "/holidays/" + id, hr).andExpect(status().isNoContent());
        call(GET, HR + "/holidays?facilityId=" + facility, hr).andExpect(jsonPath("$.length()").value(0));
    }
}
