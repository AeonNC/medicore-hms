package com.medicore.hms.billing;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.scheduling.AppointmentEvents;
import com.medicore.hms.workforce.StaffDirectory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static com.medicore.hms.billing.BillingApi.*;

@Service
public class BillingService {

    /** A priced line from another module (e.g. pharmacy); unitPrice excludes GST. */
    public record ExternalLine(String description, int quantity, BigDecimal unitPrice, BigDecimal gstRate) {}

    private final TariffRepository tariffs;
    private final BillRepository bills;
    private final PaymentRepository payments;
    private final PatientService patients;
    private final StaffDirectory staff;
    private final com.medicore.hms.platform.DocumentNumbers numbers;
    private final AuditSink audit;
    private final ZoneId zone;

    BillingService(TariffRepository tariffs, BillRepository bills, PaymentRepository payments, PatientService patients,
                   StaffDirectory staff, com.medicore.hms.platform.DocumentNumbers numbers, AuditSink audit, @Value("${medicore.timezone}") String zone) {
        this.tariffs = tariffs;
        this.bills = bills;
        this.payments = payments;
        this.patients = patients;
        this.staff = staff;
        this.numbers = numbers;
        this.audit = audit;
        this.zone = ZoneId.of(zone);
    }

    // ---- automatic OPD bill ------------------------------------------------------------------------

    /** On check-in, open a draft bill with the consultation fee of the doctor's department (or the general OPD fee). */
    @EventListener
    void onCheckedIn(AppointmentEvents.CheckedIn e) {
        if (bills.findByAppointmentId(e.appointmentId()).isPresent()) return;
        UUID department = staff.find(e.doctorId()).map(StaffDirectory.StaffSummary::departmentId).orElse(null);
        List<Tariff> fees = tariffs.findByCategoryAndActiveTrue(Tariff.Category.CONSULTATION);
        Optional<Tariff> fee = fees.stream().filter(t -> department != null && department.equals(t.departmentId)).findFirst()
                .or(() -> fees.stream().filter(t -> t.departmentId == null).findFirst());
        if (fee.isEmpty()) return; // no price list yet: the cashier bills manually
        Bill b = new Bill();
        b.patientId = e.patientId();
        b.appointmentId = e.appointmentId();
        b.facilityId = e.facilityId();
        b.items.add(Bill.BillLine.of(fee.get().getId(), fee.get().name, 1, fee.get().price, fee.get().gstRate, BigDecimal.ZERO, null));
        b.recalculate();
        bills.save(b);
    }

    @EventListener
    void onCancelled(AppointmentEvents.Cancelled e) {
        bills.findByAppointmentId(e.appointmentId()).filter(b -> b.status == Bill.Status.DRAFT).ifPresent(b -> {
            b.status = Bill.Status.CANCELLED;
            b.cancelReason = "Appointment cancelled";
        });
    }

    /** Draft bill for goods issued by another module (pharmacy). Returns the bill id. */
    @Transactional
    public UUID createItemisedBill(UUID patientId, UUID facilityId, List<ExternalLine> lines) {
        Bill b = new Bill();
        b.patientId = patientId;
        b.facilityId = facilityId;
        lines.forEach(l -> b.items.add(Bill.BillLine.of(null, l.description(), l.quantity(), l.unitPrice(), l.gstRate(), BigDecimal.ZERO, null)));
        b.recalculate();
        return bills.saveAndFlush(b).getId(); // flushed now: callers reference the bill from plain-SQL rows
    }

