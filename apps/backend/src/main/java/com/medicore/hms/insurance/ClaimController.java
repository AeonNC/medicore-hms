package com.medicore.hms.insurance;

import com.medicore.hms.billing.BillingService;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** Pre-authorisation → submission → decision → settlement. Nothing is sent to an insurer from here. */
@RestController
@RequestMapping("/api/v1/insurance")
@Tag(name = "Insurance claims")
class ClaimController {

    record ClaimRequest(@NotNull UUID patientId, @NotNull UUID facilityId, @NotBlank @Size(max = 120) String insurerName) {}

    record PreauthRequest(@NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amount) {}

    /** amount 0 = refused. */
    record PreauthDecision(@NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal amount,
                           @Size(max = 60) String reference, @Size(max = 300) String note) {}

    record ClaimSubmission(@NotEmpty @Size(max = 50) List<@NotNull UUID> billIds) {}

    record ClaimDecision(@NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal approvedAmount,
                         @Size(max = 300) String note) {}

    record ClaimSettlement(@NotBlank @Size(max = 60) String reference) {}

    record ClaimBill(UUID billId, String billNumber, BigDecimal amount) {}

    record ClaimView(UUID id, String claimNumber, PatientService.PatientSummary patient, UUID facilityId, String insurerName,
                     Claim.Status status, BigDecimal preauthRequested, BigDecimal preauthApproved, String preauthReference,
                     BigDecimal claimedAmount, BigDecimal approvedAmount, String note, String settlementReference, Instant createdAt,
                     List<ClaimBill> bills) {}

    private final ClaimRepository claims;
    private final BillingService billing;
    private final PatientService patients;
    private final DocumentNumbers numbers;
    private final AuditSink audit;
    private final JdbcClient jdbc;

    ClaimController(ClaimRepository claims, BillingService billing, PatientService patients, DocumentNumbers numbers, AuditSink audit,
                    JdbcClient jdbc) {
        this.claims = claims;
        this.billing = billing;
        this.patients = patients;
        this.numbers = numbers;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @GetMapping("/insurers")
    @PreAuthorize("hasAuthority('insurance.manage')")
    @Transactional
    List<String> insurers(@RequestParam UUID patientId) {
        patients.assertAccess(patientId, "INSURANCE_VIEW");
        return patients.insurersOf(patientId);
    }

    @GetMapping("/claims")
    @PreAuthorize("hasAuthority('insurance.read')")
    @Transactional(readOnly = true)
    List<ClaimView> list(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "insurance.read");
        return claims.findTop200ByFacilityIdOrderByCreatedAtDesc(facilityId).stream().map(this::view).toList();
    }

    @GetMapping("/claims/{id}")
    @PreAuthorize("hasAuthority('insurance.read')")
    @Transactional
    ClaimView get(@PathVariable UUID id) {
        return view(open(id, "insurance.read", "CLAIM_VIEW"));
    }

    @PostMapping("/claims")
    @PreAuthorize("hasAuthority('insurance.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    ClaimView create(@Valid @RequestBody ClaimRequest req) {
        FacilityScope.require(req.facilityId(), "insurance.manage");
        patients.assertAccess(req.patientId(), "CLAIM_CREATE");
        if (!patients.insurersOf(req.patientId()).contains(req.insurerName())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOT_INSURER", "Record this insurer on the patient first");
        }
        Claim c = new Claim();
        c.claimNumber = numbers.next("CLM");
        c.patientId = req.patientId();
        c.facilityId = req.facilityId();
        c.insurerName = req.insurerName();
        return view(claims.saveAndFlush(c));
    }

    @PostMapping("/claims/{id}/preauth")
    @PreAuthorize("hasAuthority('insurance.manage')")
    @Transactional
    ClaimView preauth(@PathVariable UUID id, @Valid @RequestBody PreauthRequest req) {
        Claim c = open(id, "insurance.manage", "CLAIM_PREAUTH");
        expect(c, Claim.Status.DRAFT);
        c.preauthRequested = req.amount();
        c.status = Claim.Status.PREAUTH_REQUESTED;
        return view(c);
    }

    @PostMapping("/claims/{id}/preauth-decision")
    @PreAuthorize("hasAuthority('insurance.manage')")
    @Transactional
    ClaimView preauthDecision(@PathVariable UUID id, @Valid @RequestBody PreauthDecision req) {
        Claim c = open(id, "insurance.manage", "CLAIM_PREAUTH_DECISION");
        expect(c, Claim.Status.PREAUTH_REQUESTED);
        c.preauthApproved = req.amount();
        c.preauthReference = req.reference();
        c.note = req.note();
        c.status = req.amount().signum() > 0 ? Claim.Status.PREAUTH_APPROVED : Claim.Status.PREAUTH_REJECTED;
        return view(c);
    }

