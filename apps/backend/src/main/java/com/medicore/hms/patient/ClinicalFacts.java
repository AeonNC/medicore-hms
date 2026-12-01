package com.medicore.hms.patient;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "patient", name = "allergy")
@SQLRestriction("deleted_at is null")
class Allergy extends BaseEntity {

    enum Category { DRUG, FOOD, ENVIRONMENT, OTHER }
    enum Severity { MILD, MODERATE, SEVERE }

    UUID patientId;
    String substance;
    @Enumerated(EnumType.STRING) Category category;
    @Enumerated(EnumType.STRING) Severity severity;
    String reaction;
    boolean active = true;
}

@Entity
@Table(schema = "patient", name = "consent")
@SQLRestriction("deleted_at is null")
class Consent extends BaseEntity {

    enum Purpose { ABDM_SHARING, RESEARCH, SMS_WHATSAPP, TELECONSULTATION }

    UUID patientId;
    @Enumerated(EnumType.STRING) Purpose purpose;
    boolean granted;
    String noticeVersion;
    String evidence;
    Instant withdrawnAt;
}

interface PatientRepository extends JpaRepository<Patient, UUID> {

    List<Patient> findByMrn(String mrn);

    List<Patient> findByPhoneHash(String phoneHash);

    @Query("select p from Patient p join p.identifiers i where i.valueHash = :hash")
    List<Patient> findByIdentifierHash(String hash);

    /** The name starts with what was typed. Uses the ordinary index, so it is quick however many patients there are. */
    @Query(value = """
            select * from patient.patient
            where deleted_at is null and search_name like lower(:name) || '%' escape '\\'
            order by search_name limit 20""", nativeQuery = true)
    List<Patient> searchByNameStart(String name);

    /** The typed text is somewhere in the name, such as a surname alone. Not ranked, so it can stop at the first twenty. */
    @Query(value = """
            select * from patient.patient
            where deleted_at is null and search_name like '%' || lower(:name) || '%' escape '\\'
            limit 20""", nativeQuery = true)
    List<Patient> searchByNameContaining(String name);

    /** Close spellings, best first. Slow on a big table, so it only runs when the quicker searches found too few. */
    @Query(value = """
            select * from patient.patient
            where deleted_at is null and search_name % lower(:name)
            order by similarity(search_name, lower(:name)) desc limit 20""", nativeQuery = true)
    List<Patient> searchByNameFuzzy(String name);

    @Query(value = "select nextval('patient.mrn_seq')", nativeQuery = true)
    long nextMrnNumber();
}

interface AllergyRepository extends JpaRepository<Allergy, UUID> {
    List<Allergy> findByPatientIdOrderByActiveDescCreatedAtDesc(UUID patientId);
}

interface ConsentRepository extends JpaRepository<Consent, UUID> {
    List<Consent> findByPatientIdOrderByCreatedAtDesc(UUID patientId);
}

interface BreakGlassRepository extends JpaRepository<BreakGlass, UUID> {
    boolean existsByPatientIdAndUserIdAndExpiresAtAfter(UUID patientId, UUID userId, Instant now);
}

@Entity
@Table(schema = "patient", name = "break_glass")
class BreakGlass {

    enum ReasonCode { EMERGENCY_CARE, CONTINUITY_OF_CARE, PATIENT_REQUEST, OTHER }

    @jakarta.persistence.Id UUID id = com.medicore.hms.platform.Uuid7.next();
    UUID patientId;
    UUID userId;
    @Enumerated(EnumType.STRING) ReasonCode reasonCode;
    String reason;
    Instant expiresAt;
    Instant createdAt = Instant.now();
}
