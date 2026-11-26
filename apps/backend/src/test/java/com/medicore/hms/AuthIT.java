package com.medicore.hms;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthIT extends IntegrationTest {

    @Test
    void loginReturnsTokenWithPermissions() throws Exception {
        String user = user("HOSPITAL_ADMIN");
        mvc.perform(get("/api/v1/auth/me").header("Authorization", bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles").value(hasItem("HOSPITAL_ADMIN")))
                .andExpect(jsonPath("$.permissions").value(hasItem("org.manage")));
    }

    @Test
    void wrongPasswordGivesProblemDetailsWithoutLeakingWhichPartWasWrong() throws Exception {
        login(user(), "wrong-password").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.requestId").exists());
        login("no-such-user", "wrong-password").andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void refreshRotatesAndReuseRevokesTheWholeSession() throws Exception {
        String user = user("NURSE");
        Cookie first = login(user, PASSWORD).andReturn().getResponse().getCookie("mc_refresh");

        Cookie second = mvc.perform(post("/api/v1/auth/refresh").cookie(first))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("mc_refresh");

        mvc.perform(post("/api/v1/auth/refresh").cookie(first)) // stolen copy replayed
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").cookie(second)) // legitimate holder is logged out too
                .andExpect(status().isUnauthorized());
        org.assertj.core.api.Assertions.assertThat(jdbc.sql(
                "select count(*) from audit.audit_log where action = 'REFRESH_TOKEN_REUSE'").query(Long.class).single()).isPositive();
    }

    @Test
    void accountLocksAfterRepeatedFailures() throws Exception {
        String user = user("CASHIER");
        for (int i = 0; i < 5; i++) login(user, "wrong-password");
        // Even the right password is refused, with the same answer as a wrong one (no username enumeration).
        login(user, PASSWORD).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void protectedEndpointsRequireAToken() throws Exception {
        mvc.perform(get("/api/v1/org/facilities"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }
}
