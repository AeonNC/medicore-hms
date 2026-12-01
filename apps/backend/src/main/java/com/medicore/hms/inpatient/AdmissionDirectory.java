package com.medicore.hms.inpatient;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What other modules may ask about inpatients. */
@Service
public class AdmissionDirectory {

    public record Stay(UUID admissionId, UUID patientId, UUID bedId, UUID facilityId, boolean admitted) {}

    private final AdmissionRepository admissions;

    AdmissionDirectory(AdmissionRepository admissions) {
        this.admissions = admissions;
    }

    @Transactional(readOnly = true)
    public Optional<Stay> stay(UUID admissionId) {
        return admissions.findById(admissionId).map(AdmissionDirectory::stay);
    }

    /** Everyone in a bed at the facility now. Callers check permissions and record access. */
    @Transactional(readOnly = true)
    public List<Stay> current(UUID facilityId) {
        return admissions.findByFacilityIdAndStatusOrderByAdmittedAt(facilityId, Admission.Status.ADMITTED).stream()
                .map(AdmissionDirectory::stay).toList();
    }

    private static Stay stay(Admission a) {
        return new Stay(a.getId(), a.patientId, a.bedId, a.facilityId, a.status == Admission.Status.ADMITTED);
    }

    @Transactional(readOnly = true)
    public boolean isAdmitted(UUID patientId) {
        return admissions.existsByPatientIdAndStatus(patientId, Admission.Status.ADMITTED);
    }
}
