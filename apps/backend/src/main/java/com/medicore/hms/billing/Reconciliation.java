package com.medicore.hms.billing;

import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.platform.FacilityScope;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Matching non-cash receipts and refunds to bank statement lines by reference and amount. */
@RestController
@RequestMapping("/api/v1/reconciliation")
@Tag(name = "Payment matching")
class ReconciliationController {

    record StatementLine(@NotBlank @Size(max = 60) String reference, @NotNull @Digits(integer = 10, fraction = 2) BigDecimal amount) {}

    record MatchRequest(@NotNull UUID facilityId, @NotEmpty @Size(max = 1000) List<@Valid StatementLine> lines) {}

    record MatchResult(int matched, List<StatementLine> unmatched) {}

    /** amount is negative for a refund. */
    record UnmatchedEntry(UUID id, String number, String billNumber, String mode, String reference, BigDecimal amount, Instant at) {}

    private static final String ENTRIES = """
            select e.id, e.number, b.bill_number, e.mode, e.reference, e.amount, e.at from (
                select id, bill_id, receipt_number as number, mode, reference, amount, received_at as at from billing.payment
                union all
                select id, bill_id, refund_number, mode, reference, -amount, refunded_at from billing.refund) e
            join billing.bill b on b.id = e.bill_id
            where b.facility_id = :facility and e.mode <> 'CASH'
              and not exists (select 1 from billing.reconciliation r where r.entry_id = e.id)""";

    private final JdbcClient jdbc;

    ReconciliationController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('billing.reconcile')")
    List<UnmatchedEntry> unmatched(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "billing.reconcile");
        return jdbc.sql(ENTRIES + " order by e.at limit 500").param("facility", facilityId)
                .query((rs, i) -> new UnmatchedEntry(rs.getObject("id", UUID.class), rs.getString("number"), rs.getString("bill_number"),
                        rs.getString("mode"), rs.getString("reference"), rs.getBigDecimal("amount"),
                        rs.getTimestamp("at").toInstant()))
                .list();
    }

    @PostMapping("/match")
    @PreAuthorize("hasAuthority('billing.reconcile')")
    @Transactional
    MatchResult match(@Valid @RequestBody MatchRequest req) {
        FacilityScope.require(req.facilityId(), "billing.reconcile");
        int matched = 0;
        List<StatementLine> left = new ArrayList<>();
        for (StatementLine line : req.lines()) {
            Optional<UUID> entry = jdbc.sql("select x.id from (" + ENTRIES + ") x where x.reference = :reference and x.amount = :amount order by x.at limit 1")
                    .param("facility", req.facilityId()).param("reference", line.reference().trim()).param("amount", line.amount())
                    .query(UUID.class).optional();
            if (entry.isPresent()) {
                jdbc.sql("insert into billing.reconciliation (entry_id, statement_reference, matched_by_name) values (?, ?, ?)")
                        .params(entry.get(), line.reference().trim(), CurrentUser.name()).update();
                matched++;
            } else {
                left.add(line);
            }
        }
        return new MatchResult(matched, left);
    }
}
