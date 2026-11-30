package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.hamcrest.Matchers.empty;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = "medicore.auth.require-two-factor-for-privileged=true")
class MandatoryTwoFactorIT extends IntegrationTest {

    @Test
    void privilegedUsersHaveNoPermissionsUntilTheyEnrol() throws Exception {
        String token = bearer(user("HOSPITAL_ADMIN"));
        call(GET, "/api/v1/auth/me", token).andExpect(jsonPath("$.setupRequired").value("TWO_FACTOR"))
                .andExpect(jsonPath("$.permissions").value(empty()));
        call(GET, "/api/v1/admin/users", token).andExpect(status().isForbidden());

        String secret = read(call(POST, "/api/v1/auth/2fa/setup", token, "{\"password\":\"%s\"}".formatted(PASSWORD)), "$.secret");
        call(POST, "/api/v1/auth/2fa/enable", token, "{\"code\":\"%s\"}".formatted(TwoFactorIT.totp(secret, 0)))
                .andExpect(status().isOk());
        call(POST, "/api/v1/auth/2fa/disable", token,
                "{\"password\":\"%s\",\"code\":\"%s\"}".formatted(PASSWORD, TwoFactorIT.totp(secret, 1)))
                .andExpect(jsonPath("$.code").value("MFA_MANDATORY"));
    }

    @Test
    void otherUsersAreNotForced() throws Exception {
        call(GET, "/api/v1/auth/me", bearer(user("NURSE"))).andExpect(jsonPath("$.setupRequired").doesNotExist())
                .andExpect(jsonPath("$.permissions").isNotEmpty());
    }
}
