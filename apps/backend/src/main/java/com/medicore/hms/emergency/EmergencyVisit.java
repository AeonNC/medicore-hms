package com.medicore.hms.emergency;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "emergency", name = "visit")
@SQLRestriction("deleted_at is null")
class EmergencyVisit extends BaseEntity {

    enum ArrivalMode { WALK_IN, AMBULANCE, POLICE, REFERRAL, OTHER }

    /** Declared most urgent first: the board sorts by this order. */
    enum Category { IMMEDIATE, VERY_URGENT, URGENT, STANDARD, NON_URGENT }

    enum Status { WAITING, IN_TREATMENT, CLOSED }

    enum Outcome { DISCHARGED, ADMITTED, TRANSFERRED, LEFT_BEFORE_COMPLETION, DECEASED }

    String visitNumber;
    UUID patientId;
    UUID encounterId;
    UUID facilityId;
    UUID doctorId;
    Instant arrivedAt = Instant.now();
    @Enumerated(EnumType.STRING) ArrivalMode arrivalMode;
    String complaint;
    boolean unidentified;
    String description;
    @Enumerated(EnumType.STRING) Category category;
    @Enumerated(EnumType.STRING) Status status = Status.WAITING;
    String bay;
    @Enumerated(EnumType.STRING) Outcome outcome;
    String outcomeNote;
    Instant closedAt;
    UUID matchedTo;
}

interface EmergencyVisitRepository extends JpaRepository<EmergencyVisit, UUID> {

    /** Everyone still here, and those who left in the last day. */
    @Query("""
            select v from EmergencyVisit v where v.facilityId = :facilityId
            and (v.status <> com.medicore.hms.emergency.EmergencyVisit.Status.CLOSED or v.closedAt >= :since)""")
    List<EmergencyVisit> board(UUID facilityId, Instant since);

    boolean existsByPatientIdAndStatusNot(UUID patientId, EmergencyVisit.Status status);
}
