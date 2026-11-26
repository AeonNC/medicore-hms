package com.medicore.hms.audit;

import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.platform.RequestIdFilter;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

@Service
class AuditService implements AuditSink {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    AuditService(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void record(UUID actorId, String action, String resourceType, UUID resourceId, String outcome, Map<String, ?> detail) {
        insert(actorId, action, resourceType, resourceId, null, outcome, detail);
    }

    @Override
    public void recordPatient(String action, UUID patientId, String outcome, Map<String, ?> detail) {
        insert(null, action, "Patient", patientId, patientId, outcome, detail);
    }

    private void insert(UUID actorId, String action, String resourceType, UUID resourceId, UUID patientId, String outcome, Map<String, ?> detail) {
        jdbc.sql("""
                insert into audit.audit_log (actor_id, action, resource_type, resource_id, patient_id, outcome, request_id, client_ip, detail)
                values (:actor, :action, :type, :resourceId, :patientId, :outcome, :requestId, :ip, cast(:detail as jsonb))""")
                .param("actor", actorId != null ? actorId : CurrentUser.id().orElse(null))
                .param("action", action)
                .param("type", resourceType)
                .param("resourceId", resourceId)
                .param("patientId", patientId)
                .param("outcome", outcome)
                .param("requestId", MDC.get(RequestIdFilter.MDC_KEY))
                .param("ip", RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                        ? a.getRequest().getRemoteAddr() : null)
                .param("detail", detail == null ? null : json.writeValueAsString(detail))
                .update();
    }

    /** Links newly committed rows into the hash chain. Safe on many instances (advisory lock inside). */
    @Scheduled(fixedDelay = 5000)
    void seal() {
        jdbc.sql("select audit.seal(1000)").query(Integer.class).single();
    }
}
