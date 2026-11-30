package com.medicore.hms.inpatient;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** What other modules may ask about inpatients. */
@Service
public class AdmissionDirectory {

    private final AdmissionRepository admissions;

    AdmissionDirectory(AdmissionRepository admissions) {
        this.admissions = admissions;
    }

    @Transactional(readOnly = true)
    public boolean isAdmitted(UUID patientId) {
        return admissions.existsByPatientIdAndStatus(patientId, Admission.Status.ADMITTED);
    }
}
