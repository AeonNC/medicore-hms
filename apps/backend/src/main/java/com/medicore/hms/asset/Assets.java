package com.medicore.hms.asset;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "asset", name = "asset")
@SQLRestriction("deleted_at is null")
class Asset extends BaseEntity {

    enum Category { EQUIPMENT, FURNITURE, IT, VEHICLE, OTHER }
    enum Status { IN_USE, UNDER_REPAIR, RETIRED }

    String tag;
    UUID facilityId;
    String name;
    @Enumerated(EnumType.STRING) Category category;
    String location;
    String serialNumber;
    LocalDate purchasedOn;
    BigDecimal cost;
    LocalDate warrantyUntil;
    LocalDate nextServiceDue;
    @Enumerated(EnumType.STRING) Status status = Status.IN_USE;
}

interface AssetRepository extends JpaRepository<Asset, UUID> {
    List<Asset> findByFacilityIdOrderByName(UUID facilityId);
}
