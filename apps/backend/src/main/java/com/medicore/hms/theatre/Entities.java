package com.medicore.hms.theatre;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "theatre", name = "theatre")
@SQLRestriction("deleted_at is null")
class Theatre extends BaseEntity {

    UUID facilityId;
    String code;
    String name;
    boolean active = true;
}

@Entity
@Table(schema = "theatre", name = "surgery")
@SQLRestriction("deleted_at is null")
class Surgery extends BaseEntity {

    enum Urgency { ELECTIVE, EMERGENCY }
    enum Status { BOOKED, IN_PROGRESS, RECOVERY, COMPLETED, CANCELLED }

    String surgeryNumber;
    UUID patientId;
    UUID encounterId;
    UUID facilityId;
    UUID theatreId;
    UUID surgeonId;
    String anaesthetist;
    String procedureName;
    @Enumerated(EnumType.STRING) Urgency urgency;
    Instant startsAt;
    Instant endsAt;
    UUID tariffId;
    @Enumerated(EnumType.STRING) Status status = Status.BOOKED;
    String cancelReason;
    UUID billId;
}

interface TheatreRepository extends JpaRepository<Theatre, UUID> {
    List<Theatre> findByFacilityIdOrderByName(UUID facilityId);

    boolean existsByFacilityIdAndCode(UUID facilityId, String code);
}

interface SurgeryRepository extends JpaRepository<Surgery, UUID> {
    List<Surgery> findByFacilityIdAndStartsAtGreaterThanEqualAndStartsAtLessThanOrderByStartsAt(UUID facilityId, Instant from, Instant to);

    List<Surgery> findByEncounterIdOrderByStartsAt(UUID encounterId);
}
