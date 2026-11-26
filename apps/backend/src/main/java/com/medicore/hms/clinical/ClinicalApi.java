package com.medicore.hms.clinical;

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

/** Request/response shapes of the OPD clinical API. */
final class ClinicalApi {

    private ClinicalApi() {}

    record TriageRequest(@NotNull Encounter.Priority priority, @NotBlank @Size(max = 300) String chiefComplaint) {}

    record VitalsRequest(@DecimalMin("25") @DecimalMax("45") BigDecimal temperatureC, @Min(20) @Max(250) Integer pulseBpm,
                         @Min(4) @Max(80) Integer respRate, @Min(40) @Max(300) Integer systolicMmhg,
                         @Min(20) @Max(200) Integer diastolicMmhg, @Min(40) @Max(100) Integer spo2Pct,
                         @DecimalMin("0.3") @DecimalMax("400") BigDecimal weightKg, @DecimalMin("20") @DecimalMax("260") BigDecimal heightCm) {}

    record NoteRequest(UUID noteId, @Size(max = 4000) String history, @Size(max = 4000) String examination,
                       @Size(max = 4000) String assessment, @Size(max = 4000) String plan) {}

    record DiagnosisRequest(@NotBlank @Size(max = 10) String code, @NotNull Diagnosis.Kind kind, boolean primary) {}

    record PrescriptionItemInput(@NotBlank @Size(max = 120) String drugName, @Size(max = 40) String strength,
                                 @NotNull Prescription.Form form, @NotNull Prescription.Route route, @NotBlank @Size(max = 40) String dose,
                                 @NotNull Prescription.Frequency frequency, @Min(1) @Max(365) int durationDays,
                                 @Size(max = 200) String instructions) {}

    record PrescriptionRequest(@NotEmpty @Size(max = 20) List<@Valid PrescriptionItemInput> items, @Size(max = 500) String notes,
                               @Size(max = 300) String allergyOverride) {}

    record ReasonRequest(@NotBlank @Size(max = 300) String reason) {}

    record ReferralRequest(@NotNull UUID toDepartmentId, @NotNull Referral.Urgency urgency, @NotBlank @Size(max = 500) String reason) {}

    record FinishRequest(LocalDate followUpOn, @Size(max = 500) String followUpAdvice) {}

    record CodeView(String code, String title, boolean demo) {}

    record EncounterSummary(UUID id, PatientSummary patient, UUID appointmentId, String doctorName, Encounter.Status status,
                            Encounter.Priority triagePriority, String chiefComplaint, Instant startedAt, boolean hasVitals) {}

    record VitalsView(UUID id, Instant recordedAt, String recorderName, BigDecimal temperatureC, Integer pulseBpm, Integer respRate,
                      Integer systolicMmhg, Integer diastolicMmhg, Integer spo2Pct, BigDecimal weightKg, BigDecimal heightCm) {
        static VitalsView of(VitalSign v) {
            return new VitalsView(v.id, v.recordedAt, v.recorderName, v.temperatureC, v.pulseBpm, v.respRate, v.systolicMmhg,
                    v.diastolicMmhg, v.spo2Pct, v.weightKg, v.heightCm);
        }
    }

    record NoteView(UUID id, ClinicalNote.Status status, UUID authorId, String authorName, String history, String examination,
                    String assessment, String plan, UUID amendsId, Instant signedAt, Instant updatedAt) {
        static NoteView of(ClinicalNote n) {
            return new NoteView(n.getId(), n.status, n.authorId, n.authorName, n.history, n.examination, n.assessment, n.plan,
                    n.amendsId, n.signedAt, n.getUpdatedAt());
        }
    }

    record DiagnosisView(UUID id, String code, String title, Diagnosis.Kind kind, boolean primary, Diagnosis.Status status, String recorderName) {
        static DiagnosisView of(Diagnosis d, String title) {
            return new DiagnosisView(d.getId(), d.icd10Code, title, d.kind, d.isPrimary, d.status, d.recorderName);
        }
    }

    record PrescriptionView(UUID id, Prescription.Status status, String prescriberName, String notes, String allergyOverride,
                            String cancelReason, List<Prescription.PrescriptionLine> items) {
        static PrescriptionView of(Prescription p) {
            return new PrescriptionView(p.getId(), p.status, p.prescriberName, p.notes, p.allergyOverride, p.cancelReason, List.copyOf(p.items));
        }
    }

    record ReferralView(UUID id, UUID toDepartmentId, Referral.Urgency urgency, String reason, String referrerName) {
        static ReferralView of(Referral r) {
            return new ReferralView(r.getId(), r.toDepartmentId, r.urgency, r.reason, r.referrerName);
        }
    }

    record EncounterView(UUID id, PatientSummary patient, UUID appointmentId, UUID doctorId, String doctorName, Encounter.Status status,
                         Encounter.Priority triagePriority, String chiefComplaint, LocalDate followUpOn, String followUpAdvice,
                         Instant startedAt, Instant finishedAt, Long version, List<VitalsView> vitals, List<NoteView> notes,
                         List<DiagnosisView> diagnoses, List<PrescriptionView> prescriptions, List<ReferralView> referrals, String type) {}
}

