package com.medicore.hms.billing;

import com.medicore.hms.patient.PatientService.PatientSummary;
import com.medicore.hms.platform.ApiException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Request/response shapes of the billing API. Amounts are JSON numbers with two decimals (INR). */
final class BillingApi {

    private BillingApi() {}

    record TariffRequest(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,30}") String code, @NotBlank @Size(max = 120) String name,
                         @NotNull Tariff.Category category, UUID departmentId,
                         @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal price,
                         @NotNull @Digits(integer = 2, fraction = 2) BigDecimal gstRate) {}

    record TariffView(UUID id, String code, String name, Tariff.Category category, UUID departmentId, BigDecimal price, BigDecimal gstRate) {
        static TariffView of(Tariff t) {
            return new TariffView(t.getId(), t.code, t.name, t.category, t.departmentId, t.price, t.gstRate);
        }
    }

    record CreateBillRequest(@NotNull UUID patientId, @NotNull UUID facilityId) {}

    record ItemRequest(@NotNull UUID tariffId, @Min(1) @Max(999) int quantity) {}

    record DiscountRequest(@NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal amount,
                           @NotBlank @Size(max = 200) String reason) {}

    record PaymentRequest(@NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amount,
                          @NotNull Payment.Mode mode, @Size(max = 60) String reference) {}

    record RefundRequest(@NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amount,
                         @NotNull Payment.Mode mode, @Size(max = 60) String reference, @NotBlank @Size(max = 300) String reason) {}

    record RefundView(UUID id, String refundNumber, BigDecimal amount, Payment.Mode mode, String reference, String reason,
                      String refundedBy, Instant refundedAt) {
        static RefundView of(Refund r) {
            return new RefundView(r.id, r.refundNumber, r.amount, r.mode, r.reference, r.reason, r.refundedByName, r.refundedAt);
        }
    }

    record ApplyPackageRequest(@NotNull UUID packageId) {}

    record ReasonRequest(@NotBlank @Size(max = 300) String reason) {}

    record PaymentView(UUID id, String receiptNumber, BigDecimal amount, Payment.Mode mode, String reference, Instant receivedAt) {
        static PaymentView of(Payment p) {
            return new PaymentView(p.id, p.receiptNumber, p.amount, p.mode, p.reference, p.receivedAt);
        }
    }

    record BillView(UUID id, String billNumber, PatientSummary patient, UUID appointmentId, Bill.Status status, List<Bill.BillLine> items,
                    BigDecimal subtotal, BigDecimal discountTotal, BigDecimal taxTotal, BigDecimal total, BigDecimal paid,
                    BigDecimal balance, BigDecimal refunded, List<PaymentView> payments,
                    List<RefundView> refunds, Instant createdAt, Instant finalizedAt, String cancelReason, Long version) {
        static BillView of(Bill b, PatientSummary patient, List<PaymentView> payments, List<RefundView> refunds) {
            return new BillView(b.getId(), b.billNumber, patient, b.appointmentId, b.status, List.copyOf(b.items), b.subtotal,
                    b.discountTotal, b.taxTotal, b.total, b.paid, b.balance(), b.refunded, payments, refunds, b.getCreatedAt(), b.finalizedAt,
                    b.cancelReason, b.getVersion());
        }
    }
}

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Billing")
class BillingController {

    private final BillingService billing;

    BillingController(BillingService billing) {
        this.billing = billing;
    }

    @GetMapping("/tariffs")
    @PreAuthorize("hasAuthority('billing.read')")
    List<BillingApi.TariffView> tariffs() {
        return billing.tariffs();
    }

    @PostMapping("/tariffs")
    @PreAuthorize("hasAuthority('tariff.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    BillingApi.TariffView createTariff(@Valid @RequestBody BillingApi.TariffRequest req) {
        return billing.createTariff(req);
    }

    @GetMapping("/bills")
    @PreAuthorize("hasAuthority('billing.read')")
    List<BillingApi.BillView> list(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) UUID patientId,
                                   @RequestParam(required = false) LocalDate date) {
        if (facilityId == null && patientId == null) throw new ApiException(HttpStatus.BAD_REQUEST, "FILTER_REQUIRED", "Give facilityId or patientId");
        return billing.list(facilityId, patientId, date);
    }

    @GetMapping("/bills/{id}")
    @PreAuthorize("hasAuthority('billing.read')")
    BillingApi.BillView get(@PathVariable UUID id) {
        return billing.get(id);
    }

    @PostMapping("/bills")
    @PreAuthorize("hasAuthority('billing.create')")
    @ResponseStatus(HttpStatus.CREATED)
    BillingApi.BillView create(@Valid @RequestBody BillingApi.CreateBillRequest req) {
        return billing.create(req);
    }

    @PostMapping("/bills/{id}/items")
    @PreAuthorize("hasAuthority('billing.create')")
    BillingApi.BillView addItem(@PathVariable UUID id, @Valid @RequestBody BillingApi.ItemRequest req) {
        return billing.addItem(id, req);
    }

    @DeleteMapping("/bills/{id}/items/{line}")
    @PreAuthorize("hasAuthority('billing.create')")
    BillingApi.BillView removeItem(@PathVariable UUID id, @PathVariable int line) {
        return billing.removeItem(id, line);
    }

    @PostMapping("/bills/{id}/items/{line}/discount")
    @PreAuthorize("hasAuthority('billing.discount')")
    BillingApi.BillView discount(@PathVariable UUID id, @PathVariable int line, @Valid @RequestBody BillingApi.DiscountRequest req) {
        return billing.discount(id, line, req);
    }

    @PostMapping("/bills/{id}/finalize")
    @PreAuthorize("hasAuthority('billing.create')")
    BillingApi.BillView finalizeBill(@PathVariable UUID id) {
        return billing.finalizeBill(id);
    }

    @PostMapping("/bills/{id}/payments")
    @PreAuthorize("hasAuthority('payment.collect')")
    BillingApi.BillView pay(@PathVariable UUID id, @Valid @RequestBody BillingApi.PaymentRequest req) {
        return billing.pay(id, req);
    }

    @PostMapping("/bills/{id}/package")
    @PreAuthorize("hasAuthority('billing.create')")
    BillingApi.BillView applyPackage(@PathVariable UUID id, @Valid @RequestBody BillingApi.ApplyPackageRequest req) {
        return billing.applyPackage(id, req.packageId());
    }

    @PostMapping("/bills/{id}/refunds")
    @PreAuthorize("hasAuthority('billing.refund')")
    BillingApi.BillView refund(@PathVariable UUID id, @Valid @RequestBody BillingApi.RefundRequest req) {
        return billing.refund(id, req);
    }

    @PostMapping("/bills/{id}/cancel")
    @PreAuthorize("hasAuthority('billing.cancel')")
    BillingApi.BillView cancel(@PathVariable UUID id, @Valid @RequestBody BillingApi.ReasonRequest req) {
        return billing.cancel(id, req.reason());
    }
}
