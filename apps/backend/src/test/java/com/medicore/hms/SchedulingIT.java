package com.medicore.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SchedulingIT extends IntegrationTest {

    private String reception;
    private String doctorId;
    private String patientId;
    private final LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(1);

    @BeforeEach
    void setUp() throws Exception {
        UUID facility = facility();
        String admin = bearer(user("HOSPITAL_ADMIN"));
        doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Test","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(UUID.randomUUID().toString().substring(0, 8).toUpperCase(), facility)), "$.id");
        String sessions = String.join(",", java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(d -> "{\"dayOfWeek\":%d,\"startTime\":\"09:00\",\"endTime\":\"13:00\",\"slotMinutes\":15}".formatted(d)).toList());
        call(PUT, "/api/v1/doctors/%s/availability".formatted(doctorId), admin, "[" + sessions + "]").andExpect(status().isOk());

        reception = bearer(user("RECEPTIONIST"));
        patientId = read(call(POST, "/api/v1/patients", reception,
                patientJson(facility, "Queue", "9" + String.valueOf(System.nanoTime()).substring(4, 13), null)), "$.id");
    }

    private String firstSlot() throws Exception {
        return read(call(GET, "/api/v1/doctors/%s/slots?date=%s".formatted(doctorId, tomorrow), reception, null)
                .andExpect(status().isOk()), "$[0].startAt");
    }

    private String booking(String startAt) {
        return "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"startAt\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId, startAt);
    }

    @Test
    void aSlotCannotBeBookedTwice() throws Exception {
        String slot = firstSlot();
        String id = read(call(POST, "/api/v1/appointments", reception, booking(slot)).andExpect(status().isCreated()), "$.id");
        call(POST, "/api/v1/appointments", reception, booking(slot))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SLOT_UNAVAILABLE"))
                .andExpect(jsonPath("$.alternatives[0].available").value(true));
        call(POST, "/api/v1/appointments/%s/check-in".formatted(id), reception, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_TODAY"));
    }

    @Test
    void concurrentBookingsOfOneSlotHaveExactlyOneWinner() throws Exception {
        String slot = firstSlot();
        Callable<Integer> attempt = () -> call(POST, "/api/v1/appointments", reception, booking(slot)).andReturn().getResponse().getStatus();
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Integer> results = pool.invokeAll(java.util.Collections.nCopies(6, attempt)).stream().map(f -> {
                try { return f.get(); } catch (Exception e) { throw new IllegalStateException(e); }
            }).toList();
            assertThat(results).containsOnly(201, 409).filteredOn(s -> s == 201).hasSize(1);
        }
    }

    @Test
    void walkInsGetSequentialTokensAndTheQueueFollowsItsStateMachine() throws Exception {
        String walkIn = "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId);
        call(POST, "/api/v1/appointments/walk-in", reception, walkIn).andExpect(jsonPath("$.tokenNumber").value(1));
        call(POST, "/api/v1/appointments/walk-in", reception, walkIn).andExpect(jsonPath("$.tokenNumber").value(2));

        var queue = call(GET, "/api/v1/doctors/%s/queue".formatted(doctorId), reception, null).andExpect(jsonPath("$.length()").value(2));
        String token = read(queue, "$[0].id");
        call(POST, "/api/v1/queue/%s/serve".formatted(token), reception, null).andExpect(status().isConflict());
        call(POST, "/api/v1/queue/%s/call".formatted(token), reception, null).andExpect(jsonPath("$.status").value("CALLED"));
        call(POST, "/api/v1/queue/%s/serve".formatted(token), reception, null).andExpect(jsonPath("$.status").value("SERVED"));
        call(GET, "/api/v1/appointments?doctorId=" + doctorId, reception, null)
                .andExpect(jsonPath("$[?(@.tokenNumber == 1)].status").value("COMPLETED"));
    }
}
