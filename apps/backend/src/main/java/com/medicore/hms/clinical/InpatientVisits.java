package com.medicore.hms.clinical;

import com.medicore.hms.platform.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** What the inpatient module may do with the clinical record: open and close the stay's visit, and read its orders. */
@Service
public class InpatientVisits {

    /** One prescribed line. {@code allergyOverridden}: the prescriber already gave a reason for prescribing despite an allergy. */
    public record InpatientOrder(UUID prescriptionId, int lineNo, String drugName, String strength, String route, String dose,
                                 String frequency, int durationDays, String instructions, Instant orderedAt, boolean cancelled,
                                 boolean allergyOverridden) {}

    private final EncounterRepository encounters;
    private final PrescriptionRepository prescriptions;
    private final NoteRepository notes;

    InpatientVisits(EncounterRepository encounters, PrescriptionRepository prescriptions, NoteRepository notes) {
        this.encounters = encounters;
        this.prescriptions = prescriptions;
        this.notes = notes;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID open(UUID patientId, UUID doctorId, UUID facilityId, String complaint) {
        Encounter e = new Encounter();
        e.type = "IPD";
        e.patientId = patientId;
        e.doctorId = doctorId;
        e.facilityId = facilityId;
        e.chiefComplaint = complaint;
        return encounters.saveAndFlush(e).getId(); // flushed: the admission row references it
    }

    /** Closes the stay's visit at discharge. Unsigned notes must be signed first so nothing is left half written. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void close(UUID encounterId, LocalDate followUpOn, String advice) {
        Encounter e = encounters.findById(encounterId).orElseThrow(() -> ApiException.notFound("Visit"));
        e.requireOpen();
        if (notes.findByEncounterIdOrderByCreatedAt(encounterId).stream().anyMatch(n -> n.status == ClinicalNote.Status.DRAFT)) {
            throw new ApiException(HttpStatus.CONFLICT, "DRAFT_OPEN", "Sign the draft note before discharge");
        }
        e.followUpOn = followUpOn;
        e.followUpAdvice = advice;
        e.status = Encounter.Status.FINISHED;
        e.finishedAt = Instant.now();
    }

    /** For an admission made by mistake. The caller has checked that nothing was recorded on it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancel(UUID encounterId) {
        Encounter e = encounters.findById(encounterId).orElseThrow(() -> ApiException.notFound("Visit"));
        e.status = Encounter.Status.CANCELLED;
    }

    @Transactional(readOnly = true)
    public List<InpatientOrder> orders(UUID encounterId) {
        List<InpatientOrder> out = new ArrayList<>();
        for (Prescription p : prescriptions.findByEncounterIdOrderByCreatedAt(encounterId)) {
            for (int i = 0; i < p.items.size(); i++) {
                var l = p.items.get(i);
                out.add(new InpatientOrder(p.getId(), i, l.drugName(), l.strength(), l.route().name(), l.dose(), l.frequency().name(),
                        l.durationDays(), l.instructions(), p.getCreatedAt(), p.status == Prescription.Status.CANCELLED,
                        p.allergyOverride != null));
            }
        }
        return out;
    }
}
