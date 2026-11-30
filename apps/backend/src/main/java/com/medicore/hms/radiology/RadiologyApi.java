package com.medicore.hms.radiology;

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
@RequestMapping("/api/v1/radiology")
@Tag(name = "Radiology")
class RadiologyApi {

    record ImagingProcedureRequest(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,30}") String code, @NotBlank @Size(max = 120) String name,
                                   @NotNull ImagingProcedure.Modality modality,
                                   @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal price,
                                   @NotNull @Digits(integer = 2, fraction = 2) BigDecimal gstRate) {}

    record ImagingProcedureView(UUID id, String code, String name, ImagingProcedure.Modality modality, BigDecimal price) {}

    record ImagingOrderRequest(@NotNull UUID encounterId, @NotNull UUID procedureId, @NotNull ImagingOrder.Priority priority,
                               @Size(max = 1000) String clinicalNotes) {}

    record ImagingScheduleRequest(@NotNull Instant scheduledAt) {}

    record ImagingReportRequest(@NotBlank @Size(max = 8000) String findings, @NotBlank @Size(max = 2000) String impression,
                                boolean critical, @Size(max = 300) String addendumReason) {}

    record ImagingCancelRequest(@NotBlank @Size(max = 300) String reason) {}

    record ImagingAckRequest(@NotBlank @Size(max = 300) String note) {}

    record ImagingReportView(String findings, String impression, String author, String signedBy, Instant signedAt, boolean critical,
                             String addendumReason, String previousImpression) {}

    record ImagingOrderView(UUID id, String orderNumber, String accessionNumber, PatientService.PatientSummary patient,
                            UUID encounterId, UUID facilityId, String procedureName, ImagingProcedure.Modality modality,
                            ImagingOrder.Priority priority, ImagingOrder.Status status, String clinicalNotes, String orderedBy,
                            Instant orderedAt, Instant scheduledAt, Instant performedAt, String studyUid, String cancelReason,
                            ImagingReportView report) {}

    record ImagingOrderSummary(UUID id, String orderNumber, PatientService.PatientSummary patient, String procedureName,
                               ImagingProcedure.Modality modality, ImagingOrder.Priority priority, ImagingOrder.Status status,
                               Instant orderedAt, Instant scheduledAt) {}

    record ImagingAlertView(UUID reportId, UUID orderId, PatientService.PatientSummary patient, String procedureName,
                            String impression, Instant raisedAt) {}

    private final RadiologyService radiology;

    RadiologyApi(RadiologyService radiology) {
        this.radiology = radiology;
    }

    @GetMapping("/procedures")
    @PreAuthorize("hasAuthority('rad.read')")
    List<ImagingProcedureView> procedures() {
        return radiology.procedures();
    }

    @PostMapping("/procedures")
    @PreAuthorize("hasAuthority('rad.catalog')")
    @ResponseStatus(HttpStatus.CREATED)
    ImagingProcedureView createProcedure(@Valid @RequestBody ImagingProcedureRequest req) {
        return radiology.createProcedure(req);
    }

    @PostMapping("/orders")
    @PreAuthorize("hasAuthority('rad.order')")
    @ResponseStatus(HttpStatus.CREATED)
    ImagingOrderView order(@Valid @RequestBody ImagingOrderRequest req) {
        return radiology.order(req);
    }

    @GetMapping("/orders")
    @PreAuthorize("hasAuthority('rad.read')")
    List<ImagingOrderSummary> orders(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) UUID patientId,
                                     @RequestParam(required = false) UUID encounterId) {
        return radiology.list(facilityId, patientId, encounterId);
    }

    @GetMapping("/orders/{id}")
    @PreAuthorize("hasAuthority('rad.read')")
    ImagingOrderView get(@PathVariable UUID id) {
        return radiology.get(id);
    }

    @PostMapping("/orders/{id}/schedule")
    @PreAuthorize("hasAuthority('rad.perform')")
    ImagingOrderView schedule(@PathVariable UUID id, @Valid @RequestBody ImagingScheduleRequest req) {
        return radiology.schedule(id, req.scheduledAt());
    }

    @PostMapping("/orders/{id}/perform")
    @PreAuthorize("hasAuthority('rad.perform')")
    ImagingOrderView perform(@PathVariable UUID id) {
        return radiology.perform(id);
    }

    @PostMapping("/orders/{id}/cancel")
    @PreAuthorize("hasAuthority('rad.order')")
    ImagingOrderView cancel(@PathVariable UUID id, @Valid @RequestBody ImagingCancelRequest req) {
        return radiology.cancel(id, req.reason());
    }

    @PutMapping("/orders/{id}/report")
    @PreAuthorize("hasAuthority('rad.report')")
    ImagingOrderView report(@PathVariable UUID id, @Valid @RequestBody ImagingReportRequest req) {
        return radiology.report(id, req);
    }

    @PostMapping("/orders/{id}/sign")
    @PreAuthorize("hasAuthority('rad.report')")
    ImagingOrderView sign(@PathVariable UUID id) {
        return radiology.sign(id);
    }

    @GetMapping("/alerts")
    @PreAuthorize("hasAuthority('rad.read')")
    List<ImagingAlertView> alerts(@RequestParam UUID facilityId) {
        return radiology.alerts(facilityId);
    }

    @PostMapping("/alerts/{reportId}/acknowledge")
    @PreAuthorize("hasAuthority('rad.order')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acknowledge(@PathVariable UUID reportId, @Valid @RequestBody ImagingAckRequest req) {
        radiology.acknowledge(reportId, req.note());
    }
}
