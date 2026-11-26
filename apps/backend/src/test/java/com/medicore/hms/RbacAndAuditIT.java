package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RbacAndAuditIT extends IntegrationTest {

    @Autowired TransactionTemplate tx;

    private long auditCount(String action, String type) {
        return jdbc.sql("select count(*) from audit.audit_log where action = ? and resource_type = ?")
                .params(action, type).query(Long.class).single();
    }

    @Test
    void receptionistCannotChangeMasterDataAndTheAttemptIsAudited() throws Exception {
        UUID facility = facility();
        long before = auditCount("ACCESS_DENIED", "Endpoint");
        mvc.perform(post("/api/v1/org/facilities/{id}/departments", facility).header("Authorization", bearer(user("RECEPTIONIST")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"CARD\",\"name\":\"Cardiology\",\"type\":\"CLINICAL\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertThat(auditCount("ACCESS_DENIED", "Endpoint")).isEqualTo(before + 1);
    }

    @Test
    void adminCreatesAndSoftDeletesDepartmentWithFullAuditTrail() throws Exception {
        UUID facility = facility();
        String admin = bearer(user("HOSPITAL_ADMIN"));
        String body = mvc.perform(post("/api/v1/org/facilities/{id}/departments", facility).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"CARD\",\"name\":\"Cardiology\",\"type\":\"CLINICAL\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(body, "$.id");

        mvc.perform(delete("/api/v1/org/departments/{id}", id).header("Authorization", admin)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/org/facilities/{id}/departments", facility).header("Authorization", admin))
                .andExpect(jsonPath("$.length()").value(0));

        assertThat(jdbc.sql("select action from audit.audit_log where resource_id = ?::uuid order by seq").param(id)
                .query(String.class).list()).containsExactly("CREATE", "DELETE");
    }

    @Test
    void invalidInputReturnsFieldErrors() throws Exception {
        mvc.perform(post("/api/v1/org/facilities/{id}/departments", facility()).header("Authorization", bearer(user("HOSPITAL_ADMIN")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"bad code\",\"name\":\"\",\"type\":\"CLINICAL\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2));
    }

    @Test
    void usersCannotGrantPermissionsTheyDoNotHold() throws Exception {
        String hrName = user("HR_MANAGER");
        String hr = bearer(hrName);
        mvc.perform(post("/api/v1/admin/users").header("Authorization", hr).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"new.admin\",\"displayName\":\"X\",\"password\":\"Long-enough-pass-1\",\"roles\":[\"SUPER_ADMIN\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRIVILEGE_ESCALATION"));
        mvc.perform(post("/api/v1/admin/users").header("Authorization", hr).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"new.nurse\",\"displayName\":\"X\",\"password\":\"Long-enough-pass-1\",\"roles\":[\"NURSE\"]}"))
                .andExpect(status().isCreated());
        login("new.admin", "Long-enough-pass-1").andExpect(status().isUnauthorized()); // rolled back, never created

        UUID hrId = jdbc.sql("select id from iam.user_account where lower(username) = lower(?)").param(hrName).query(UUID.class).single();
        call(org.springframework.http.HttpMethod.PUT, "/api/v1/admin/users/%s/roles".formatted(hrId), hr, "{\"roles\":[\"SUPER_ADMIN\"]}")
                .andExpect(jsonPath("$.code").value("SELF_ASSIGNMENT"));
        String superAdmin = user("SUPER_ADMIN");
        UUID superId = jdbc.sql("select id from iam.user_account where lower(username) = lower(?)").param(superAdmin).query(UUID.class).single();
        call(org.springframework.http.HttpMethod.PUT, "/api/v1/admin/users/%s/roles".formatted(superId), hr, "{\"roles\":[\"NURSE\"]}")
                .andExpect(jsonPath("$.code").value("TARGET_PRIVILEGED"));
    }

    @Test
    void auditLogIsAppendOnlyAndTamperingBreaksTheChain() throws Exception {
        user();
        assertThatThrownBy(() -> jdbc.sql("update audit.audit_log set action = 'X'").update()).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("delete from audit.audit_log").update()).rootCause().hasMessageContaining("append-only");

        String auditor = bearer(user("AUDITOR"));
        mvc.perform(get("/api/v1/audit-logs/verify").header("Authorization", auditor)).andExpect(jsonPath("$.ok").value(true));

        // Someone with owner rights bypasses the trigger: the hash chain still exposes the edit.
        tx.executeWithoutResult(status -> {
            jdbc.sql("alter table audit.audit_log disable trigger audit_log_guard").update();
            jdbc.sql("update audit.audit_log set outcome = 'SUCCESS', action = 'TAMPERED' where chain_pos = 1").update();
            assertThat(jdbc.sql("select ok from audit.verify()").query(Boolean.class).single()).isFalse();
            status.setRollbackOnly();
        });
    }
}
