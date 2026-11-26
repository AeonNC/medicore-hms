package com.medicore.hms.clinical;

import com.medicore.hms.platform.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/** What the pharmacy may know about prescriptions, and the one change it may make: recording dispensing progress. */
@Service
public class PrescriptionDirectory {

    public record PrescribedLine(int lineNo, String drugName, String strength, String form, String route, String dose, String frequency,
                       int durationDays, String instructions, Integer expectedQuantity) {}

    public record Info(UUID id, UUID patientId, UUID encounterId, UUID facilityId, UUID prescriberUserId, String prescriberName,
                       String status, String notes, Instant createdAt, List<PrescribedLine> lines) {}

    private static final Map<Prescription.Frequency, Integer> PER_DAY = Map.of(Prescription.Frequency.OD, 1, Prescription.Frequency.BD, 2,
            Prescription.Frequency.TDS, 3, Prescription.Frequency.QID, 4, Prescription.Frequency.HS, 1);

    private final PrescriptionRepository prescriptions;
    private final EncounterRepository encounters;

    PrescriptionDirectory(PrescriptionRepository prescriptions, EncounterRepository encounters) {
        this.prescriptions = prescriptions;
        this.encounters = encounters;
    }

    @Transactional(readOnly = true)
    public Optional<Info> find(UUID id) {
        return prescriptions.findById(id).map(this::info);
    }

    @Transactional(readOnly = true)
    public List<Info> pending(UUID facilityId) {
        return prescriptions.pending(facilityId, List.of(Prescription.Status.ACTIVE, Prescription.Status.PARTIALLY_DISPENSED))
                .stream().map(this::info).toList();
    }

    @Transactional
    public void recordDispensing(UUID id, boolean complete) {
        Prescription p = prescriptions.findById(id).orElseThrow(() -> ApiException.notFound("Prescription"));
        if (p.status != Prescription.Status.ACTIVE && p.status != Prescription.Status.PARTIALLY_DISPENSED) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Prescription is " + p.status.name().toLowerCase());
        }
        p.status = complete ? Prescription.Status.DISPENSED : Prescription.Status.PARTIALLY_DISPENSED;
    }

    private Info info(Prescription p) {
        UUID facility = encounters.findById(p.encounterId).map(e -> e.facilityId).orElse(null);
        List<PrescribedLine> lines = new ArrayList<>();
        for (int i = 0; i < p.items.size(); i++) {
            var it = p.items.get(i);
            lines.add(new PrescribedLine(i, it.drugName(), it.strength(), it.form().name(), it.route().name(), it.dose(), it.frequency().name(),
                    it.durationDays(), it.instructions(), expected(it)));
        }
        return new Info(p.getId(), p.patientId, p.encounterId, facility, p.getCreatedBy(), p.prescriberName, p.status.name(), p.notes,
                p.getCreatedAt(), lines);
    }

    /** Countable units for tablets/capsules on a fixed schedule; null when the pharmacist decides (syrups, SOS, weekly). */
    private static Integer expected(Prescription.PrescriptionLine it) {
        if (it.frequency() == Prescription.Frequency.STAT) return 1;
        Integer perDay = PER_DAY.get(it.frequency());
        boolean countable = it.form() == Prescription.Form.TABLET || it.form() == Prescription.Form.CAPSULE;
        return perDay != null && countable ? perDay * it.durationDays() : null;
    }
}
