package com.medicore.hms.clinical;

import com.medicore.hms.inventory.DrugNames;
import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.scheduling.AppointmentEvents;
import com.medicore.hms.scheduling.SchedulingService;
import com.medicore.hms.workforce.StaffDirectory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static com.medicore.hms.clinical.ClinicalApi.*;

@Service
class ClinicalService {

    private final EncounterRepository encounters;
    private final VitalSignRepository vitals;
    private final NoteRepository notes;
    private final DiagnosisRepository diagnoses;
    private final PrescriptionRepository prescriptions;
    private final ReferralRepository referrals;
    private final Icd10Repository icd10;
    private final PatientService patients;
    private final StaffDirectory staff;
    private final SchedulingService scheduling;
    private final AuditSink audit;
    private final ZoneId zone;

    private final DrugNames drugNames;

    ClinicalService(EncounterRepository encounters, VitalSignRepository vitals, NoteRepository notes, DiagnosisRepository diagnoses,
                    PrescriptionRepository prescriptions, ReferralRepository referrals, Icd10Repository icd10, PatientService patients,
                    StaffDirectory staff, SchedulingService scheduling, AuditSink audit, DrugNames drugNames, @Value("${medicore.timezone}") String zone) {
        this.encounters = encounters;
        this.vitals = vitals;
        this.notes = notes;
        this.diagnoses = diagnoses;
        this.prescriptions = prescriptions;
        this.referrals = referrals;
        this.icd10 = icd10;
        this.patients = patients;
        this.staff = staff;
        this.scheduling = scheduling;
        this.audit = audit;
        this.drugNames = drugNames;
        this.zone = ZoneId.of(zone);
    }

    // ---- lifecycle driven by scheduling ------------------------------------------------------------

    @EventListener
    void onCheckedIn(AppointmentEvents.CheckedIn e) {
        if (encounters.findByAppointmentId(e.appointmentId()).isPresent()) return;
        Encounter enc = new Encounter();
        enc.patientId = e.patientId();
        enc.appointmentId = e.appointmentId();
        enc.doctorId = e.doctorId();
        enc.facilityId = e.facilityId();
        encounters.save(enc);
    }

    @EventListener
    void onCancelled(AppointmentEvents.Cancelled e) {
        encounters.findByAppointmentId(e.appointmentId()).filter(x -> x.status == Encounter.Status.OPEN)
                .ifPresent(x -> x.status = Encounter.Status.CANCELLED);
    }

    // ---- reading -----------------------------------------------------------------------------------

