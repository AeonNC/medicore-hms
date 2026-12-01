package com.medicore.hms.emergency;

import com.medicore.hms.clinical.EmergencyEncounters;
import com.medicore.hms.inpatient.AdmissionDirectory;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import com.medicore.hms.workforce.StaffDirectory;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Arrival → triage → treatment → one outcome. The clinical record itself is an ordinary visit of type EMERGENCY. */
@RestController
@RequestMapping("/api/v1/emergency/visits")
@Tag(name = "Emergency")
class EmergencyController {

    record UnidentifiedPatient(@NotNull @Pattern(regexp = "MALE|FEMALE|OTHER|UNKNOWN") String sex, @Min(0) @Max(120) int ageYears,
                               @Size(max = 300) String description) {}

    record ArrivalRequest(@NotNull UUID facilityId, @NotNull UUID doctorId, UUID patientId, @Valid UnidentifiedPatient unidentified,
                          @NotBlank @Size(max = 300) String complaint, @NotNull EmergencyVisit.ArrivalMode arrivalMode) {}

    record CategoryRequest(@NotNull EmergencyVisit.Category category) {}

    record StartRequest(@Size(max = 40) String bay) {}

    record OutcomeRequest(@NotNull EmergencyVisit.Outcome outcome, @NotBlank @Size(max = 1000) String note) {}

    record MatchPatientRequest(@NotNull UUID patientId) {}

    record EmergencyVisitView(UUID id, String visitNumber, PatientService.PatientSummary patient, UUID encounterId, UUID facilityId,
                              String doctorName, Instant arrivedAt, EmergencyVisit.ArrivalMode arrivalMode, String complaint,
                              boolean unidentified, String description, EmergencyVisit.Category category, EmergencyVisit.Status status,
                              String bay, EmergencyVisit.Outcome outcome, String outcomeNote, Instant closedAt,
                              PatientService.PatientSummary matchedTo) {}

    private final EmergencyVisitRepository visits;
    private final EmergencyEncounters encounters;
    private final PatientService patients;
    private final AdmissionDirectory admissions;
    private final StaffDirectory staff;
    private final DocumentNumbers numbers;
    private final AuditSink audit;

