package com.medicore.hms.inpatient;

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

/** Request/response shapes and endpoints for inpatient care. */
final class InpatientApi {

    private InpatientApi() {}

    record AdmitRequest(@NotNull UUID patientId, @NotNull UUID doctorId, @NotNull UUID bedId, @NotBlank @Size(max = 300) String reason) {}

    record BedMoveRequest(@NotNull UUID bedId, @NotBlank @Size(max = 200) String reason) {}

    enum DoseStatus { GIVEN, HELD, REFUSED, NOT_AVAILABLE }

    record DoseWitness(@NotBlank @Size(max = 100) String username, @NotBlank @Size(max = 200) String password) {}

    record DoseRequest(@NotNull UUID prescriptionId, @Min(0) int line, @NotNull DoseStatus status, @Size(max = 300) String note,
                       @Valid DoseWitness witness) {}

    record DoseErrorRequest(@NotBlank @Size(max = 300) String reason) {}

    /** All fields optional while drafting; discharge checks that the summary is complete. */
    record SummaryRequest(DischargeSummary.Outcome outcome, @Size(max = 2000) String diagnosisSummary,
                          @Size(max = 4000) String courseInHospital, @Size(max = 1000) String conditionAtDischarge,
                          @Size(max = 4000) String advice, LocalDate followUpOn) {}

    record SummaryView(DischargeSummary.Outcome outcome, String diagnosisSummary, String courseInHospital, String conditionAtDischarge,
                       String advice, LocalDate followUpOn, String signedByName, Instant signedAt) {
        static SummaryView of(DischargeSummary s) {
            return new SummaryView(s.outcome, s.diagnosisSummary, s.courseInHospital, s.conditionAtDischarge, s.advice, s.followUpOn,
                    s.signedByName, s.signedAt);
        }
    }

    record BedChargeView(UUID billId, int nights, BigDecimal total, int unpricedNights) {}

    record StayView(String bedCode, String wardName, Instant fromAt, Instant toAt, String reason, String movedByName) {}

    record AdmissionView(UUID id, String admissionNumber, PatientSummary patient, UUID encounterId, UUID facilityId, String doctorName,
                         UUID bedId, String bedCode, String wardName, Admission.Status status, String reason, Instant admittedAt,
                         Instant dischargedAt, List<StayView> stays, SummaryView summary) {}

    record DoseRecord(UUID id, DoseStatus status, String note, Instant administeredAt, String nurseName, String errorReason, String witnessName) {}

    record MarLine(UUID prescriptionId, int line, String drugName, String strength, String route, String dose, String frequency,
                   String instructions, boolean cancelled, boolean courseComplete, int givenToday, List<DoseRecord> records) {}
}

@RestController
@RequestMapping("/api/v1/inpatient/admissions")
@Tag(name = "Inpatient")
class InpatientController {

    private final InpatientService inpatient;

    InpatientController(InpatientService inpatient) {
        this.inpatient = inpatient;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('admission.read')")
    List<InpatientApi.AdmissionView> list(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) UUID patientId) {
        if (facilityId == null && patientId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FILTER_REQUIRED", "Give facilityId or patientId");
        }
        return inpatient.list(facilityId, patientId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('admission.read')")
    InpatientApi.AdmissionView get(@PathVariable UUID id) {
        return inpatient.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('admission.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    InpatientApi.AdmissionView admit(@Valid @RequestBody InpatientApi.AdmitRequest req) {
        return inpatient.admit(req);
    }

    @PostMapping("/{id}/transfer")
    @PreAuthorize("hasAuthority('admission.manage')")
    InpatientApi.AdmissionView transfer(@PathVariable UUID id, @Valid @RequestBody InpatientApi.BedMoveRequest req) {
        return inpatient.transfer(id, req);
    }

    /** Interim bill for the nights not yet billed. Discharge does this by itself. */
    @PostMapping("/{id}/charges")
    @PreAuthorize("hasAuthority('billing.create')")
    InpatientApi.BedChargeView billNights(@PathVariable UUID id) {
        return inpatient.billNights(id);
    }

    @GetMapping("/{id}/mar")
    @PreAuthorize("hasAuthority('encounter.read')")
    List<InpatientApi.MarLine> mar(@PathVariable UUID id) {
        return inpatient.mar(id);
    }

    @PostMapping("/{id}/mar")
    @PreAuthorize("hasAuthority('mar.write')")
    @ResponseStatus(HttpStatus.CREATED)
    List<InpatientApi.MarLine> recordDose(@PathVariable UUID id, @Valid @RequestBody InpatientApi.DoseRequest req) {
        return inpatient.recordDose(id, req);
    }

    @PostMapping("/{id}/mar/{recordId}/error")
    @PreAuthorize("hasAuthority('mar.write')")
    List<InpatientApi.MarLine> doseError(@PathVariable UUID id, @PathVariable UUID recordId,
                                         @Valid @RequestBody InpatientApi.DoseErrorRequest req) {
        return inpatient.markError(id, recordId, req.reason());
    }

    @PutMapping("/{id}/discharge-summary")
    @PreAuthorize("hasAuthority('discharge.write')")
    InpatientApi.AdmissionView saveSummary(@PathVariable UUID id, @Valid @RequestBody InpatientApi.SummaryRequest req) {
        return inpatient.saveSummary(id, req);
    }

    @PostMapping("/{id}/discharge")
    @PreAuthorize("hasAuthority('discharge.write')")
    InpatientApi.AdmissionView discharge(@PathVariable UUID id) {
        return inpatient.discharge(id);
    }
}
