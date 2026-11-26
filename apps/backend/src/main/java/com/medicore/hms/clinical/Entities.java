package com.medicore.hms.clinical;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.BaseEntity;
import com.medicore.hms.platform.Uuid7;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@Entity
@Table(schema = "clinical", name = "encounter")
@SQLRestriction("deleted_at is null")
class Encounter extends BaseEntity {

    enum Status { OPEN, FINISHED, CANCELLED }
    enum Priority { IMMEDIATE, URGENT, STANDARD }

    UUID patientId;
    UUID appointmentId;
    UUID doctorId;
    UUID facilityId;
    String type = "OPD";
    @Enumerated(EnumType.STRING) Status status = Status.OPEN;
    @Enumerated(EnumType.STRING) Priority triagePriority;
    String chiefComplaint;
    LocalDate followUpOn;
    String followUpAdvice;
    Instant startedAt = Instant.now();
    Instant finishedAt;

    void requireOpen() {
        if (status != Status.OPEN) throw new ApiException(HttpStatus.CONFLICT, "ENCOUNTER_CLOSED", "This visit is " + status.name().toLowerCase());
    }
}

/** Append-only: never updated or deleted, so it carries no audit/version columns of its own. */
@Entity
@Table(schema = "clinical", name = "vital_sign")
class VitalSign {
    @Id UUID id = Uuid7.next();
    UUID encounterId;
    UUID patientId;
    Instant recordedAt = Instant.now();
    UUID recordedBy;
    String recorderName;
    @Column(name = "temperature_c") BigDecimal temperatureC;
    Integer pulseBpm;
    Integer respRate;
    Integer systolicMmhg;
    Integer diastolicMmhg;
    Integer spo2Pct;
    BigDecimal weightKg;
    BigDecimal heightCm;
}

@Entity
@Table(schema = "clinical", name = "clinical_note")
@SQLRestriction("deleted_at is null")
class ClinicalNote extends BaseEntity {

    enum Status { DRAFT, SIGNED, AMENDED }

    UUID encounterId;
    UUID patientId;
    UUID authorId;
    String authorName;
    @Enumerated(EnumType.STRING) Status status = Status.DRAFT;
    String history;
    String examination;
    String assessment;
    String plan;
    UUID amendsId;
    Instant signedAt;
}

@Entity
@Table(schema = "clinical", name = "diagnosis")
@SQLRestriction("deleted_at is null")
class Diagnosis extends BaseEntity {

    enum Kind { PROVISIONAL, FINAL }
    enum Status { ACTIVE, ENTERED_IN_ERROR }

    UUID encounterId;
    UUID patientId;
    String icd10Code;
    @Enumerated(EnumType.STRING) Kind kind;
    boolean isPrimary;
    @Enumerated(EnumType.STRING) Status status = Status.ACTIVE;
    String recorderName;
}

@Entity
@Table(schema = "clinical", name = "prescription")
@SQLRestriction("deleted_at is null")
class Prescription extends BaseEntity {

    enum Status { ACTIVE, PARTIALLY_DISPENSED, DISPENSED, CANCELLED }

    UUID encounterId;
    UUID patientId;
    String prescriberName;
    @Enumerated(EnumType.STRING) Status status = Status.ACTIVE;
    String notes;
    String allergyOverride;
    String cancelReason;

    @ElementCollection
    @CollectionTable(schema = "clinical", name = "prescription_item", joinColumns = @JoinColumn(name = "prescription_id"))
    @OrderColumn(name = "line_no")
    List<PrescriptionLine> items = new ArrayList<>();

    enum Form { TABLET, CAPSULE, SYRUP, INJECTION, DROPS, OINTMENT, INHALER, OTHER }
    enum Route { ORAL, IV, IM, SC, TOPICAL, INHALED, EYE, EAR, NASAL, OTHER }
    enum Frequency { OD, BD, TDS, QID, HS, SOS, STAT, WEEKLY }

    @Embeddable
    record PrescriptionLine(String drugName, String strength, @Enumerated(EnumType.STRING) Form form, @Enumerated(EnumType.STRING) Route route,
                String dose, @Enumerated(EnumType.STRING) Frequency frequency, int durationDays, String instructions) {}
}

@Entity
@Table(schema = "clinical", name = "referral")
@SQLRestriction("deleted_at is null")
class Referral extends BaseEntity {

    enum Urgency { ROUTINE, URGENT }

    UUID encounterId;
    UUID patientId;
    UUID toDepartmentId;
    @Enumerated(EnumType.STRING) Urgency urgency;
    String reason;
    String referrerName;
}

@Entity
@Table(schema = "clinical", name = "icd10")
@org.hibernate.annotations.Immutable
class Icd10 {
    @Id String code;
    String title;
    boolean demo;
}

interface EncounterRepository extends JpaRepository<Encounter, UUID> {
    Optional<Encounter> findByAppointmentId(UUID appointmentId);
    List<Encounter> findByFacilityIdAndStartedAtBetweenOrderByStartedAt(UUID facilityId, Instant from, Instant to);
    List<Encounter> findByPatientIdOrderByStartedAtDesc(UUID patientId);
}

interface VitalSignRepository extends JpaRepository<VitalSign, UUID> {
    List<VitalSign> findByEncounterIdOrderByRecordedAtDesc(UUID encounterId);
    List<VitalSign> findByEncounterIdIn(Collection<UUID> encounterIds);
}

interface NoteRepository extends JpaRepository<ClinicalNote, UUID> {
    List<ClinicalNote> findByEncounterIdOrderByCreatedAt(UUID encounterId);
}

interface DiagnosisRepository extends JpaRepository<Diagnosis, UUID> {
    List<Diagnosis> findByEncounterIdOrderByCreatedAt(UUID encounterId);
}

interface PrescriptionRepository extends JpaRepository<Prescription, UUID> {
    List<Prescription> findByEncounterIdOrderByCreatedAt(UUID encounterId);

    @Query("""
            select p from Prescription p where p.status in :statuses
            and p.encounterId in (select e.id from Encounter e where e.facilityId = :facilityId) order by p.createdAt""")
    List<Prescription> pending(UUID facilityId, Collection<Prescription.Status> statuses);
}

interface ReferralRepository extends JpaRepository<Referral, UUID> {
    List<Referral> findByEncounterIdOrderByCreatedAt(UUID encounterId);
}

interface Icd10Repository extends JpaRepository<Icd10, String> {
    @Query(value = """
            select * from clinical.icd10
            where code ilike :q || '%' or lower(title) like '%' || lower(:q) || '%' or lower(title) % lower(:q)
            order by (code ilike :q || '%') desc, similarity(lower(title), lower(:q)) desc limit 20""", nativeQuery = true)
    List<Icd10> search(String q);
}