    @Transactional // not read-only: opening a patient's history is audited
    List<EncounterSummary> list(UUID facilityId, UUID patientId, LocalDate day) {
        LocalDate date = day != null ? day : LocalDate.now(zone);
        if (patientId == null) FacilityScope.require(facilityId, "encounter.read");
        else patients.assertAccess(patientId, "ENCOUNTER_LIST");
        List<Encounter> found = (patientId != null
                ? encounters.findByPatientIdOrderByStartedAtDesc(patientId)
                : encounters.findByFacilityIdAndStartedAtBetweenOrderByStartedAt(facilityId,
                        date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant()))
                .stream().filter(x -> FacilityScope.allows(x.facilityId, "encounter.read") && (patientId != null || x.type.equals("OPD"))).toList();
        var people = patients.summaries(found.stream().map(x -> x.patientId).toList());
        var doctors = staff.summaries(found.stream().map(x -> x.doctorId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        Set<UUID> withVitals = new HashSet<>();
        vitals.findByEncounterIdIn(found.stream().map(Encounter::getId).toList()).forEach(v -> withVitals.add(v.encounterId));
        return found.stream().map(x -> new EncounterSummary(x.getId(), people.get(x.patientId), x.appointmentId,
                Optional.ofNullable(doctors.get(x.doctorId)).map(StaffDirectory.StaffSummary::fullName).orElse(null),
                x.status, x.triagePriority, hidden.contains(x.patientId) ? "Restricted" : x.chiefComplaint, x.startedAt, withVitals.contains(x.getId()))).toList();
    }

    @Transactional
    EncounterView get(UUID id) {
        Encounter e = encounter(id, "encounter.read", "ENCOUNTER_VIEW");
        return view(e);
    }

    @Transactional
    EncounterView byAppointment(UUID appointmentId) {
        Encounter e = encounters.findByAppointmentId(appointmentId).orElseThrow(() -> ApiException.notFound("Visit for this appointment"));
        FacilityScope.require(e.facilityId, "encounter.read");
        patients.assertAccess(e.patientId, "ENCOUNTER_VIEW");
        return view(e);
    }

    @Transactional(readOnly = true)
    List<CodeView> searchIcd10(String q) {
        return icd10.search(q.trim()).stream().map(c -> new CodeView(c.code, c.title, c.demo)).toList();
    }

    // ---- nursing -----------------------------------------------------------------------------------

    @Transactional
    EncounterView triage(UUID id, TriageRequest req) {
        Encounter e = encounter(id, "vitals.write", "TRIAGE");
        e.requireOpen();
        e.triagePriority = req.priority();
        e.chiefComplaint = req.chiefComplaint().trim();
        return view(e);
    }

    @Transactional
    EncounterView recordVitals(UUID id, VitalsRequest req) {
        Encounter e = encounter(id, "vitals.write", "VITALS_RECORD");
        e.requireOpen();
        if (req.systolicMmhg() != null && req.diastolicMmhg() != null && req.diastolicMmhg() >= req.systolicMmhg()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPLAUSIBLE_BP", "Diastolic pressure must be lower than systolic");
        }
        VitalSign v = new VitalSign();
        v.encounterId = id;
        v.patientId = e.patientId;
        v.recordedBy = CurrentUser.id().orElseThrow();
        v.recorderName = CurrentUser.name();
        v.temperatureC = req.temperatureC();
        v.pulseBpm = req.pulseBpm();
        v.respRate = req.respRate();
        v.systolicMmhg = req.systolicMmhg();
        v.diastolicMmhg = req.diastolicMmhg();
        v.spo2Pct = req.spo2Pct();
        v.weightKg = req.weightKg();
        v.heightCm = req.heightCm();
        if (v.temperatureC == null && v.pulseBpm == null && v.respRate == null && v.systolicMmhg == null && v.diastolicMmhg == null
                && v.spo2Pct == null && v.weightKg == null && v.heightCm == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_VITALS", "Enter at least one measurement");
        }
        vitals.save(v);
        return view(e);
    }

    // ---- doctor ------------------------------------------------------------------------------------

    /** Creates or updates the signed-in author's draft note for this visit. */
    @Transactional
    EncounterView saveNote(UUID id, NoteRequest req) {
        Encounter e = encounter(id, "note.write", "NOTE_WRITE");
        UUID me = CurrentUser.id().orElseThrow();
        ClinicalNote n = req.noteId() == null ? null : notes.findById(req.noteId())
                .filter(x -> x.encounterId.equals(id)).orElseThrow(() -> ApiException.notFound("Note"));
        if (n == null) {
            e.requireOpen(); // after the visit only amendments of signed notes are allowed
            n = new ClinicalNote();
            n.encounterId = id;
            n.patientId = e.patientId;
            n.authorId = me;
            n.authorName = CurrentUser.name();
        } else if (n.status != ClinicalNote.Status.DRAFT || !n.authorId.equals(me)) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTE_LOCKED", "Signed notes cannot be edited; write an amendment instead");
        }
        n.history = req.history();
        n.examination = req.examination();
        n.assessment = req.assessment();
        n.plan = req.plan();
        notes.save(n);
        return view(e);
    }

    @Transactional
    EncounterView signNote(UUID id, UUID noteId) {
        Encounter e = encounter(id, "note.write", "NOTE_SIGN");
        ClinicalNote n = notes.findById(noteId).filter(x -> x.encounterId.equals(id)).orElseThrow(() -> ApiException.notFound("Note"));
        if (n.status != ClinicalNote.Status.DRAFT || !n.authorId.equals(CurrentUser.id().orElseThrow())) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTE_LOCKED", "Only the author can sign their own draft");
        }
        if (isBlank(n.history) && isBlank(n.examination) && isBlank(n.assessment) && isBlank(n.plan)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_NOTE", "Write the note before signing it");
        }
        n.status = ClinicalNote.Status.SIGNED;
        n.signedAt = Instant.now();
        if (n.amendsId != null) notes.findById(n.amendsId).ifPresent(old -> old.status = ClinicalNote.Status.AMENDED);
        return view(e);
    }

