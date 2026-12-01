package com.medicore.hms.audit;

import com.medicore.hms.platform.FacilityScope;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/audit-logs")
@Tag(name = "Audit")
class AuditController {

    record AuditEntry(long seq, OffsetDateTime occurredAt, UUID actorId, String action, String resourceType,
                      UUID resourceId, String outcome, String requestId, String detail) {}

    record Verification(boolean ok, long checked, Long firstBad, long anchorsChecked, long anchorsBad) {}

    record AnchorView(java.time.Instant at, long position, String hash) {}

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final AuditAnchor anchors;

    AuditController(JdbcClient jdbc, AuditService audit, AuditAnchor anchors) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.anchors = anchors;
    }

    /** Newest first; page with `beforeSeq` = the last seq of the previous page. Viewing the trail is itself audited. */
    @GetMapping
    @PreAuthorize("hasAuthority('audit.read')")
    List<AuditEntry> search(@RequestParam(required = false) UUID actorId,
                            @RequestParam(required = false) String resourceType,
                            @RequestParam(required = false) UUID resourceId,
                            @RequestParam(required = false) Long beforeSeq,
                            @RequestParam(defaultValue = "50") int limit) {
        FacilityScope.require(null, "audit.read"); // the trail spans every facility
        audit.record("AUDIT_VIEW", "AuditLog", null);
        return jdbc.sql("""
                select seq, occurred_at, actor_id, action, resource_type, resource_id, outcome, request_id, detail::text as detail
                from audit.audit_log
                where (cast(:actor as uuid) is null or actor_id = :actor)
                  and (cast(:type as text) is null or resource_type = :type)
                  and (cast(:rid as uuid) is null or resource_id = :rid)
                  and (cast(:before as bigint) is null or seq < :before)
                order by seq desc limit :limit""")
                .param("actor", actorId).param("type", resourceType).param("rid", resourceId)
                .param("before", beforeSeq).param("limit", Math.clamp(limit, 1, 200))
                .query(AuditEntry.class).list();
    }

    @GetMapping("/verify")
    @PreAuthorize("hasAuthority('audit.read')")
    Verification verify() {
        FacilityScope.require(null, "audit.read");
        audit.seal();
        var chain = jdbc.sql("select ok, checked, first_bad from audit.verify()")
                .query((rs, i) -> new Object[]{rs.getBoolean(1), rs.getLong(2), rs.getObject(3, Long.class)}).single();
        var written = anchors.check();
        // Rows rewritten after they were anchored fail the whole check, even with the chain recomputed.
        return new Verification((boolean) chain[0] && written.bad() == 0, (long) chain[1], (Long) chain[2], written.checked(), written.bad());
    }

    /** Writes the head of the chain to the anchor file now. The scheduled job does the same each night. */
    @PostMapping("/anchor")
    @PreAuthorize("hasAuthority('audit.anchor')")
    AnchorView anchor() {
        FacilityScope.require(null, "audit.anchor");
        if (!anchors.configured()) {
            throw new com.medicore.hms.platform.ApiException(org.springframework.http.HttpStatus.CONFLICT, "ANCHOR_NOT_CONFIGURED",
                    "Set AUDIT_ANCHOR_FILE to a file on separate storage");
        }
        audit.record("AUDIT_ANCHOR", "AuditLog", null);
        var a = anchors.write();
        return new AnchorView(a.at(), a.position(), a.hash());
    }
}
