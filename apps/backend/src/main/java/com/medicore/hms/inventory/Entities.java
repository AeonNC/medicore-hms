package com.medicore.hms.inventory;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@Entity
@Table(schema = "inventory", name = "item")
@SQLRestriction("deleted_at is null")
class Item extends BaseEntity {

    enum Kind { DRUG, CONSUMABLE }

    enum Schedule {
        NONE, OTC, H, H1, X, NDPS;
        boolean controlled() { return this == X || this == NDPS; }
    }

    String code;
    @Enumerated(EnumType.STRING) Kind kind;
    String name;
    String genericName;
    String form;
    String strength;
    String unit;
    String hsnCode;
    BigDecimal gstRate = BigDecimal.ZERO;
    @Enumerated(EnumType.STRING) Schedule schedule = Schedule.NONE;
    int reorderLevel;
    boolean active = true;
}

@Entity
@Table(schema = "inventory", name = "supplier")
@SQLRestriction("deleted_at is null")
class Supplier extends BaseEntity {
    String name;
    String gstin;
    String phone;
    boolean active = true;
}

@Entity
@Table(schema = "inventory", name = "store")
@SQLRestriction("deleted_at is null")
class Store extends BaseEntity {

    enum Type { CENTRAL, PHARMACY, WARD }

    UUID facilityId;
    String code;
    String name;
    @Enumerated(EnumType.STRING) Type type;
}

@Entity
@Table(schema = "inventory", name = "purchase_order")
@SQLRestriction("deleted_at is null")
class PurchaseOrder extends BaseEntity {

    enum Status { DRAFT, ORDERED, PARTIALLY_RECEIVED, RECEIVED, CANCELLED }

    String poNumber;
    UUID supplierId;
    UUID storeId;
    @Enumerated(EnumType.STRING) Status status = Status.DRAFT;
    Instant orderedAt;

    @ElementCollection
    @CollectionTable(schema = "inventory", name = "purchase_order_line", joinColumns = @JoinColumn(name = "purchase_order_id"))
    @OrderColumn(name = "line_no")
    List<PoLine> lines = new ArrayList<>();

    @Embeddable
    record PoLine(UUID itemId, int quantity, BigDecimal unitPrice, int received) {}

    void require(Status... allowed) {
        if (!Arrays.asList(allowed).contains(status)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Purchase order is " + status.name().toLowerCase());
        }
    }
}

interface ItemRepository extends JpaRepository<Item, UUID> {
    boolean existsByCode(String code);
}

interface SupplierRepository extends JpaRepository<Supplier, UUID> {}

interface StoreRepository extends JpaRepository<Store, UUID> {
    List<Store> findByFacilityIdOrderByName(UUID facilityId);
}

interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, UUID> {
    List<PurchaseOrder> findByStoreIdOrderByCreatedAtDesc(UUID storeId);
}
