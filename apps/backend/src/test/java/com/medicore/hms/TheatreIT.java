package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TheatreIT extends IntegrationTest {

    private static final String BASE = "/api/v1/theatre";
    private static final Instant TEN = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS).plus(10, ChronoUnit.HOURS);

    private UUID facility;
    private String admin, doctor, nurse, coordinator, surgeon, otherSurgeon, theatre, otherTheatre, patientId, encounter;

    private static String code() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String surgeon() throws Exception {
        return read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Knife","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(code(), facility)).andExpect(status().isCreated()), "$.id");
    }

    private String theatre() throws Exception {
        return read(call(POST, BASE + "/theatres", coordinator,
                "{\"facilityId\":\"%s\",\"code\":\"OT%s\",\"name\":\"Theatre\"}".formatted(facility, code().substring(0, 4)))
                .andExpect(status().isCreated()), "$.id");
    }

    private String openVisit() throws Exception {
        patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Ot" + code(), phone(), null)), "$.id");
        String appointment = read(call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, surgeon)), "$.id");
        return read(call(GET, "/api/v1/appointments/%s/encounter".formatted(appointment), admin), "$.id");
    }

    private String body(String visit, String room, String who, Instant start, int minutes, String extra) {
        return """
                {"encounterId":"%s","theatreId":"%s","surgeonId":"%s","anaesthetist":"Dr Gas","procedureName":"Appendicectomy",
                 "urgency":"ELECTIVE","start":"%s","minutes":%d%s}""".formatted(visit, room, who, start, minutes, extra);
    }

    private ResultActions book(String room, String who, Instant start, int minutes) throws Exception {
        return call(POST, BASE + "/surgeries", coordinator, body(encounter, room, who, start, minutes, ""));
    }

    private String booked() throws Exception {
        return read(book(theatre, surgeon, TEN, 60).andExpect(status().isCreated()), "$.id");
    }

    private ResultActions step(String surgery, String action, String who, String json) throws Exception {
        return call(POST, BASE + "/surgeries/%s/%s".formatted(surgery, action), who, json);
    }

    private ResultActions checklist(String surgery, String stage) throws Exception {
        String all = call(GET, BASE + "/checklists", nurse).andReturn().getResponse().getContentAsString();
        List<String> items = JsonPath.read(all, "$.%s".formatted(stage));
        return step(surgery, "checklist", nurse, "{\"stage\":\"%s\",\"confirmed\":[\"%s\"]}".formatted(stage, String.join("\",\"", items)));
    }

    private void note(String surgery, String kind, String text) throws Exception {
        step(surgery, "notes", doctor, "{\"kind\":\"%s\",\"text\":\"%s\"}".formatted(kind, text)).andExpect(status().isOk());
    }

    @BeforeEach
    void setUp() throws Exception {
        facility = facility();
        admin = bearer(user("SUPER_ADMIN"));
        doctor = bearer(user("DOCTOR"));
        nurse = bearer(user("NURSE"));
        coordinator = bearer(user("OT_COORDINATOR"));
        surgeon = surgeon();
        otherSurgeon = surgeon();
        theatre = theatre();
        otherTheatre = theatre();
        encounter = openVisit();
    }

    @Test
    void aTheatreAndASurgeonCannotBeDoubleBooked() throws Exception {
        book(theatre, surgeon, TEN, 60).andExpect(status().isCreated()).andExpect(jsonPath("$.surgeryNumber").value(startsWith("OT/")));
        book(theatre, otherSurgeon, TEN.plusSeconds(1800), 60).andExpect(jsonPath("$.code").value("THEATRE_BUSY"));
        book(otherTheatre, surgeon, TEN.plusSeconds(1800), 60).andExpect(jsonPath("$.code").value("SURGEON_BUSY"));
        book(theatre, surgeon, TEN.plusSeconds(3600), 60).andExpect(status().isCreated()); // back to back is fine
        call(GET, BASE + "/surgeries?facilityId=%s&date=%s".formatted(facility, TEN.toString().substring(0, 10)), nurse)
                .andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void ofSimultaneousBookingsOnlyOneSucceeds() throws Exception {
        List<CompletableFuture<Integer>> attempts = Stream.generate(() -> CompletableFuture.supplyAsync(() -> {
            try {
                return book(theatre, surgeon, TEN, 60).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        })).limit(6).toList();
        List<Integer> statuses = attempts.stream().map(CompletableFuture::join).toList();
        assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(5);
    }

    @Test
    void cancellingOrMovingABookingFreesItsSlot() throws Exception {
        String first = booked();
        call(PUT, BASE + "/surgeries/%s/slot".formatted(first), coordinator,
                "{\"theatreId\":\"%s\",\"start\":\"%s\",\"minutes\":60}".formatted(theatre, TEN.plusSeconds(7200)))
                .andExpect(status().isOk());
        String second = booked();
        step(second, "cancel", coordinator, "{\"reason\":\"Patient unwell\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        booked();
    }

    @Test
    void anOperationNeedsItsChecklistsAndNotes() throws Exception {
        String surgery = booked();
        step(surgery, "start", doctor, null).andExpect(jsonPath("$.code").value("CHECKLIST_INCOMPLETE"));
        step(surgery, "checklist", nurse, "{\"stage\":\"PREOP\",\"confirmed\":[\"Consent signed\"]}")
                .andExpect(jsonPath("$.code").value("CHECKLIST_INCOMPLETE"));
        checklist(surgery, "PREOP").andExpect(status().isOk());
        checklist(surgery, "PREOP").andExpect(jsonPath("$.code").value("INVALID_STATE")); // recorded once
        checklist(surgery, "SIGN_OUT").andExpect(jsonPath("$.code").value("INVALID_STATE")); // not before starting
        checklist(surgery, "SIGN_IN");
        step(surgery, "start", doctor, null).andExpect(jsonPath("$.code").value("CHECKLIST_INCOMPLETE"));
        checklist(surgery, "TIME_OUT");
        step(surgery, "start", doctor, null).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        step(surgery, "finish", doctor, null).andExpect(jsonPath("$.code").value("CHECKLIST_INCOMPLETE"));
        checklist(surgery, "SIGN_OUT").andExpect(status().isOk());
        step(surgery, "finish", doctor, null).andExpect(jsonPath("$.code").value("NOTE_REQUIRED"));
        note(surgery, "OPERATION", "Appendix removed");
        step(surgery, "finish", doctor, null).andExpect(jsonPath("$.code").value("NOTE_REQUIRED"));
        note(surgery, "ANAESTHESIA", "General anaesthesia, uneventful");
        step(surgery, "finish", doctor, null).andExpect(jsonPath("$.status").value("RECOVERY"));
        note(surgery, "OPERATION", "Appendix removed; drain left in");
        step(surgery, "complete", doctor, null).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.notes.length()").value(3)).andExpect(jsonPath("$.checklists.length()").value(4));
        step(surgery, "cancel", coordinator, "{\"reason\":\"x\"}").andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void aChosenTariffIsBilledWhenTheOperationFinishes() throws Exception {
        String tariff = read(call(POST, "/api/v1/tariffs", admin,
                "{\"code\":\"T-%s\",\"name\":\"Surgery fee\",\"category\":\"PROCEDURE\",\"price\":9000,\"gstRate\":0}".formatted(code())), "$.id");
        String surgery = read(call(POST, BASE + "/surgeries", coordinator,
                body(encounter, theatre, surgeon, TEN, 60, ",\"tariffId\":\"" + tariff + "\"")), "$.id");
        checklist(surgery, "PREOP");
        checklist(surgery, "SIGN_IN");
        checklist(surgery, "TIME_OUT");
        step(surgery, "start", doctor, null);
        checklist(surgery, "SIGN_OUT");
        note(surgery, "OPERATION", "Done");
        note(surgery, "ANAESTHESIA", "Done");
        step(surgery, "finish", doctor, null).andExpect(status().isOk());
        call(GET, "/api/v1/bills?patientId=" + patientId, admin).andExpect(jsonPath("$[?(@.total == 9000)]").isNotEmpty());
    }

    @Test
    void rolesFacilityAndRestrictedRecordsApply() throws Exception {
        String surgery = booked();
        call(POST, BASE + "/surgeries", nurse, body(encounter, otherTheatre, otherSurgeon, TEN, 60, "")).andExpect(status().isForbidden());
        step(surgery, "start", nurse, null).andExpect(status().isForbidden());
        String there = bearer(userAt(facility(), "OT_COORDINATOR"));
        call(GET, BASE + "/surgeries/" + surgery, there).andExpect(status().isForbidden());
        call(POST, BASE + "/surgeries", there, body(encounter, theatre, surgeon, TEN.plusSeconds(86400), 60, ""))
                .andExpect(status().isForbidden());
        jdbc.sql("update patient.patient set restricted = true where id = ?::uuid").param(patientId).update();
        call(GET, BASE + "/surgeries/" + surgery, nurse).andExpect(jsonPath("$.code").value("BREAK_GLASS_REQUIRED"));
        call(GET, BASE + "/surgeries?facilityId=%s&date=%s".formatted(facility, TEN.toString().substring(0, 10)), nurse)
                .andExpect(jsonPath("$[0].procedureName").value("Restricted"));
    }
}