    // ---- tariffs -----------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    List<TariffView> tariffs() {
        return tariffs.findByActiveTrueOrderByCategoryAscNameAsc().stream().map(TariffView::of).toList();
    }

    @Transactional
    TariffView createTariff(TariffRequest req) {
        if (!Set.of(0, 5, 12, 18, 28).contains(req.gstRate().intValue()) || req.gstRate().stripTrailingZeros().scale() > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GST_RATE", "GST rate must be 0, 5, 12, 18 or 28 per cent");
        }
        if (tariffs.existsByCode(req.code())) throw new ApiException(HttpStatus.CONFLICT, "TARIFF_CODE_TAKEN", "Tariff code already exists");
        Tariff t = new Tariff();
        t.code = req.code();
        t.name = req.name().trim();
        t.category = req.category();
        t.departmentId = req.departmentId();
        t.price = req.price();
        t.gstRate = req.gstRate();
        return TariffView.of(tariffs.save(t));
    }

    // ---- bills -------------------------------------------------------------------------------------

    @Transactional // not read-only: opening a patient's bills is audited
    List<BillView> list(UUID facilityId, UUID patientId, LocalDate date) {
        if (patientId == null) FacilityScope.require(facilityId, "billing.read");
        else patients.assertAccess(patientId, "BILL_LIST");
        List<Bill> found = (patientId != null ? bills.findByPatientIdOrderByCreatedAtDesc(patientId)
                : bills.findByFacilityIdAndCreatedAtBetweenOrderByCreatedAtDesc(facilityId,
                        (date != null ? date : LocalDate.now(zone)).atStartOfDay(zone).toInstant(),
                        (date != null ? date : LocalDate.now(zone)).plusDays(1).atStartOfDay(zone).toInstant()))
                .stream().filter(b -> FacilityScope.allows(b.facilityId, "billing.read")).toList();
        var people = patients.summaries(found.stream().map(b -> b.patientId).toList());
        return found.stream().map(b -> BillView.of(b, people.get(b.patientId), List.of())).toList();
    }

    @Transactional(readOnly = true)
    BillView get(UUID id) {
        return view(bill(id, "billing.read"));
    }

    @Transactional
    BillView create(CreateBillRequest req) {
        FacilityScope.require(req.facilityId(), "billing.create");
        if (patients.summaries(List.of(req.patientId())).isEmpty()) throw ApiException.notFound("Patient");
        Bill b = new Bill();
        b.patientId = req.patientId();
        b.facilityId = req.facilityId();
        return view(bills.save(b));
    }

    @Transactional
    BillView addItem(UUID id, ItemRequest req) {
        Bill b = bill(id, "billing.create");
        b.requireStatus(Bill.Status.DRAFT, "change");
        Tariff t = tariffs.findById(req.tariffId()).filter(x -> x.active).orElseThrow(() -> ApiException.notFound("Tariff"));
        b.items.add(Bill.BillLine.of(t.getId(), t.name, req.quantity(), t.price, t.gstRate, BigDecimal.ZERO, null));
        b.recalculate();
        return view(b);
    }

    @Transactional
    BillView removeItem(UUID id, int line) {
        Bill b = bill(id, "billing.create");
        b.requireStatus(Bill.Status.DRAFT, "change");
        line(b, line);
        b.items.remove(line);
        b.recalculate();
        return view(b);
    }

    @Transactional
    BillView discount(UUID id, int line, DiscountRequest req) {
        Bill b = bill(id, "billing.discount");
        b.requireStatus(Bill.Status.DRAFT, "discount");
        Bill.BillLine i = line(b, line);
        if (req.amount().compareTo(i.gross()) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOUNT_TOO_HIGH", "Discount cannot exceed the line value of " + i.gross());
        }
        b.items.set(line, Bill.BillLine.of(i.tariffId(), i.description(), i.quantity(), i.unitPrice(), i.gstRate(), req.amount(), req.reason().trim()));
        b.recalculate();
        audit.record(null, "BILL_DISCOUNT", "Bill", id, "SUCCESS", Map.of("line", line, "amount", req.amount().toPlainString()));
        return view(b);
    }

    /** Locks the bill and gives it the next consecutive invoice number of the financial year. */
    @Transactional
    BillView finalizeBill(UUID id) {
        Bill b = bill(id, "billing.create");
        b.requireStatus(Bill.Status.DRAFT, "finalise");
        if (b.items.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_BILL", "Add at least one item");
        b.billNumber = numbers.next("INV");
        b.finalizedAt = Instant.now();
        b.status = b.total.signum() == 0 ? Bill.Status.PAID : Bill.Status.FINAL;
        return view(b);
    }

    /** The bill's version column makes two cashiers collecting the same bill at once fail safely (409). */
    @Transactional
    BillView pay(UUID id, PaymentRequest req) {
        Bill b = bill(id, "payment.collect");
        b.requireStatus(Bill.Status.FINAL, "collect payment on");
        if (req.amount().compareTo(b.balance()) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OVERPAYMENT", "Amount exceeds the balance of " + b.balance());
        }
        if (req.mode() != Payment.Mode.CASH && (req.reference() == null || req.reference().isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REFERENCE_REQUIRED", "Enter the UPI/card/bank reference number");
        }
        Payment p = new Payment();
        p.billId = id;
        p.receiptNumber = numbers.next("RCP");
        p.amount = req.amount();
        p.mode = req.mode();
        p.reference = req.reference();
        p.receivedBy = CurrentUser.id().orElse(null);
        payments.save(p);
        b.paid = b.paid.add(req.amount());
        if (b.balance().signum() == 0) b.status = Bill.Status.PAID;
        bills.saveAndFlush(b);
        audit.record(null, "PAYMENT_COLLECT", "Bill", id, "SUCCESS", Map.of("receipt", p.receiptNumber, "mode", p.mode, "amount", p.amount.toPlainString()));
        return view(b);
    }

    @Transactional
    BillView cancel(UUID id, String reason) {
        Bill b = bill(id, "billing.cancel");
        if (b.status == Bill.Status.CANCELLED || b.status == Bill.Status.PAID || b.paid.signum() > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Only unpaid bills can be cancelled; paid bills need a refund");
        }
        b.status = Bill.Status.CANCELLED;
        b.cancelReason = reason.trim();
        return view(b);
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private Bill bill(UUID id, String permission) {
        Bill b = bills.findById(id).orElseThrow(() -> ApiException.notFound("Bill"));
        FacilityScope.require(b.facilityId, permission);
        return b;
    }

    private static Bill.BillLine line(Bill b, int line) {
        if (line < 0 || line >= b.items.size()) throw ApiException.notFound("Bill line");
        return b.items.get(line);
    }

    private BillView view(Bill b) {
        return BillView.of(b, patients.summaries(List.of(b.patientId)).get(b.patientId),
                b.getId() == null ? List.of() : payments.findByBillIdOrderByReceivedAt(b.getId()).stream().map(PaymentView::of).toList());
    }
}
