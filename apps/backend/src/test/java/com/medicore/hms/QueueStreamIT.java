package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Open queue screens are told that a queue changed; the message carries nothing about anyone. */
class QueueStreamIT extends IntegrationTest {

    @Test
    void aWalkInTellsOpenScreensAndOnlyThoseAllowedMayListen() throws Exception {
        UUID facility = facility();
        String admin = bearer(user("SUPER_ADMIN"));
        String doctorId = read(call(POST, "/api/v1/staff", admin, """
                {"employeeCode":"D%s","fullName":"Dr Stream","staffType":"DOCTOR","facilityId":"%s","active":true}"""
                .formatted(UUID.randomUUID().toString().substring(0, 8).toUpperCase(), facility)), "$.id");
        String patientId = read(call(POST, "/api/v1/patients", admin, patientJson(facility, "Stream", phone(), null)), "$.id");
        String url = "/api/v1/doctors/%s/queue/stream".formatted(doctorId);

        mvc.perform(MockMvcRequestBuilders.get(url).header("Authorization", bearer(userAt(facility(), "RECEPTIONIST"))))
                .andExpect(status().isForbidden());
        mvc.perform(MockMvcRequestBuilders.get(url).header("Authorization", bearer(user("CASHIER"))))
                .andExpect(status().isForbidden());

        MockHttpServletResponse stream = mvc.perform(MockMvcRequestBuilders.get(url)
                        .header("Authorization", bearer(userAt(facility, "RECEPTIONIST"))))
                .andExpect(request().asyncStarted()).andReturn().getResponse();
        assertThat(stream.getContentAsString()).doesNotContain("changed");
        call(POST, "/api/v1/appointments/walk-in", admin,
                "{\"patientId\":\"%s\",\"doctorId\":\"%s\",\"type\":\"NEW\"}".formatted(patientId, doctorId))
                .andExpect(status().isCreated());

        for (int i = 0; i < 50 && !stream.getContentAsString().contains("changed"); i++) Thread.sleep(100);
        assertThat(stream.getContentAsString()).contains("data: changed").doesNotContain("Stream").doesNotContain(patientId);
    }
}