    /** Starts an amendment: a new draft pre-filled from the signed note. The original stays readable as AMENDED. */
    @Transactional
    EncounterView amendNote(UUID id, UUID noteId) {
        Encounter e = encounter(id, "note.write", "NOTE_AMEND");
        ClinicalNote old = notes.findById(noteId).filter(x -> x.encounterId.equals(id)).orElseThrow(() -> ApiException.notFound("Note"));
        if (old.status != ClinicalNote.Status.SIGNED) throw new ApiException(HttpStatus.CONFLICT, "NOT_SIGNED", "Only a signed note can be amended");
        ClinicalNote n = new ClinicalNote();
        n.encounterId = id;
        n.patientId = e.patientId;
        n.authorId = CurrentUser.id().orElseThrow();
        n.authorName = CurrentUser.name();
        n.history = old.history;
        n.examination = old.examination;
        n.assessment = old.assessment;
        n.plan = old.plan;
        n.amendsId = old.getId();
        notes.save(n);
        return view(e);
    }

    @Transactional
    EncounterView addDiagnosis(UUID id, DiagnosisRequest req) {
        Encounter e = encounter(id, "diagnosis.write", "DIAGNOSIS_ADD");
        e.requireOpen();
        String code = req.code().trim().toUpperCase();
        if (!icd10.existsById(code)) throw new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_ICD10", "Unknown ICD-10 code " + code);
        if (req.primary()) {
            diagnoses.findByEncounterIdOrderByCreatedAt(id).forEach(d -> d.isPrimary = false);
        }
        Diagnosis d = new Diagnosis();
        d.encounterId = id;
        d.patientId = e.patientId;
        d.icd10Code = code;
        d.kind = req.kind();
        d.isPrimary = req.primary();
        d.recorderName = CurrentUser.name();
        diagnoses.save(d);
        return view(e);
    }

    /** Diagnoses are never deleted: a wrong entry is marked and stays visible in the record. */
    @Transactional
    EncounterView diagnosisInError(UUID id, UUID diagnosisId) {
        Encounter e = encounter(id, "diagnosis.write", "DIAGNOSIS_IN_ERROR");
        Diagnosis d = diagnoses.findById(diagnosisId).filter(x -> x.encounterId.equals(id)).orElseThrow(() -> ApiException.notFound("Diagnosis"));
        d.status = Diagnosis.Status.ENTERED_IN_ERROR;
        d.isPrimary = false;
        return view(e);
    }

    @Transactional
    EncounterView prescribe(UUID id, PrescriptionRequest req) {
        Encounter e = encounter(id, "prescription.write", "PRESCRIPTION_CREATE");
        e.requireOpen();
        List<String> allergies = patients.activeDrugAllergies(e.patientId);
        List<String> clashes = req.items().stream().map(PrescriptionItemInput::drugName)
                .filter(drug -> allergies.stream().anyMatch(a -> drugNames.mayBeSame(drug, a))).toList();
        boolean overridden = req.allergyOverride() != null && req.allergyOverride().trim().length() >= 10;
        if (!clashes.isEmpty() && !overridden) {
            throw new ApiException(HttpStatus.CONFLICT, "ALLERGY_CONFLICT",
                    "The patient has a recorded allergy that matches: " + String.join(", ", clashes),
                    Map.of("drugs", clashes, "allergies", allergies));
        }
        Prescription p = new Prescription();
        p.encounterId = id;
        p.patientId = e.patientId;
        p.prescriberName = CurrentUser.name();
        p.notes = req.notes();
        p.allergyOverride = clashes.isEmpty() ? null : req.allergyOverride().trim();
        req.items().forEach(i -> p.items.add(new Prescription.PrescriptionLine(i.drugName().trim(), i.strength(), i.form(), i.route(), i.dose().trim(),
                i.frequency(), i.durationDays(), i.instructions())));
        prescriptions.save(p);
        if (!clashes.isEmpty()) {
            audit.recordPatient("ALLERGY_OVERRIDE", e.patientId, "SUCCESS", Map.of("prescriptionId", p.getId().toString()));
        }
        return view(e);
    }

