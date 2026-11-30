package com.medicore.hms.clinical;

import com.medicore.hms.platform.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** What order-taking modules (laboratory, imaging) need to know about a visit or stay. */
@Service
public class EncounterDirectory {

    public record Summary(UUID id, UUID patientId, UUID facilityId, boolean open) {}

    private final EncounterRepository encounters;

    EncounterDirectory(EncounterRepository encounters) {
        this.encounters = encounters;
    }

    @Transactional(readOnly = true)
    public Summary require(UUID encounterId) {
        Encounter e = encounters.findById(encounterId).orElseThrow(() -> ApiException.notFound("Visit"));
        return new Summary(e.getId(), e.patientId, e.facilityId, e.status == Encounter.Status.OPEN);
    }
}
