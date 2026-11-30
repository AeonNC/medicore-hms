package com.medicore.hms;

import com.medicore.hms.identity.WitnessVerifier;
import com.medicore.hms.platform.ApiException;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.empty;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PasswordIT extends IntegrationTest {

    @Autowired WitnessVerifier witness;

    static final String NEW = "Another-Horse-77";

    private static String change(String current, String next) {
        return "{\"currentPassword\":\"%s\",\"newPassword\":\"%s\"}".formatted(current, next);
    }

    private UUID idOf(String username) {
        return jdbc.sql("select id from iam.user_account where username = ?").param(username).query(UUID.class).single();
    }

    private Cookie session(String username) throws Exception {
        return login(username, PASSWORD).andReturn().getResponse().getCookie("mc_refresh");
    }

    @Test
    void changingThePasswordReplacesItAndEndsOtherSessions() throws Exception {
        String user = user("NURSE");
        Cookie elsewhere = session(user);

        Cookie fresh = call(POST, "/api/v1/auth/password", bearer(user), change(PASSWORD, NEW))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").exists())
                .andReturn().getResponse().getCookie("mc_refresh");

        mvc.perform(post("/api/v1/auth/refresh").cookie(elsewhere)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").cookie(fresh)).andExpect(status().isOk());
        login(user, PASSWORD).andExpect(status().isUnauthorized());
        login(user, NEW).andExpect(status().isOk());
    }

    @Test
    void wrongCurrentPasswordIsRefusedAndCountsTowardsLockout() throws Exception {
        String user = user("NURSE");
        String token = bearer(user);
        for (int i = 0; i < 5; i++) {
            call(POST, "/api/v1/auth/password", token, change("wrong-password-1", NEW))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("WRONG_PASSWORD"));
        }
        login(user, PASSWORD).andExpect(status().isUnauthorized());
        call(POST, "/api/v1/auth/password", token, change(PASSWORD, NEW)).andExpect(status().isBadRequest());
    }

    @Test
    void newPasswordMustBeLongAndDifferent() throws Exception {
        String token = bearer(user("NURSE"));
        call(POST, "/api/v1/auth/password", token, change(PASSWORD, "short")).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        call(POST, "/api/v1/auth/password", token, change(PASSWORD, PASSWORD)).andExpect(jsonPath("$.code").value("PASSWORD_UNCHANGED"));
    }

    @Test
    void temporaryPasswordGivesNoPermissionsUntilItIsChanged() throws Exception {
        String admin = bearer(user("SUPER_ADMIN"));
        String user = user("HOSPITAL_ADMIN");
        Cookie old = session(user);

        String temporary = read(call(POST, "/api/v1/admin/users/%s/reset-password".formatted(idOf(user)), admin)
                .andExpect(status().isOk()), "$.temporaryPassword");
        assertThat(temporary).hasSizeGreaterThanOrEqualTo(16);
        mvc.perform(post("/api/v1/auth/refresh").cookie(old)).andExpect(status().isUnauthorized());
        login(user, PASSWORD).andExpect(status().isUnauthorized());

        String restricted = "Bearer " + read(login(user, temporary).andExpect(status().isOk()), "$.accessToken");
        call(GET, "/api/v1/auth/me", restricted).andExpect(jsonPath("$.setupRequired").value("PASSWORD"))
                .andExpect(jsonPath("$.permissions").value(empty()));
        call(GET, "/api/v1/admin/users", restricted).andExpect(status().isForbidden());

        String after = "Bearer " + read(call(POST, "/api/v1/auth/password", restricted, change(temporary, NEW))
                .andExpect(status().isOk()), "$.accessToken");
        call(GET, "/api/v1/admin/users", after).andExpect(status().isOk());
    }

    @Test
    void resettingAPasswordAlsoUnlocksTheAccount() throws Exception {
        String admin = bearer(user("SUPER_ADMIN"));
        String user = user("CASHIER");
        for (int i = 0; i < 5; i++) login(user, "wrong-password");
        String temporary = read(call(POST, "/api/v1/admin/users/%s/reset-password".formatted(idOf(user)), admin), "$.temporaryPassword");
        login(user, temporary).andExpect(status().isOk());
    }

    @Test
    void resetIsLimitedToThoseWhoMayAdministerTheUser() throws Exception {
        String hrName = user("HR_MANAGER");
        String hr = bearer(hrName);
        String path = "/api/v1/admin/users/%s/reset-password";
        call(POST, path.formatted(idOf(user("NURSE"))), bearer(user("NURSE"))).andExpect(status().isForbidden());
        call(POST, path.formatted(idOf(hrName)), hr).andExpect(jsonPath("$.code").value("SELF_RESET"));
        call(POST, path.formatted(idOf(user("SUPER_ADMIN"))), hr).andExpect(jsonPath("$.code").value("TARGET_PRIVILEGED"));
        call(POST, path.formatted(UUID.randomUUID()), hr).andExpect(status().isNotFound());

        UUID here = facility(), there = facility();
        String local = bearer(userAt(here, "HOSPITAL_ADMIN"));
        call(POST, path.formatted(idOf(userAt(there, "NURSE"))), local).andExpect(status().isForbidden());
        call(POST, path.formatted(idOf(user("NURSE"))), local).andExpect(status().isForbidden()); // hospital-wide user
        call(POST, path.formatted(idOf(userAt(here, "NURSE"))), local).andExpect(status().isOk());
    }

    @Test
    void aTemporaryPasswordCannotWitness() throws Exception {
        String pharmacist = user("STORE_MANAGER");
        String temporary = read(call(POST, "/api/v1/admin/users/%s/reset-password".formatted(idOf(pharmacist)),
                bearer(user("SUPER_ADMIN"))), "$.temporaryPassword");
        UUID store = facility();
        assertThatThrownBy(() -> witness.verify(pharmacist, temporary, store)).isInstanceOf(ApiException.class);
    }

    @Test
    void passwordChangesAreAudited() throws Exception {
        String user = user("NURSE");
        call(POST, "/api/v1/auth/password", bearer(user), change(PASSWORD, NEW));
        assertThat(jdbc.sql("select count(*) from audit.audit_log where action = 'PASSWORD_CHANGE' and resource_id = ?")
                .param(idOf(user)).query(Long.class).single()).isEqualTo(1);
    }
}