    @Transactional
    EncounterView cancelPrescription(UUID id, UUID prescriptionId, String reason) {
        Encounter e = encounter(id, "prescription.write", "PRESCRIPTION_CANCEL");
        Prescription p = prescriptions.findById(prescriptionId).filter(x -> x.encounterId.equals(id))
                .orElseThrow(() -> ApiException.notFound("Prescription"));
        if (p.status != Prescription.Status.ACTIVE) throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION", "Prescription is " + p.status);
        p.status = Prescription.Status.CANCELLED;
        p.cancelReason = reason.trim();
        return view(e);
    }

    @Transactional
    EncounterView refer(UUID id, ReferralRequest req) {
        Encounter e = encounter(id, "referral.write", "REFERRAL_CREATE");
        e.requireOpen();
        Referral r = new Referral();
        r.encounterId = id;
        r.patientId = e.patientId;
        r.toDepartmentId = req.toDepartmentId();
        r.urgency = req.urgency();
        r.reason = req.reason().trim();
        r.referrerName = CurrentUser.name();
        referrals.save(r);
        return view(e);
    }

    /** Closes the visit: needs a signed note and no open drafts; completes the appointment and queue token. */
    @Transactional
    EncounterView finish(UUID id, FinishRequest req) {
        Encounter e = encounter(id, "note.write", "ENCOUNTER_FINISH");
        e.requireOpen();
        if (e.type.equals("IPD")) throw new ApiException(HttpStatus.CONFLICT, "USE_DISCHARGE", "An inpatient visit closes at discharge");
        if (e.type.equals("EMERGENCY")) {
            throw new ApiException(HttpStatus.CONFLICT, "USE_OUTCOME", "An emergency visit closes with its outcome on the emergency board");
        }
        List<ClinicalNote> list = notes.findByEncounterIdOrderByCreatedAt(id);
        if (list.stream().noneMatch(n -> n.status == ClinicalNote.Status.SIGNED)) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTE_REQUIRED", "Sign a consultation note before finishing the visit");
        }
        if (list.stream().anyMatch(n -> n.status == ClinicalNote.Status.DRAFT)) {
            throw new ApiException(HttpStatus.CONFLICT, "DRAFT_OPEN", "Sign or discard the draft note first");
        }
        if (req.followUpOn() != null && !req.followUpOn().isAfter(LocalDate.now(zone))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FOLLOW_UP_DATE", "Follow-up must be a future date");
        }
        e.followUpOn = req.followUpOn();
        e.followUpAdvice = req.followUpAdvice();
        e.status = Encounter.Status.FINISHED;
        e.finishedAt = Instant.now();
        if (e.appointmentId != null) scheduling.completeVisit(e.appointmentId);
        return view(e);
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private Encounter encounter(UUID id, String permission, String action) {
        Encounter e = encounters.findById(id).orElseThrow(() -> ApiException.notFound("Visit"));
        FacilityScope.require(e.facilityId, permission);
        patients.assertAccess(e.patientId, action);
        return e;
    }

    /** Case-insensitive match either way round ("Amoxicillin" vs allergy "amoxicillin", "Augmentin (amoxicillin)" ...). */
    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private EncounterView view(Encounter e) {
        var patient = patients.summaries(List.of(e.patientId)).get(e.patientId);
        var doctor = staff.find(e.doctorId).map(StaffDirectory.StaffSummary::fullName).orElse(null);
        Map<String, String> titles = new HashMap<>();
        var dx = diagnoses.findByEncounterIdOrderByCreatedAt(e.getId());
        icd10.findAllById(dx.stream().map(d -> d.icd10Code).toList()).forEach(c -> titles.put(c.code, c.title));
        return new EncounterView(e.getId(), patient, e.appointmentId, e.doctorId, doctor, e.status, e.triagePriority, e.chiefComplaint,
                e.followUpOn, e.followUpAdvice, e.startedAt, e.finishedAt, e.getVersion(),
                vitals.findByEncounterIdOrderByRecordedAtDesc(e.getId()).stream().map(VitalsView::of).toList(),
                notes.findByEncounterIdOrderByCreatedAt(e.getId()).stream().map(NoteView::of).toList(),
                dx.stream().map(d -> DiagnosisView.of(d, titles.get(d.icd10Code))).toList(),
                prescriptions.findByEncounterIdOrderByCreatedAt(e.getId()).stream().map(PrescriptionView::of).toList(),
                referrals.findByEncounterIdOrderByCreatedAt(e.getId()).stream().map(ReferralView::of).toList(), e.type);
    }
}