    @PostMapping("/claims/{id}/submit")
    @PreAuthorize("hasAuthority('insurance.manage')")
    @Transactional
    ClaimView submit(@PathVariable UUID id, @Valid @RequestBody ClaimSubmission req) {
        Claim c = open(id, "insurance.manage", "CLAIM_SUBMIT");
        expect(c, Claim.Status.DRAFT, Claim.Status.PREAUTH_APPROVED);
        BigDecimal total = BigDecimal.ZERO;
        for (UUID billId : new LinkedHashSet<>(req.billIds())) {
            var bill = billing.claimable(billId);
            boolean claimed = jdbc.sql("select count(*) from insurance.claim_bill where bill_id = ? and live").param(billId)
                    .query(Long.class).single() > 0;
            if (!bill.patientId().equals(c.patientId) || !bill.facilityId().equals(c.facilityId) || !bill.open() || claimed) {
                throw new ApiException(HttpStatus.CONFLICT, "BILL_NOT_CLAIMABLE",
                        "Only this patient's finalised, unpaid bills that are not on another claim can be claimed");
            }
            jdbc.sql("insert into insurance.claim_bill (claim_id, bill_id, amount) values (?, ?, ?)").params(id, billId, bill.balance()).update();
            total = total.add(bill.balance());
        }
        c.claimedAmount = total;
        c.status = Claim.Status.SUBMITTED;
        return view(c);
    }

    @PostMapping("/claims/{id}/decision")
    @PreAuthorize("hasAuthority('insurance.manage')")
    @Transactional
    ClaimView decision(@PathVariable UUID id, @Valid @RequestBody ClaimDecision req) {
        Claim c = open(id, "insurance.manage", "CLAIM_DECISION");
        expect(c, Claim.Status.SUBMITTED);
        if (req.approvedAmount().compareTo(c.claimedAmount) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "APPROVED_TOO_HIGH", "At most " + c.claimedAmount + " was claimed");
        }
        c.approvedAmount = req.approvedAmount();
        c.note = req.note();
        if (req.approvedAmount().signum() > 0) {
            c.status = Claim.Status.APPROVED;
        } else {
            c.status = Claim.Status.REJECTED;
            jdbc.sql("update insurance.claim_bill set live = false where claim_id = ?").param(id).update(); // frees the bills
        }
        return view(c);
    }

    /** Records the insurer's money against the claimed bills, oldest first, up to the approved amount. */
    @PostMapping("/claims/{id}/settle")
    @PreAuthorize("hasAuthority('insurance.settle')") // marks bills paid, so not for whoever merely raises claims
    @Transactional
    ClaimView settle(@PathVariable UUID id, @Valid @RequestBody ClaimSettlement req) {
        Claim c = open(id, "insurance.settle", "CLAIM_SETTLE");
        expect(c, Claim.Status.APPROVED);
        BigDecimal left = c.approvedAmount;
        for (ClaimBill line : billsOf(id)) {
            BigDecimal share = left.min(line.amount());
            if (share.signum() == 0) break;
            if (share.compareTo(billing.claimable(line.billId()).balance()) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "SETTLEMENT_EXCEEDS_BALANCE",
                        "Bill " + line.billNumber() + " has been paid since it was claimed: refund the patient first or revise the claim");
            }
            billing.recordInsurancePayment(line.billId(), share, req.reference().trim());
            left = left.subtract(share);
        }
        c.settlementReference = req.reference().trim();
        c.status = Claim.Status.SETTLED;
        claims.saveAndFlush(c);
        audit.record(null, "CLAIM_SETTLED", "Claim", id, "SUCCESS", Map.of("amount", c.approvedAmount.toPlainString()));
        return view(c);
    }

    private Claim open(UUID id, String permission, String action) {
        Claim c = claims.findById(id).orElseThrow(() -> ApiException.notFound("Claim"));
        FacilityScope.require(c.facilityId, permission);
        patients.assertAccess(c.patientId, action);
        return c;
    }

    private static void expect(Claim c, Claim.Status... allowed) {
        if (!Arrays.asList(allowed).contains(c.status)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "The claim is " + c.status.name().toLowerCase().replace('_', ' '));
        }
    }

    private List<ClaimBill> billsOf(UUID claimId) {
        return jdbc.sql("""
                select cb.bill_id, b.bill_number, cb.amount from insurance.claim_bill cb join billing.bill b on b.id = cb.bill_id
                where cb.claim_id = ? order by b.finalized_at""").param(claimId)
                .query((rs, i) -> new ClaimBill(rs.getObject("bill_id", UUID.class), rs.getString("bill_number"), rs.getBigDecimal("amount")))
                .list();
    }

    private ClaimView view(Claim c) {
        return new ClaimView(c.getId(), c.claimNumber, patients.summaries(List.of(c.patientId)).get(c.patientId), c.facilityId,
                c.insurerName, c.status, c.preauthRequested, c.preauthApproved, c.preauthReference, c.claimedAmount, c.approvedAmount,
                c.note, c.settlementReference, c.getCreatedAt(), billsOf(c.getId()));
    }
}