    EmergencyController(EmergencyVisitRepository visits, EmergencyEncounters encounters, PatientService patients,
                        AdmissionDirectory admissions, StaffDirectory staff, DocumentNumbers numbers, AuditSink audit) {
        this.visits = visits;
        this.encounters = encounters;
        this.patients = patients;
        this.admissions = admissions;
        this.staff = staff;
        this.numbers = numbers;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('emergency.read')")
    @Transactional(readOnly = true)
    List<EmergencyVisitView> board(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "emergency.read");
        // Still here first; then untriaged (they could be anything), then most urgent, then longest waiting.
        Comparator<EmergencyVisit> order = Comparator
                .comparing((EmergencyVisit v) -> v.status == EmergencyVisit.Status.CLOSED)
                .thenComparing(v -> v.category == null ? -1 : v.category.ordinal())
                .thenComparing(v -> v.arrivedAt);
        List<EmergencyVisit> found = visits.board(facilityId, Instant.now().minus(Duration.ofDays(1))).stream().sorted(order).toList();
        return views(found, patients.hiddenFromCurrentUser(found.stream().map(v -> v.patientId).toList()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('emergency.read')")
    @Transactional
    EmergencyVisitView get(@PathVariable UUID id) {
        return view(open(id, "emergency.read", "EMERGENCY_VIEW"));
    }

    /** Never blocked by a restricted record: the patient is at the door. Opening the record still needs access. */
    @PostMapping
    @PreAuthorize("hasAuthority('emergency.register')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    EmergencyVisitView arrive(@Valid @RequestBody ArrivalRequest req) {
        FacilityScope.require(req.facilityId(), "emergency.register");
        if ((req.patientId() == null) == (req.unidentified() == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PATIENT_OR_UNIDENTIFIED", "Pick a patient or register an unidentified one");
        }
        staff.find(req.doctorId())
                .filter(s -> s.active() && s.staffType().equals("DOCTOR") && s.facilityId().equals(req.facilityId()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "NOT_A_DOCTOR", "Pick an active doctor of this facility"));
        UUID patient = req.patientId();
        if (patient == null) {
            patient = patients.registerUnidentified(req.facilityId(), req.unidentified().sex(), req.unidentified().ageYears());
        } else {
            if (patients.summaries(List.of(patient)).isEmpty()) throw ApiException.notFound("Patient");
            if (visits.existsByPatientIdAndStatusNot(patient, EmergencyVisit.Status.CLOSED)) {
                throw new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_EMERGENCY", "This patient is already on the board");
            }
        }
        EmergencyVisit v = new EmergencyVisit();
        v.visitNumber = numbers.next("ER");
        v.patientId = patient;
        v.facilityId = req.facilityId();
        v.doctorId = req.doctorId();
        v.arrivalMode = req.arrivalMode();
        v.complaint = req.complaint().trim();
        v.unidentified = req.unidentified() != null;
        v.description = v.unidentified ? req.unidentified().description() : null;
        v.encounterId = encounters.open(patient, req.doctorId(), req.facilityId(), v.complaint);
        visits.saveAndFlush(v);
        audit.recordPatient("EMERGENCY_ARRIVAL", patient, "SUCCESS", Map.of("visit", v.visitNumber));
        return view(v);
    }

    @PostMapping("/{id}/triage")
    @PreAuthorize("hasAuthority('emergency.triage')")
    @Transactional
    EmergencyVisitView triage(@PathVariable UUID id, @Valid @RequestBody CategoryRequest req) {
        EmergencyVisit v = open(id, "emergency.triage", "EMERGENCY_TRIAGE");
        requireHere(v);
        v.category = req.category();
        return view(v);
    }

    @PostMapping("/{id}/start")
    @PreAuthorize("hasAuthority('emergency.triage')")
    @Transactional
    EmergencyVisitView start(@PathVariable UUID id, @Valid @RequestBody StartRequest req) {
        EmergencyVisit v = open(id, "emergency.triage", "EMERGENCY_TREATMENT");
        requireHere(v);
        v.status = EmergencyVisit.Status.IN_TREATMENT;
        v.bay = req.bay();
        return view(v);
    }

    @PostMapping("/{id}/close")
    @PreAuthorize("hasAuthority('emergency.close')")
    @Transactional
    EmergencyVisitView close(@PathVariable UUID id, @Valid @RequestBody OutcomeRequest req) {
        EmergencyVisit v = open(id, "emergency.close", "EMERGENCY_OUTCOME");
        requireHere(v);
        if (req.outcome() == EmergencyVisit.Outcome.ADMITTED && !admissions.isAdmitted(v.patientId)) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_ADMITTED", "Admit the patient to a bed first");
        }
        encounters.close(v.encounterId);
        v.status = EmergencyVisit.Status.CLOSED;
        v.outcome = req.outcome();
        v.outcomeNote = req.note().trim();
        v.closedAt = Instant.now();
        return view(v);
    }

    @PostMapping("/{id}/identify")
    @PreAuthorize("hasAuthority('emergency.register')")
    @Transactional
    EmergencyVisitView identify(@PathVariable UUID id, @Valid @RequestBody MatchPatientRequest req) {
        EmergencyVisit v = visits.findById(id).orElseThrow(() -> ApiException.notFound("Emergency visit"));
        FacilityScope.require(v.facilityId, "emergency.register");
        if (!v.unidentified || v.matchedTo != null) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Only an unmatched, unidentified arrival can be matched");
        }
        if (req.patientId().equals(v.patientId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SAME_RECORD", "Pick the patient's existing record");
        }
        // Matching copies clinical facts from one record to the other, so it needs access to both.
        patients.assertAccess(v.patientId, "PATIENT_MATCH");
        patients.assertAccess(req.patientId(), "PATIENT_MATCH");
        patients.matchRecords(v.patientId, req.patientId());
        v.matchedTo = req.patientId();
        return view(v);
    }

    private EmergencyVisit open(UUID id, String permission, String action) {
        EmergencyVisit v = visits.findById(id).orElseThrow(() -> ApiException.notFound("Emergency visit"));
        FacilityScope.require(v.facilityId, permission);
        patients.assertAccess(v.patientId, action);
        return v;
    }

    private static void requireHere(EmergencyVisit v) {
        if (v.status == EmergencyVisit.Status.CLOSED) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "This visit is closed");
    }

    private EmergencyVisitView view(EmergencyVisit v) {
        return views(List.of(v), Set.of()).getFirst();
    }

    private List<EmergencyVisitView> views(List<EmergencyVisit> list, Set<UUID> hidden) {
        List<UUID> ids = new ArrayList<>();
        list.forEach(v -> {
            ids.add(v.patientId);
            if (v.matchedTo != null) ids.add(v.matchedTo);
        });
        var people = patients.summaries(ids);
        var doctors = staff.summaries(list.stream().map(v -> v.doctorId).toList());
        return list.stream().map(v -> {
            boolean withheld = hidden.contains(v.patientId);
            return new EmergencyVisitView(v.getId(), v.visitNumber, people.get(v.patientId), v.encounterId, v.facilityId,
                    Optional.ofNullable(doctors.get(v.doctorId)).map(StaffDirectory.StaffSummary::fullName).orElse(null), v.arrivedAt,
                    v.arrivalMode, withheld ? "Restricted" : v.complaint, v.unidentified, withheld ? null : v.description, v.category,
                    v.status, v.bay, v.outcome, withheld ? null : v.outcomeNote, v.closedAt,
                    v.matchedTo == null ? null : people.get(v.matchedTo));
        }).toList();
    }
}
