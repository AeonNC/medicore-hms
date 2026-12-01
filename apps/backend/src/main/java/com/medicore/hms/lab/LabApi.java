package com.medicore.hms.lab;

import com.medicore.hms.patient.PatientService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/lab")
@Tag(name = "Laboratory")
class LabApi {

    record LabTestRequest(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,30}") String code, @NotBlank @Size(max = 120) String name,
                          @NotNull LabTest.Specimen specimen, @Size(max = 30) String unit, BigDecimal refLow, BigDecimal refHigh,
                          BigDecimal criticalLow, BigDecimal criticalHigh,
                          @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal price,
                          @NotNull @Digits(integer = 2, fraction = 2) BigDecimal gstRate) {}

    record LabTestView(UUID id, String code, String name, LabTest.Specimen specimen, String unit, BigDecimal refLow,
                       BigDecimal refHigh, BigDecimal price) {}

    record LabOrderRequest(@NotNull UUID encounterId, @NotEmpty @Size(max = 30) List<@NotNull UUID> testIds,
                           @NotNull LabOrder.Priority priority) {}

    record LabResultRequest(@NotNull UUID itemId, @NotBlank @Size(max = 500) String value, @Size(max = 300) String correctionReason) {}

    record LabCancelRequest(@NotBlank @Size(max = 300) String reason) {}

    record LabAckRequest(@NotBlank @Size(max = 300) String note) {}

    record LabResultView(String value, LabResult.Flag flag, String enteredBy, Instant enteredAt, String validatedBy,
                         Instant validatedAt, String correctionReason, String previousValue) {}

    record LabItemView(UUID id, UUID testId, String name, String unit, BigDecimal refLow, BigDecimal refHigh, LabResultView result) {}

    record LabOrderView(UUID id, String orderNumber, String sampleNumber, PatientService.PatientSummary patient, UUID encounterId,
                        UUID facilityId, LabTest.Specimen specimen, LabOrder.Priority priority, LabOrder.Status status,
                        String orderedBy, Instant orderedAt, String collectedBy, Instant collectedAt, Instant receivedAt,
                        String cancelReason, List<LabItemView> items) {}

    record LabOrderSummary(UUID id, String orderNumber, String sampleNumber, PatientService.PatientSummary patient, UUID encounterId,
                           LabTest.Specimen specimen, LabOrder.Priority priority, LabOrder.Status status, Instant orderedAt,
                           List<String> tests) {}

    record LabAlertView(UUID id, UUID orderId, PatientService.PatientSummary patient, String testName, String value, String unit,
                        Instant raisedAt) {}

    private final LabService lab;

    LabApi(LabService lab) {
        this.lab = lab;
    }

    @GetMapping("/tests")
    @PreAuthorize("hasAuthority('lab.read')")
    List<LabTestView> tests() {
        return lab.tests();
    }

    @PostMapping("/tests")
    @PreAuthorize("hasAuthority('lab.catalog')")
    @ResponseStatus(HttpStatus.CREATED)
    LabTestView createTest(@Valid @RequestBody LabTestRequest req) {
        return lab.createTest(req);
    }

    @PostMapping("/orders")
    @PreAuthorize("hasAuthority('lab.order')")
    @ResponseStatus(HttpStatus.CREATED)
    List<LabOrderView> order(@Valid @RequestBody LabOrderRequest req) {
        return lab.order(req);
    }

    @GetMapping("/orders")
    @PreAuthorize("hasAuthority('lab.read')")
    List<LabOrderSummary> orders(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) UUID patientId,
                                 @RequestParam(required = false) UUID encounterId) {
        return lab.list(facilityId, patientId, encounterId);
    }

    @GetMapping("/orders/{id}")
    @PreAuthorize("hasAuthority('lab.read')")
    LabOrderView get(@PathVariable UUID id) {
        return lab.get(id);
    }

    @PostMapping("/orders/{id}/collect")
    @PreAuthorize("hasAuthority('lab.collect')")
    LabOrderView collect(@PathVariable UUID id) {
        return lab.collect(id);
    }

    @PostMapping("/orders/{id}/receive")
    @PreAuthorize("hasAuthority('lab.result')")
    LabOrderView receive(@PathVariable UUID id) {
        return lab.receive(id);
    }

    @PostMapping("/orders/{id}/cancel")
    @PreAuthorize("hasAuthority('lab.order')")
    LabOrderView cancel(@PathVariable UUID id, @Valid @RequestBody LabCancelRequest req) {
        return lab.cancel(id, req.reason());
    }

    @PostMapping("/orders/{id}/results")
    @PreAuthorize("hasAuthority('lab.result')")
    LabOrderView result(@PathVariable UUID id, @Valid @RequestBody LabResultRequest req) {
        return lab.enter(id, req);
    }

    @PostMapping("/orders/{id}/validate")
    @PreAuthorize("hasAuthority('lab.validate')")
    LabOrderView validate(@PathVariable UUID id) {
        return lab.validate(id);
    }

    @GetMapping("/alerts")
    @PreAuthorize("hasAuthority('lab.read')")
    List<LabAlertView> alerts(@RequestParam UUID facilityId) {
        return lab.alerts(facilityId);
    }

    @PostMapping("/alerts/{id}/acknowledge")
    @PreAuthorize("hasAuthority('lab.order') or hasAuthority('lab.collect')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acknowledge(@PathVariable UUID id, @Valid @RequestBody LabAckRequest req) {
        lab.acknowledge(id, req.note());
    }
}
