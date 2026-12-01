package com.medicore.hms.website;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Reception's side of website requests. They belong to no facility, so a hospital-wide grant is needed. */
@RestController
@RequestMapping("/api/v1/website")
@Tag(name = "Website requests")
class EnquiryController {

    record EnquiryStatusRequest(@NotNull @Pattern(regexp = "CONTACTED|CLOSED|SPAM") String status) {}

    record EnquiryView(UUID id, String name, String phone, String service, LocalDate preferredDate, String message, String status,
                       Instant receivedAt, String handledBy) {}

    record SiteCount(String page, String event, long total) {}

    private static final String ENQUIRY = """
            select id, name, phone_enc, service, preferred_date, message_enc, status, consented_at, handled_by_name
            from website.appointment_request\s""";

    private final JdbcClient jdbc;
    private final FieldCrypto crypto;
    private final AuditSink audit;

    EnquiryController(JdbcClient jdbc, FieldCrypto crypto, AuditSink audit) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.audit = audit;
    }

    @GetMapping("/requests")
    @PreAuthorize("hasAuthority('enquiry.manage')")
    List<EnquiryView> list() {
        FacilityScope.require(null, "enquiry.manage");
        return jdbc.sql(ENQUIRY + "order by status <> 'NEW', consented_at desc limit 200").query((rs, i) -> view(rs)).list();
    }

    @PostMapping("/requests/{id}/status")
    @PreAuthorize("hasAuthority('enquiry.manage')")
    EnquiryView status(@PathVariable UUID id, @Valid @RequestBody EnquiryStatusRequest req) {
        FacilityScope.require(null, "enquiry.manage");
        int changed = jdbc.sql("update website.appointment_request set status = ?, handled_by_name = ?, handled_at = now() where id = ?")
                .params(req.status(), CurrentUser.name(), id).update();
        if (changed == 0) throw ApiException.notFound("Request");
        audit.record("ENQUIRY_" + req.status(), "Enquiry", id);
        return jdbc.sql(ENQUIRY + "where id = ?").param(id).query((rs, i) -> view(rs)).single();
    }

    /** The last thirty days, only from visitors who agreed to be counted. */
    @GetMapping("/counts")
    @PreAuthorize("hasAuthority('enquiry.manage')")
    List<SiteCount> counts() {
        FacilityScope.require(null, "enquiry.manage");
        return jdbc.sql("""
                select page, event, sum(total) from website.daily_count where day > current_date - 30
                group by page, event order by page, event""")
                .query((rs, i) -> new SiteCount(rs.getString(1), rs.getString(2), rs.getLong(3))).list();
    }

    private EnquiryView view(ResultSet rs) throws SQLException {
        String message = rs.getString(6);
        return new EnquiryView(rs.getObject(1, UUID.class), rs.getString(2), crypto.decrypt(rs.getString(3)), rs.getString(4),
                rs.getObject(5, LocalDate.class), message == null ? null : crypto.decrypt(message), rs.getString(7),
                rs.getTimestamp(8).toInstant(), rs.getString(9));
    }
}
