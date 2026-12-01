package com.medicore.hms.radiology;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "radiology", name = "procedure")
@SQLRestriction("deleted_at is null")
class ImagingProcedure extends BaseEntity {

    enum Modality { XRAY, ULTRASOUND, CT, MRI, OTHER }

    String code;
    String name;
    @Enumerated(EnumType.STRING) Modality modality;
    BigDecimal price;
    BigDecimal gstRate;
    boolean active = true;
}

@Entity
@Table(schema = "radiology", name = "imaging_order")
@SQLRestriction("deleted_at is null")
class ImagingOrder extends BaseEntity {

    enum Priority { ROUTINE, URGENT }
    enum Status { ORDERED, SCHEDULED, PERFORMED, REPORTED, SIGNED, CANCELLED }

    String orderNumber;
    String accessionNumber;
    UUID patientId;
    UUID encounterId;
    UUID facilityId;
    UUID procedureId;
    String procedureName;
    @Enumerated(EnumType.STRING) ImagingProcedure.Modality modality;
    BigDecimal price;
    BigDecimal gstRate;
    @Enumerated(EnumType.STRING) Priority priority;
    @Enumerated(EnumType.STRING) Status status = Status.ORDERED;
    String clinicalNotes;
    String orderedByName;
    Instant scheduledAt;
    Instant performedAt;
    String studyUid;
    String cancelReason;
    UUID billId;
}

@Entity
@Table(schema = "radiology", name = "report")
@SQLRestriction("deleted_at is null")
class ImagingReport extends BaseEntity {

    UUID orderId;
    String findings;
    String impression;
    String authorName;
    String signedByName;
    Instant signedAt;
    UUID supersedesId;
    String addendumReason;
    Instant criticalRaisedAt;
    String acknowledgedByName;
    Instant acknowledgedAt;
    String acknowledgeNote;
}

interface ImagingProcedureRepository extends JpaRepository<ImagingProcedure, UUID> {
    boolean existsByCode(String code);

    List<ImagingProcedure> findByActiveTrueOrderByName();
}

interface ImagingOrderRepository extends JpaRepository<ImagingOrder, UUID> {
    List<ImagingOrder> findTop200ByFacilityIdAndStatusNotOrderByCreatedAtDesc(UUID facilityId, ImagingOrder.Status status);

    List<ImagingOrder> findByEncounterIdOrderByCreatedAtDesc(UUID encounterId);

    List<ImagingOrder> findByPatientIdOrderByCreatedAtDesc(UUID patientId);
}

interface ImagingReportRepository extends JpaRepository<ImagingReport, UUID> {
    List<ImagingReport> findByOrderId(UUID orderId);

    @Query("""
            select r from ImagingReport r, ImagingOrder o
            where r.orderId = o.id and o.facilityId = :facilityId and r.criticalRaisedAt is not null and r.acknowledgedAt is null
            order by r.criticalRaisedAt""")
    List<ImagingReport> openAlerts(UUID facilityId);
}
