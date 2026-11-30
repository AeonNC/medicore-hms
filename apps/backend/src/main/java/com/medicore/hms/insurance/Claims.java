package com.medicore.hms.insurance;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "insurance", name = "claim")
@SQLRestriction("deleted_at is null")
class Claim extends BaseEntity {

    enum Status { DRAFT, PREAUTH_REQUESTED, PREAUTH_APPROVED, PREAUTH_REJECTED, SUBMITTED, APPROVED, REJECTED, SETTLED }

    String claimNumber;
    UUID patientId;
    UUID facilityId;
    String insurerName;
    @Enumerated(EnumType.STRING) Status status = Status.DRAFT;
    BigDecimal preauthRequested;
    BigDecimal preauthApproved;
    String preauthReference;
    BigDecimal claimedAmount;
    BigDecimal approvedAmount;
    String note;
    String settlementReference;
}

interface ClaimRepository extends JpaRepository<Claim, UUID> {
    List<Claim> findTop200ByFacilityIdOrderByCreatedAtDesc(UUID facilityId);
}
