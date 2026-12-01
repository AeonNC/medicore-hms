package com.medicore.hms.inpatient;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Entity
@Table(schema = "inpatient", name = "admission")
@SQLRestriction("deleted_at is null")
class Admission extends BaseEntity {

    enum Status { ADMITTED, DISCHARGED, CANCELLED }

    String admissionNumber;
    UUID patientId;
    UUID encounterId;
    UUID facilityId;
    UUID doctorId;
    UUID bedId;
    @Enumerated(EnumType.STRING) Status status = Status.ADMITTED;
    String reason;
    Instant admittedAt = Instant.now();
    Instant dischargedAt;
    String cancelReason;
}

@Entity
@Table(schema = "inpatient", name = "discharge_summary")
@SQLRestriction("deleted_at is null")
class DischargeSummary extends BaseEntity {

    enum Outcome { ROUTINE, AGAINST_ADVICE, REFERRED, DECEASED }

    UUID admissionId;
    @Enumerated(EnumType.STRING) Outcome outcome;
    String diagnosisSummary;
    String courseInHospital;
    String conditionAtDischarge;
    String advice;
    LocalDate followUpOn;
    String signedByName;
    Instant signedAt;
}

interface AdmissionRepository extends JpaRepository<Admission, UUID> {
    List<Admission> findByFacilityIdAndStatusOrderByAdmittedAt(UUID facilityId, Admission.Status status);
    List<Admission> findByPatientIdOrderByAdmittedAtDesc(UUID patientId);
    boolean existsByPatientIdAndStatus(UUID patientId, Admission.Status status);
}

interface DischargeSummaryRepository extends JpaRepository<DischargeSummary, UUID> {
    Optional<DischargeSummary> findByAdmissionId(UUID admissionId);
}
