package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Stage 14: what the public website may send without signing in, and who may read it. */
class WebsiteIT extends IntegrationTest {

    private static final String REQUESTS = "/api/v1/public/appointment-requests";

    /** Each test uses its own network address, as the limits are per address. */
    private final String address = "10.%d.%d.%d".formatted(rnd(), rnd(), rnd());

    private static int rnd() {
        return (int) (Math.random() * 250) + 1;
    }

    private ResultActions send(String path, String body) throws Exception {
        return mvc.perform(post(path).with(r -> { r.setRemoteAddr(address); return r; })
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String request(String name, String phone, String extra) {
        return "{\"name\":\"%s\",\"phone\":\"%s\",\"consent\":true,\"noticeVersion\":\"web-1\"%s}".formatted(name, phone, extra);
    }

    private long count(String name) {
        return jdbc.sql("select count(*) from website.appointment_request where name = ?").param(name).query(Long.class).single();
    }

    @Test
    void aVisitorCanAskAndReceptionSeesItWithTheSecretsEncryptedAtRest() throws Exception {
        String name = "Visitor " + UUID.randomUUID();
        send(REQUESTS, request(name, "9876543210", ",\"message\":\"Knee pain\",\"service\":\"Outpatients\""))
                .andExpect(status().isAccepted()).andExpect(content().string(""));
        assertThat(jdbc.sql("select phone_enc || message_enc from website.appointment_request where name = ?").param(name)
                .query(String.class).single()).doesNotContain("9876543210").doesNotContain("Knee");

        String reception = bearer(user("RECEPTIONIST"));
        String id = read(call(GET, "/api/v1/website/requests", reception).andExpect(status().isOk()),
                "$[?(@.name == '%s')].id".formatted(name)).replaceAll("[\\[\\]\"]", "");
        call(GET, "/api/v1/website/requests", reception)
                .andExpect(jsonPath("$[?(@.name == '%s')].phone".formatted(name)).value("9876543210"));
        call(POST, "/api/v1/website/requests/%s/status".formatted(id), reception, "{\"status\":\"CONTACTED\"}")
                .andExpect(jsonPath("$.status").value("CONTACTED"));
        call(GET, "/api/v1/website/requests", bearer(user("CASHIER"))).andExpect(status().isForbidden());
        // Requests belong to no facility: only hospital-wide staff read them.
        call(GET, "/api/v1/website/requests", bearer(userAt(facility(), "RECEPTIONIST"))).andExpect(status().isForbidden());
    }

    @Test
    void requestsWithoutConsentOrWithBadValuesAreRefused() throws Exception {
        String name = "Refused " + UUID.randomUUID();
        send(REQUESTS, "{\"name\":\"%s\",\"phone\":\"9876543210\",\"consent\":false,\"noticeVersion\":\"web-1\"}".formatted(name))
                .andExpect(status().isBadRequest());
        send(REQUESTS, request(name, "12ab", "")).andExpect(status().isBadRequest());
        send(REQUESTS, request(name, "9876543210", ",\"preferredDate\":\"%s\"".formatted(LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(1))))
                .andExpect(jsonPath("$.code").value("PAST_DATE"));
        assertThat(count(name)).isZero();
    }

    @Test
    void robotsAreDroppedQuietlyAndOneAddressCannotFlood() throws Exception {
        String robot = "Robot " + UUID.randomUUID();
        send(REQUESTS, request(robot, "9876543210", ",\"website\":\"http://spam.example\"")).andExpect(status().isAccepted());
        assertThat(count(robot)).isZero();

        String name = "Often " + UUID.randomUUID();
        for (int i = 0; i < 4; i++) send(REQUESTS, request(name, "9876543210", "")).andExpect(status().isAccepted());
        send(REQUESTS, request(name, "9876543210", "")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
        assertThat(count(name)).isEqualTo(4);
    }

    @Test
    void onlyKnownPagesAndEventsAreCounted() throws Exception {
        String events = "/api/v1/public/events";
        String total = "select coalesce(sum(total), 0) from website.daily_count where page = '/services/' and event = 'PAGE_VIEW'";
        long before = jdbc.sql(total).query(Long.class).single();
        send(events, "{\"event\":\"PAGE_VIEW\",\"page\":\"/services/\"}").andExpect(status().isNoContent());
        assertThat(jdbc.sql(total).query(Long.class).single()).isEqualTo(before + 1);
        send(events, "{\"event\":\"PAGE_VIEW\",\"page\":\"/patients/Asha\"}").andExpect(status().isBadRequest());
        send(events, "{\"event\":\"Called 9876543210\",\"page\":\"/\"}").andExpect(status().isBadRequest());
        call(GET, "/api/v1/website/counts", bearer(user("SUPER_ADMIN"))).andExpect(status().isOk());
    }
}
