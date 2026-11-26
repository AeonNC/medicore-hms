package com.medicore.hms.pharmacy;

import com.medicore.hms.billing.BillingService;
import com.medicore.hms.clinical.PrescriptionDirectory;
import com.medicore.hms.identity.WitnessVerifier;
import com.medicore.hms.inventory.StockService;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

import static com.medicore.hms.pharmacy.PharmacyApi.*;

@Service
class PharmacyService {

    private final PrescriptionDirectory prescriptions;
    private final StockService stock;
    private final BillingService billing;
    private final PatientService patients;
    private final WitnessVerifier witnesses;
    private final DocumentNumbers numbers;
    private final AuditSink audit;
    private final JdbcClient jdbc;

    PharmacyService(PrescriptionDirectory prescriptions, StockService stock, BillingService billing, PatientService patients,
                    WitnessVerifier witnesses, DocumentNumbers numbers, AuditSink audit, JdbcClient jdbc) {
        this.prescriptions = prescriptions;
        this.stock = stock;
        this.billing = billing;
        this.patients = patients;
        this.witnesses = witnesses;
        this.numbers = numbers;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    List<PendingView> pending(UUID facilityId) {
        FacilityScope.require(facilityId, "pharmacy.dispense");
        var list = prescriptions.pending(facilityId);
        var people = patients.summaries(list.stream().map(PrescriptionDirectory.Info::patientId).toList());
        return list.stream().map(p -> new PendingView(p.id(), people.get(p.patientId()), p.prescriberName(), p.status(), p.createdAt(), p.lines().size())).toList();
    }

    @Transactional
    PrescriptionForDispense prescription(UUID id) {
        var p = prescriptions.find(id).orElseThrow(() -> ApiException.notFound("Prescription"));
        FacilityScope.require(p.facilityId(), "pharmacy.dispense");
        patients.assertAccess(p.patientId(), "PRESCRIPTION_VIEW");
        return new PrescriptionForDispense(p, patients.summaries(List.of(p.patientId())).get(p.patientId()), dispensedSoFar(id), dispenses(id));
    }

    /**
     * Dispenses some or all prescription lines from one store. Stock is issued FEFO; a different drug than prescribed
     * needs a substitution reason; controlled drugs need a witness and may not be dispensed by their prescriber.
     * Creates a draft pharmacy bill and records partial or complete dispensing on the prescription.
     */
    @Transactional
    DispenseView dispense(DispenseRequest req) {
        var p = prescriptions.find(req.prescriptionId()).orElseThrow(() -> ApiException.notFound("Prescription"));
        FacilityScope.require(p.facilityId(), "pharmacy.dispense");
        FacilityScope.require(stock.storeFacility(req.storeId()), "pharmacy.dispense");
        patients.assertAccess(p.patientId(), "DISPENSE");
        if (!p.status().equals("ACTIVE") && !p.status().equals("PARTIALLY_DISPENSED")) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Prescription is " + p.status().toLowerCase());
        }
        // Verify the witness first (own transaction), before any stock rows are locked.
        StockService.Witness witness = null;
        if (req.witness() != null) {
            var w = witnesses.verify(req.witness().username(), req.witness().password(), stock.storeFacility(req.storeId()));
            witness = new StockService.Witness(w.userId(), w.name());
        }
        UUID dispenseId = Uuid7.next();
        String number = numbers.next("DSP");
        List<BillingService.ExternalLine> billLines = new ArrayList<>();
        List<Object[]> rows = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();

        for (DispenseLineInput l : req.lines()) {
            if (l.prescriptionLine() < 0 || l.prescriptionLine() >= p.lines().size()) throw ApiException.notFound("Prescription line");
            if (!seen.add(l.prescriptionLine())) throw new ApiException(HttpStatus.BAD_REQUEST, "DUPLICATE_LINE", "Each prescription line once per dispense");
            var line = p.lines().get(l.prescriptionLine());
            var item = stock.item(l.itemId());
            String substitution = null;
            if (!sameDrug(line.drugName(), item)) {
                if (l.substitutionReason() == null || l.substitutionReason().trim().length() < 5) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "SUBSTITUTION_REASON",
                            "%s is not %s: give the reason for substituting".formatted(item.name(), line.drugName()));
                }
                substitution = l.substitutionReason().trim();
            }
            if (item.controlled() && CurrentUser.id().equals(Optional.ofNullable(p.prescriberUserId()))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "SELF_DISPENSE", "Controlled drugs cannot be dispensed by their prescriber");
            }
            var allocations = stock.issue(req.storeId(), item.id(), l.quantity(),
                    new StockService.Movement("DISPENSE_OUT", "Dispense", dispenseId, p.patientId(), null, witness));
            for (var a : allocations) {
                rows.add(new Object[]{l.prescriptionLine(), item.id(), a.batchId(), a.quantity(), a.mrp(), substitution});
                billLines.add(new BillingService.ExternalLine("%s %s (batch %s)".formatted(item.name(), Objects.toString(item.strength(), ""), a.batchNo()).replace("  ", " "),
                        a.quantity(), exGst(a.mrp(), item.gstRate()), item.gstRate()));
            }
        }

        UUID billId = billing.createItemisedBill(p.patientId(), p.facilityId(), billLines);
        jdbc.sql("""
                insert into pharmacy.dispense (id, dispense_number, prescription_id, patient_id, store_id, bill_id, pharmacist_name, witness_name, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(dispenseId, number, p.id(), p.patientId(), req.storeId(), billId, CurrentUser.name(),
                        witness == null ? null : witness.name(), CurrentUser.id().orElse(null)).update();
        for (int i = 0; i < rows.size(); i++) {
            Object[] r = rows.get(i);
            jdbc.sql("""
                    insert into pharmacy.dispense_line (dispense_id, line_no, prescription_line, item_id, batch_id, quantity, unit_mrp, substitution_reason)
                    values (?, ?, ?, ?, ?, ?, ?, ?)""").params(dispenseId, i, r[0], r[1], r[2], r[3], r[4], r[5]).update();
        }

        Map<Integer, Integer> sofar = dispensedSoFar(p.id());
        boolean complete = p.lines().stream().allMatch(line -> {
            int given = sofar.getOrDefault(line.lineNo(), 0);
            return line.expectedQuantity() == null ? given > 0 : given >= line.expectedQuantity();
        });
        prescriptions.recordDispensing(p.id(), complete);
        audit.recordPatient("DISPENSE", p.patientId(), "SUCCESS", Map.of("dispense", number, "complete", complete));
        return dispenses(p.id()).stream().filter(d -> d.id().equals(dispenseId)).findFirst().orElseThrow();
    }

    /** Patient return into the same store and batch. The refund itself is handled by billing (Phase 6). */
    @Transactional
    DispenseView returnLine(UUID dispenseId, int lineNo, ReturnRequest req) {
        record Line(UUID storeId, UUID patientId, UUID prescriptionId, UUID batchId, int quantity, int returned) {}
        Line l = jdbc.sql("""
                select d.store_id, d.patient_id, d.prescription_id, dl.batch_id, dl.quantity, dl.returned
                from pharmacy.dispense d join pharmacy.dispense_line dl on dl.dispense_id = d.id
                where d.id = ? and dl.line_no = ? for update of dl""").params(dispenseId, lineNo).query(Line.class).optional()
                .orElseThrow(() -> ApiException.notFound("Dispensed line"));
        FacilityScope.require(stock.storeFacility(l.storeId()), "pharmacy.return");
        if (req.quantity() > l.quantity() - l.returned()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "RETURN_TOO_MANY", "Only %d can be returned".formatted(l.quantity() - l.returned()));
        }
        patients.assertAccess(l.patientId(), "DISPENSE_RETURN");
        StockService.Witness witness = null;
        if (req.witness() != null) {
            var w = witnesses.verify(req.witness().username(), req.witness().password(), stock.storeFacility(l.storeId()));
            witness = new StockService.Witness(w.userId(), w.name());
        }
        stock.receive(l.storeId(), l.batchId(), req.quantity(),
                new StockService.Movement("RETURN_IN", "Dispense", dispenseId, l.patientId(), req.reason().trim(), witness));
        jdbc.sql("update pharmacy.dispense_line set returned = returned + ? where dispense_id = ? and line_no = ?")
                .params(req.quantity(), dispenseId, lineNo).update();
        return dispenses(l.prescriptionId()).stream().filter(d -> d.id().equals(dispenseId)).findFirst().orElseThrow();
    }

    @Transactional(readOnly = true)
    List<RegisterEntry> controlledRegister(UUID storeId) {
        FacilityScope.require(stock.storeFacility(storeId), "controlled.read");
        return jdbc.sql("""
                select r.occurred_at, r.item_name, b.batch_no, r.movement, r.quantity, r.balance_after, r.reference_type, r.reason,
                       r.actor_name, r.witness_name
                from pharmacy.controlled_register r join inventory.batch b on b.id = r.batch_id
                where r.store_id = ? order by r.occurred_at desc limit 500""").param(storeId).query(RegisterEntry.class).list();
    }

    // ---- helpers -----------------------------------------------------------------------------------

    /** Prescribed name matches the item's generic or brand name (either contains the other, case-insensitive). */
    static boolean sameDrug(String prescribed, StockService.ItemInfo item) {
        String p = prescribed.toLowerCase(Locale.ROOT).trim();
        return java.util.stream.Stream.of(item.genericName(), item.name()).filter(Objects::nonNull)
                .map(n -> n.toLowerCase(Locale.ROOT).trim()).anyMatch(n -> n.contains(p) || p.contains(n));
    }

    /** MRP printed on Indian packs includes GST; bills carry the taxable value and add GST back. */
    static BigDecimal exGst(BigDecimal mrp, BigDecimal gstRate) {
        return mrp.multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(100).add(gstRate), 2, RoundingMode.HALF_UP);
    }

    private Map<Integer, Integer> dispensedSoFar(UUID prescriptionId) {
        Map<Integer, Integer> out = new HashMap<>();
        jdbc.sql("""
                select dl.prescription_line, sum(dl.quantity - dl.returned) as qty from pharmacy.dispense d
                join pharmacy.dispense_line dl on dl.dispense_id = d.id where d.prescription_id = ? group by dl.prescription_line""")
                .param(prescriptionId).query((rs, i) -> out.put(rs.getInt(1), rs.getInt(2))).list();
        return out;
    }

    private List<DispenseView> dispenses(UUID prescriptionId) {
        record Row(UUID id, String dispenseNumber, UUID billId, String pharmacistName, String witnessName, java.time.Instant createdAt,
                   int lineNo, int prescriptionLine, String itemName, String batchNo, java.time.LocalDate expiryDate, int quantity,
                   int returned, BigDecimal unitMrp, String substitutionReason) {}
        Map<UUID, DispenseView> out = new LinkedHashMap<>();
        jdbc.sql("""
                select d.id, d.dispense_number, d.bill_id, d.pharmacist_name, d.witness_name, d.created_at, dl.line_no, dl.prescription_line,
                       i.name as item_name, b.batch_no, b.expiry_date, dl.quantity, dl.returned, dl.unit_mrp, dl.substitution_reason
                from pharmacy.dispense d join pharmacy.dispense_line dl on dl.dispense_id = d.id
                join inventory.item i on i.id = dl.item_id join inventory.batch b on b.id = dl.batch_id
                where d.prescription_id = ? order by d.created_at, dl.line_no""").param(prescriptionId).query(Row.class).list()
                .forEach(r -> out.computeIfAbsent(r.id(), k -> new DispenseView(r.id(), r.dispenseNumber(), r.billId(), r.pharmacistName(),
                        r.witnessName(), r.createdAt(), new ArrayList<>())).lines().add(new DispensedLine(r.lineNo(), r.prescriptionLine(),
                        r.itemName(), r.batchNo(), r.expiryDate(), r.quantity(), r.returned(), r.unitMrp(), r.substitutionReason())));
        return List.copyOf(out.values());
    }
}