@RestController
@RequestMapping("/api/v1")
@Tag(name = "OPD clinical")
class ClinicalController {

    private final ClinicalService clinical;

    ClinicalController(ClinicalService clinical) {
        this.clinical = clinical;
    }

    @GetMapping("/encounters")
    @PreAuthorize("hasAuthority('encounter.read')")
    List<ClinicalApi.EncounterSummary> list(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) UUID patientId,
                                            @RequestParam(required = false) LocalDate date) {
        if (facilityId == null && patientId == null) throw new ApiException(HttpStatus.BAD_REQUEST, "FILTER_REQUIRED", "Give facilityId or patientId");
        return clinical.list(facilityId, patientId, date);
    }

    @GetMapping("/encounters/{id}")
    @PreAuthorize("hasAuthority('encounter.read')")
    ClinicalApi.EncounterView get(@PathVariable UUID id) {
        return clinical.get(id);
    }

    @GetMapping("/appointments/{appointmentId}/encounter")
    @PreAuthorize("hasAuthority('encounter.read')")
    ClinicalApi.EncounterView byAppointment(@PathVariable UUID appointmentId) {
        return clinical.byAppointment(appointmentId);
    }

    @GetMapping("/icd10")
    @PreAuthorize("hasAuthority('encounter.read')")
    List<ClinicalApi.CodeView> icd10(@RequestParam @NotBlank @Size(max = 60) String q) {
        return clinical.searchIcd10(q);
    }

    @PostMapping("/encounters/{id}/triage")
    @PreAuthorize("hasAuthority('vitals.write')")
    ClinicalApi.EncounterView triage(@PathVariable UUID id, @Valid @RequestBody ClinicalApi.TriageRequest req) {
        return clinical.triage(id, req);
    }

    @PostMapping("/encounters/{id}/vitals")
    @PreAuthorize("hasAuthority('vitals.write')")
    @ResponseStatus(HttpStatus.CREATED)
    ClinicalApi.EncounterView vitals(@PathVariable UUID id, @Valid @RequestBody ClinicalApi.VitalsRequest req) {
        return clinical.recordVitals(id, req);
    }

    @PutMapping("/encounters/{id}/note")
    @PreAuthorize("hasAuthority('note.write')")
    ClinicalApi.EncounterView saveNote(@PathVariable UUID id, @Valid @RequestBody ClinicalApi.NoteRequest req) {
        return clinical.saveNote(id, req);
    }

    @PostMapping("/encounters/{id}/notes/{noteId}/sign")
    @PreAuthorize("hasAuthority('note.write')")
    ClinicalApi.EncounterView sign(@PathVariable UUID id, @PathVariable UUID noteId) {
        return clinical.signNote(id, noteId);
    }

    @PostMapping("/encounters/{id}/notes/{noteId}/amend")
    @PreAuthorize("hasAuthority('note.write')")
    ClinicalApi.EncounterView amend(@PathVariable UUID id, @PathVariable UUID noteId) {
        return clinical.amendNote(id, noteId);
    }

    @PostMapping("/encounters/{id}/diagnoses")
    @PreAuthorize("hasAuthority('diagnosis.write')")
    @ResponseStatus(HttpStatus.CREATED)
    ClinicalApi.EncounterView diagnose(@PathVariable UUID id, @Valid @RequestBody ClinicalApi.DiagnosisRequest req) {
        return clinical.addDiagnosis(id, req);
    }

    @PostMapping("/encounters/{id}/diagnoses/{diagnosisId}/entered-in-error")
    @PreAuthorize("hasAuthority('diagnosis.write')")
    ClinicalApi.EncounterView diagnosisInError(@PathVariable UUID id, @PathVariable UUID diagnosisId) {
        return clinical.diagnosisInError(id, diagnosisId);
    }

    @PostMapping("/encounters/{id}/prescriptions")
    @PreAuthorize("hasAuthority('prescription.write')")
    @ResponseStatus(HttpStatus.CREATED)
    ClinicalApi.EncounterView prescribe(@PathVariable UUID id, @Valid @RequestBody ClinicalApi.PrescriptionRequest req) {
        return clinical.prescribe(id, req);
    }

    @PostMapping("/encounters/{id}/prescriptions/{prescriptionId}/cancel")
    @PreAuthorize("hasAuthority('prescription.write')")
    ClinicalApi.EncounterView cancelPrescription(@PathVariable UUID id, @PathVariable UUID prescriptionId,
                                                 @Valid @RequestBody ClinicalApi.ReasonRequest req) {
        return clinical.cancelPrescription(id, prescriptionId, req.reason());
    }

    @PostMapping("/encounters/{id}/referrals")
    @PreAuthorize("hasAuthority('referral.write')")
    @ResponseStatus(HttpStatus.CREATED)
    ClinicalApi.EncounterView refer(@PathVariable UUID id, @Valid @RequestBody ClinicalApi.ReferralRequest req) {
        return clinical.refer(id, req);
    }

    @PostMapping("/encounters/{id}/finish")
    @PreAuthorize("hasAuthority('note.write')")
    ClinicalApi.EncounterView finish(@PathVariable UUID id, @Valid @RequestBody ClinicalApi.FinishRequest req) {
        return clinical.finish(id, req);
    }
}
