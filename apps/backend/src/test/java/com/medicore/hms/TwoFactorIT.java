package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TwoFactorIT extends IntegrationTest {

    /** An authenticator app, written independently of the server code. */
    static String totp(String base32, int stepsFromNow) throws Exception {
        long buffer = 0;
        int bits = 0;
        var key = new ByteArrayOutputStream();
        for (char c : base32.toCharArray()) {
            buffer = (buffer << 5) | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);
            bits += 5;
            if (bits >= 8) {
                key.write((int) (buffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key.toByteArray(), "HmacSHA1"));
        byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(Instant.now().getEpochSecond() / 30 + stepsFromNow).array());
        int offset = h[h.length - 1] & 0xf;
        return "%06d".formatted((ByteBuffer.wrap(h, offset, 4).getInt() & 0x7fffffff) % 1_000_000);
    }

    record Enrolled(String username, String secret, List<String> recoveryCodes) {}

    private Enrolled enrol(String... roles) throws Exception {
        String user = user(roles);
        String token = bearer(user);
        String secret = read(call(POST, "/api/v1/auth/2fa/setup", token, "{\"password\":\"%s\"}".formatted(PASSWORD))
                .andExpect(status().isOk()), "$.secret");
        String body = call(POST, "/api/v1/auth/2fa/enable", token, "{\"code\":\"%s\"}".formatted(totp(secret, 0)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new Enrolled(user, secret, JsonPath.read(body, "$.recoveryCodes"));
    }

    private ResultActions loginWith(String username, String code) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\",\"code\":\"%s\"}".formatted(username, PASSWORD, code)));
    }

    private UUID idOf(String username) {
        return jdbc.sql("select id from iam.user_account where username = ?").param(username).query(UUID.class).single();
    }

    @Test
    void signInNeedsACodeAndEachCodeWorksOnce() throws Exception {
        Enrolled e = enrol("NURSE");
        login(e.username(), PASSWORD).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("MFA_REQUIRED"));
        loginWith(e.username(), "000000x").andExpect(jsonPath("$.code").value("MFA_INVALID"));
        String code = totp(e.secret(), 1);
        loginWith(e.username(), code).andExpect(status().isOk());
        loginWith(e.username(), code).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("MFA_INVALID"));
    }

    @Test
    void aWrongPasswordNeverRevealsThatTwoFactorIsOn() throws Exception {
        Enrolled e = enrol("NURSE");
        login(e.username(), "wrong-password").andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void recoveryCodesWorkOnceEach() throws Exception {
        Enrolled e = enrol("NURSE");
        assertThat(e.recoveryCodes()).hasSize(10).doesNotHaveDuplicates();
        loginWith(e.username(), e.recoveryCodes().get(0)).andExpect(status().isOk());
        loginWith(e.username(), e.recoveryCodes().get(0)).andExpect(status().isUnauthorized());
        loginWith(e.username(), e.recoveryCodes().get(1)).andExpect(status().isOk());
        assertThat(jdbc.sql("select count(*) from iam.recovery_code where code_hash = ?")
                .param(e.recoveryCodes().get(2)).query(Long.class).single()).isZero(); // stored hashed
    }

    @Test
    void wrongCodesLockTheAccount() throws Exception {
        Enrolled e = enrol("NURSE");
        for (int i = 0; i < 5; i++) loginWith(e.username(), "nope");
        loginWith(e.username(), e.recoveryCodes().get(0)).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void theSecretIsStoredEncryptedAndSetupNeedsThePassword() throws Exception {
        Enrolled e = enrol("NURSE");
        assertThat(jdbc.sql("select totp_secret_enc from iam.user_account where username = ?").param(e.username())
                .query(String.class).single()).startsWith("v1:").doesNotContain(e.secret());
        call(POST, "/api/v1/auth/2fa/setup", bearer(user("NURSE")), "{\"password\":\"wrong-password\"}")
                .andExpect(jsonPath("$.code").value("WRONG_PASSWORD"));
    }

    @Test
    void enablingEndsOtherSessionsButNotThisOne() throws Exception {
        String user = user("NURSE");
        Cookie here = login(user, PASSWORD).andReturn().getResponse().getCookie("mc_refresh");
        Cookie elsewhere = login(user, PASSWORD).andReturn().getResponse().getCookie("mc_refresh");
        String token = bearer(user);
        String secret = read(call(POST, "/api/v1/auth/2fa/setup", token, "{\"password\":\"%s\"}".formatted(PASSWORD)), "$.secret");
        mvc.perform(post("/api/v1/auth/2fa/enable").cookie(here).header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"%s\"}".formatted(totp(secret, 0))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/refresh").cookie(elsewhere)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").cookie(here)).andExpect(status().isOk());
    }

    @Test
    void turningItOffNeedsPasswordAndCode() throws Exception {
        Enrolled e = enrol("NURSE");
        String token = "Bearer " + read(loginWith(e.username(), e.recoveryCodes().get(0)), "$.accessToken");
        call(POST, "/api/v1/auth/2fa/disable", token, "{\"password\":\"%s\",\"code\":\"nope\"}".formatted(PASSWORD))
                .andExpect(jsonPath("$.code").value("MFA_INVALID"));
        call(POST, "/api/v1/auth/2fa/disable", token,
                "{\"password\":\"%s\",\"code\":\"%s\"}".formatted(PASSWORD, e.recoveryCodes().get(1))).andExpect(status().isNoContent());
        login(e.username(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aPasswordResetDropsAnUnfinishedSetup() throws Exception {
        String user = user("NURSE");
        String token = bearer(user);
        String secret = read(call(POST, "/api/v1/auth/2fa/setup", token, "{\"password\":\"%s\"}".formatted(PASSWORD)), "$.secret");
        call(POST, "/api/v1/admin/users/%s/reset-password".formatted(idOf(user)), bearer(user("SUPER_ADMIN")))
                .andExpect(status().isOk());
        // The access token issued before the reset still works for a few minutes; it must not be able to finish.
        call(POST, "/api/v1/auth/2fa/enable", token, "{\"code\":\"%s\"}".formatted(totp(secret, 0)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void changingThePasswordDropsAnUnfinishedSetup() throws Exception {
        String user = user("NURSE");
        String token = bearer(user);
        String secret = read(call(POST, "/api/v1/auth/2fa/setup", token, "{\"password\":\"%s\"}".formatted(PASSWORD)), "$.secret");
        call(POST, "/api/v1/auth/password", token,
                "{\"currentPassword\":\"%s\",\"newPassword\":\"Another-Horse-77\"}".formatted(PASSWORD)).andExpect(status().isOk());
        call(POST, "/api/v1/auth/2fa/enable", token, "{\"code\":\"%s\"}".formatted(totp(secret, 0)))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void anAdministratorCanResetALostDevice() throws Exception {
        Enrolled e = enrol("NURSE");
        String path = "/api/v1/admin/users/%s/reset-2fa".formatted(idOf(e.username()));
        call(POST, path, bearer(user("NURSE"))).andExpect(status().isForbidden());
        call(POST, path, bearer(user("SUPER_ADMIN"))).andExpect(status().isNoContent());
        login(e.username(), PASSWORD).andExpect(status().isOk());
        call(GET, "/api/v1/auth/me", bearer(e.username())).andExpect(jsonPath("$.twoFactorEnabled").value(false));
    }
}
