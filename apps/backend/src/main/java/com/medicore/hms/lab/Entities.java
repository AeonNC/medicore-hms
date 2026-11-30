package com.medicore.hms.lab;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "lab", name = "test")
@SQLRestriction("deleted_at is null")
class LabTest extends BaseEntity {

    enum Specimen { BLOOD, URINE, STOOL, SWAB, SPUTUM, OTHER }

    String code;
    String name;
    @Enumerated(EnumType.STRING) Specimen specimen;
    String unit;
    BigDecimal refLow;
    BigDecimal refHigh;
    BigDecimal criticalLow;
    BigDecimal criticalHigh;
    BigDecimal price;
    BigDecimal gstRate;
    boolean active = true;
}

@Entity
@Table(schema = "lab", name = "lab_order")
@SQLRestriction("deleted_at is null")
class LabOrder extends BaseEntity {

    enum Priority { ROUTINE, URGENT }
    enum Status { ORDERED, COLLECTED, RECEIVED, RESULTED, VALIDATED, CANCELLED }

    String orderNumber;
    String sampleNumber;
    UUID patientId;
    UUID encounterId;
    UUID facilityId;
    @Enumerated(EnumType.STRING) LabTest.Specimen specimen;
    @Enumerated(EnumType.STRING) Priority priority;
    @Enumerated(EnumType.STRING) Status status = Status.ORDERED;
    String orderedByName;
    Instant collectedAt;
    String collectedByName;
    Instant receivedAt;
    String cancelReason;
    UUID billId;
}

@Entity
@Table(schema = "lab", name = "order_item")
@SQLRestriction("deleted_at is null")
class LabItem extends BaseEntity {

    UUID orderId;
    UUID testId;
    String name;
    String unit;
    BigDecimal refLow;
    BigDecimal refHigh;
    BigDecimal criticalLow;
    BigDecimal criticalHigh;
    BigDecimal price;
    BigDecimal gstRate;
}

@Entity
@Table(schema = "lab", name = "result")
@SQLRestriction("deleted_at is null")
class LabResult extends BaseEntity {

    enum Flag { NORMAL, LOW, HIGH, CRITICAL }

    UUID itemId;
    String value;
    @Enumerated(EnumType.STRING) Flag flag;
    String enteredByName;
    Instant enteredAt = Instant.now();
    String validatedByName;
    Instant validatedAt;
    UUID supersedesId;
    String correctionReason;
}

@Entity
@Table(schema = "lab", name = "critical_alert")
@SQLRestriction("deleted_at is null")
class CriticalAlert extends BaseEntity {

    UUID orderId;
    UUID resultId;
    String testName;
    Instant raisedAt = Instant.now();
    String acknowledgedByName;
    Instant acknowledgedAt;
    String note;
}

interface LabTestRepository extends JpaRepository<LabTest, UUID> {
    boolean existsByCode(String code);

    List<LabTest> findByActiveTrueOrderByName();
}

interface LabOrderRepository extends JpaRepository<LabOrder, UUID> {
    List<LabOrder> findTop200ByFacilityIdAndStatusNotOrderByCreatedAtDesc(UUID facilityId, LabOrder.Status status);

    List<LabOrder> findByEncounterIdOrderByCreatedAtDesc(UUID encounterId);

    List<LabOrder> findByPatientIdOrderByCreatedAtDesc(UUID patientId);
}

interface LabItemRepository extends JpaRepository<LabItem, UUID> {
    List<LabItem> findByOrderIdInOrderByName(Collection<UUID> orderIds);
}

interface LabResultRepository extends JpaRepository<LabResult, UUID> {
    List<LabResult> findByItemIdIn(Collection<UUID> itemIds);
}

interface CriticalAlertRepository extends JpaRepository<CriticalAlert, UUID> {
    @Query("""
            select a from CriticalAlert a, LabOrder o
            where a.orderId = o.id and o.facilityId = :facilityId and a.acknowledgedAt is null
            order by a.raisedAt""")
    List<CriticalAlert> open(UUID facilityId);
}
