package com.medicore.hms.clinical;

import com.medicore.hms.platform.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/** What the emergency module may do with the clinical record: open and close the visit behind an arrival. */
@Service
public class EmergencyEncounters {

    private final EncounterRepository encounters;
    private final NoteRepository notes;

    EmergencyEncounters(EncounterRepository encounters, NoteRepository notes) {
        this.encounters = encounters;
        this.notes = notes;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID open(UUID patientId, UUID doctorId, UUID facilityId, String complaint) {
        Encounter e = new Encounter();
        e.type = "EMERGENCY";
        e.patientId = patientId;
        e.doctorId = doctorId;
        e.facilityId = facilityId;
        e.chiefComplaint = complaint;
        return encounters.saveAndFlush(e).getId(); // flushed: the emergency visit references it
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void close(UUID encounterId) {
        Encounter e = encounters.findById(encounterId).orElseThrow(() -> ApiException.notFound("Visit"));
        e.requireOpen();
        if (notes.findByEncounterIdOrderByCreatedAt(encounterId).stream().anyMatch(n -> n.status == ClinicalNote.Status.DRAFT)) {
            throw new ApiException(HttpStatus.CONFLICT, "DRAFT_OPEN", "Sign the draft note first");
        }
        e.status = Encounter.Status.FINISHED;
        e.finishedAt = Instant.now();
    }
}
