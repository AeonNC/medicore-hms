package com.medicore.hms.billing;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.BaseEntity;
import com.medicore.hms.platform.Uuid7;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;

@Entity
@Table(schema = "billing", name = "tariff")
@SQLRestriction("deleted_at is null")
class Tariff extends BaseEntity {

    enum Category { REGISTRATION, CONSULTATION, PROCEDURE, OTHER }

    String code;
    String name;
    @Enumerated(EnumType.STRING) Category category;
    UUID departmentId;
    BigDecimal price;
    BigDecimal gstRate = BigDecimal.ZERO;
    boolean active = true;
}

@Entity
@Table(schema = "billing", name = "bill")
@SQLRestriction("deleted_at is null")
class Bill extends BaseEntity {

    enum Status { DRAFT, FINAL, PAID, CANCELLED }

    String billNumber;
    UUID patientId;
    UUID encounterId;
    UUID appointmentId;
    UUID facilityId;
    @Enumerated(EnumType.STRING) Status status = Status.DRAFT;
    BigDecimal subtotal = BigDecimal.ZERO;
    BigDecimal discountTotal = BigDecimal.ZERO;
    BigDecimal taxTotal = BigDecimal.ZERO;
    BigDecimal total = BigDecimal.ZERO;
    BigDecimal paid = BigDecimal.ZERO;
    BigDecimal refunded = BigDecimal.ZERO;
    Instant finalizedAt;
    String cancelReason;

    @ElementCollection
    @CollectionTable(schema = "billing", name = "bill_item", joinColumns = @JoinColumn(name = "bill_id"))
    @OrderColumn(name = "line_no")
    List<BillLine> items = new ArrayList<>();

    /** GST is charged on the discounted (taxable) value of each line, rounded half-up to the paisa. */
    @Embeddable
    record BillLine(UUID tariffId, String description, int quantity, BigDecimal unitPrice, BigDecimal discount, String discountReason,
                BigDecimal gstRate, BigDecimal tax, BigDecimal amount) {

        static BillLine of(UUID tariffId, String description, int quantity, BigDecimal unitPrice, BigDecimal gstRate,
                       BigDecimal discount, String discountReason) {
            BigDecimal taxable = unitPrice.multiply(BigDecimal.valueOf(quantity)).subtract(discount);
            BigDecimal tax = taxable.multiply(gstRate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            return new BillLine(tariffId, description, quantity, unitPrice, discount.setScale(2), discountReason, gstRate, tax, taxable.add(tax));
        }

        BigDecimal gross() { return unitPrice.multiply(BigDecimal.valueOf(quantity)); }
    }

    void requireStatus(Status expected, String what) {
        if (status != expected) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Cannot " + what + " a " + status.name().toLowerCase() + " bill");
    }

    void recalculate() {
        subtotal = sum(BillLine::gross);
        discountTotal = sum(BillLine::discount);
        taxTotal = sum(BillLine::tax);
        total = sum(BillLine::amount);
    }

    BigDecimal balance() { return total.subtract(paid); }

    private BigDecimal sum(java.util.function.Function<BillLine, BigDecimal> f) {
        return items.stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }
}

/** Append-only record of money given back. */
@Entity
@Table(schema = "billing", name = "refund")
class Refund {
    @Id UUID id = Uuid7.next();
    UUID billId;
    String refundNumber;
    BigDecimal amount;
    @Enumerated(EnumType.STRING) Payment.Mode mode;
    String reference;
    String reason;
    UUID refundedBy;
    String refundedByName;
    Instant refundedAt = Instant.now();
}

/** Append-only receipt. Corrections are refunds, never edits. */
@Entity
@Table(schema = "billing", name = "payment")
class Payment {

    enum Mode { CASH, UPI, CARD, NET_BANKING, INSURANCE, ONLINE }

    @Id UUID id = Uuid7.next();
    UUID billId;
    String receiptNumber;
    BigDecimal amount;
    @Enumerated(EnumType.STRING) Mode mode;
    String reference;
    UUID receivedBy;
    Instant receivedAt = Instant.now();
}

interface TariffRepository extends JpaRepository<Tariff, UUID> {
    List<Tariff> findByActiveTrueOrderByCategoryAscNameAsc();
    List<Tariff> findByCategoryAndActiveTrue(Tariff.Category category);
    boolean existsByCode(String code);
}

interface BillRepository extends JpaRepository<Bill, UUID> {
    List<Bill> findByPatientIdOrderByCreatedAtDesc(UUID patientId);
    List<Bill> findByFacilityIdAndCreatedAtBetweenOrderByCreatedAtDesc(UUID facilityId, Instant from, Instant to);
    Optional<Bill> findByAppointmentId(UUID appointmentId);
}

interface RefundRepository extends JpaRepository<Refund, UUID> {
    List<Refund> findByBillIdOrderByRefundedAt(UUID billId);
}

interface PaymentRepository extends JpaRepository<Payment, UUID> {
    List<Payment> findByBillIdOrderByReceivedAt(UUID billId);
}
