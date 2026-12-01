package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** What a fresh installation does: no SMS sign-in and no demo payments until they are switched on. */
@TestPropertySource(properties = {"medicore.integrations.demo-payments=false", "medicore.portal.sms-sign-in=false"})
class PortalDefaultsIT extends IntegrationTest {

    @Test
    void smsSignInIsOffUnlessSwitchedOn() throws Exception {
        mvc.perform(post("/api/v1/portal/sms-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mrn\":\"MC-26-00000001\",\"phone\":\"9876543210\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SMS_SIGN_IN_OFF"));
    }
}
