package com.medicore.hms.inpatient;

import com.medicore.hms.identity.WitnessVerifier;
import com.medicore.hms.inventory.DrugNames;
import com.medicore.hms.inventory.StockService;
import com.medicore.hms.billing.BillingService;
import com.medicore.hms.clinical.InpatientVisits;
import com.medicore.hms.organization.BedDirectory;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import com.medicore.hms.workforce.StaffDirectory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static com.medicore.hms.inpatient.InpatientApi.*;

@Service
class InpatientService {

    /** Most doses of a line that may be given in one day (STAT: in the whole stay). SOS has no fixed limit. */
    private static final Map<String, Integer> LIMIT = Map.of("OD", 1, "HS", 1, "BD", 2, "TDS", 3, "QID", 4, "STAT", 1, "WEEKLY", 1);

    private record Entry(UUID prescriptionId, int lineNo, DoseRecord record) {
        boolean isFor(InpatientVisits.InpatientOrder order) {
            return prescriptionId.equals(order.prescriptionId()) && lineNo == order.lineNo();
        }

        /** A dose that was given and not struck out as an error, at or after the instant. */
        boolean givenSince(Instant since) {
            return record.status() == DoseStatus.GIVEN && record.errorReason() == null && !record.administeredAt().isBefore(since);
        }
    }

    private final AdmissionRepository admissions;
    private final DischargeSummaryRepository summaries;
    private final BedDirectory beds;
    private final InpatientVisits visits;
    private final PatientService patients;
    private final StaffDirectory staff;
    private final DocumentNumbers numbers;
    private final AuditSink audit;
    private final BillingService billing;
    private final DrugNames drugNames;
    private final WitnessVerifier witnesses;
    private final StockService stock;
    private final JdbcClient jdbc;
    private final ZoneId zone;

    InpatientService(AdmissionRepository admissions, DischargeSummaryRepository summaries, BedDirectory beds, InpatientVisits visits,
                     PatientService patients, StaffDirectory staff, DocumentNumbers numbers, AuditSink audit, BillingService billing, DrugNames drugNames, WitnessVerifier witnesses, StockService stock,
                     JdbcClient jdbc,
                     @Value("${medicore.timezone}") String zone) {
        this.admissions = admissions;
        this.summaries = summaries;
        this.beds = beds;
        this.visits = visits;
        this.patients = patients;
        this.staff = staff;
        this.numbers = numbers;
        this.audit = audit;
        this.billing = billing;
        this.drugNames = drugNames;
        this.witnesses = witnesses;
        this.stock = stock;
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    // ---- admission and beds ------------------------------------------------------------------------

    /** Current inpatients of a facility, or every stay of one patient (which opens that patient's record). */
    @Transactional
    List<AdmissionView> list(UUID facilityId, UUID patientId) {
        if (patientId == null) FacilityScope.require(facilityId, "admission.read");
        else patients.assertAccess(patientId, "ADMISSION_LIST");
        List<Admission> found = (patientId != null ? admissions.findByPatientIdOrderByAdmittedAtDesc(patientId)
                : admissions.findByFacilityIdAndStatusOrderByAdmittedAt(facilityId, Admission.Status.ADMITTED))
                .stream().filter(a -> FacilityScope.allows(a.facilityId, "admission.read")).toList();
        var hidden = patients.hiddenFromCurrentUser(found.stream().map(a -> a.patientId).toList());
        return found.stream().map(a -> {
            AdmissionView v = view(a, false);
            if (!hidden.contains(a.patientId)) return v;
            return new AdmissionView(v.id(), v.admissionNumber(), v.patient(), v.encounterId(), v.facilityId(), v.doctorName(), v.bedId(),
                    v.bedCode(), v.wardName(), v.status(), "Restricted", v.admittedAt(), v.dischargedAt(), v.stays(), v.summary());
        }).toList();
    }

    @Transactional
    AdmissionView get(UUID id) {
        return view(open(id, "admission.read", "ADMISSION_VIEW"), true);
    }

    @Transactional
    AdmissionView admit(AdmitRequest req) {
        var place = beds.place(req.bedId());
        FacilityScope.require(place.facilityId(), "admission.manage");
        staff.find(req.doctorId())
                .filter(s -> s.active() && s.staffType().equals("DOCTOR") && s.facilityId().equals(place.facilityId()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "NOT_A_DOCTOR", "Pick an active doctor of this facility"));
        if (patients.summaries(List.of(req.patientId())).isEmpty()) throw ApiException.notFound("Patient");
        patients.assertAccess(req.patientId(), "ADMIT");
        if (admissions.existsByPatientIdAndStatus(req.patientId(), Admission.Status.ADMITTED)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ADMITTED", "This patient is already admitted");
        }
        beds.occupy(req.bedId());
        Admission a = new Admission();
        a.admissionNumber = numbers.next("ADM");
        a.patientId = req.patientId();
        a.facilityId = place.facilityId();
        a.doctorId = req.doctorId();
        a.bedId = req.bedId();
        a.reason = req.reason().trim();
        a.encounterId = visits.open(req.patientId(), req.doctorId(), place.facilityId(), a.reason);
        admissions.saveAndFlush(a); // flushed: bed_stay is written with plain SQL
        startStay(a.getId(), req.bedId(), null);
        return view(a, true);
    }

    @Transactional
    AdmissionView transfer(UUID id, BedMoveRequest req) {
        Admission a = open(id, "admission.manage", "BED_TRANSFER");
        requireAdmitted(a);
        if (!beds.place(req.bedId()).facilityId().equals(a.facilityId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OTHER_FACILITY", "Moving to another facility needs a discharge and a new admission");
        }
        beds.occupy(req.bedId());
        beds.release(a.bedId);
        endStay(id);
        a.bedId = req.bedId();
        startStay(id, req.bedId(), req.reason().trim());
        admissions.saveAndFlush(a);
        return view(a, true);
    }

    private void startStay(UUID admissionId, UUID bedId, String reason) {
        jdbc.sql("insert into inpatient.bed_stay (id, admission_id, bed_id, reason, moved_by_name) values (?, ?, ?, ?, ?)")
                .params(Uuid7.next(), admissionId, bedId, reason, CurrentUser.name()).update();
    }

    private void endStay(UUID admissionId) {
        jdbc.sql("update inpatient.bed_stay set to_at = now() where admission_id = ? and to_at is null").param(admissionId).update();
    }

    // ---- medication administration record ----------------------------------------------------------

    @Transactional
    List<MarLine> mar(UUID id) {
        return lines(open(id, "encounter.read", "MAR_VIEW"));
    }

    /**
     * Records one dose. A dose can only be marked GIVEN while the order is live, within its course and frequency,
     * and not against a drug allergy the prescriber never saw.
     */
    @Transactional
    List<MarLine> recordDose(UUID id, DoseRequest req) {
        Admission a = open(id, "mar.write", "MAR_RECORD");
        // Serialises charting for this patient, so two nurses cannot both give the last dose of the day.
        jdbc.sql("select id from inpatient.admission where id = ? for update").param(id).query(UUID.class).single();
        requireAdmitted(a);
        var order = visits.orders(a.encounterId).stream()
                .filter(o -> o.prescriptionId().equals(req.prescriptionId()) && o.lineNo() == req.line()).findFirst()
                .orElseThrow(() -> ApiException.notFound("Medication order"));
        if (order.cancelled()) throw new ApiException(HttpStatus.CONFLICT, "ORDER_CANCELLED", "The doctor cancelled this order");
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        if (note == null && (req.status() != DoseStatus.GIVEN || order.frequency().equals("SOS"))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOTE_REQUIRED",
                    req.status() == DoseStatus.GIVEN ? "Say why this as-needed dose was given" : "Say why the dose was not given");
        }
        WitnessVerifier.Verified witness = null;
        if (req.status() == DoseStatus.GIVEN) {
            checkGivable(a, order);
            if (drugNames.isControlled(order.drugName())) {
                if (req.witness() == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "WITNESS_REQUIRED", "Controlled drug: a second person must witness this");
                }
                witness = witnesses.verify(req.witness().username(), req.witness().password(), a.facilityId);
            }
        }
        jdbc.sql("""
                insert into inpatient.medication_administration
                    (id, admission_id, prescription_id, line_no, drug_name, dose, route, status, note, nurse_id, nurse_name,
                     witness_id, witness_name)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(Uuid7.next(), id, order.prescriptionId(), order.lineNo(), order.drugName(), order.dose(), order.route(),
                        req.status().name(), note, CurrentUser.id().orElseThrow(), CurrentUser.name(),
                        witness == null ? null : witness.userId(), witness == null ? null : witness.name())
                .update();
        if (witness != null) takeFromWardStock(a, order, witness);
        audit.recordPatient("MEDICATION_" + req.status().name(), a.patientId, "SUCCESS",
                Map.of("prescriptionId", order.prescriptionId().toString(), "line", order.lineNo()));
        return lines(a);
    }

    /**
     * One unit leaves the ward store's stock for each controlled dose given. A ward that keeps no stock of the drug is
     * not tracked, and a ward that does keep it cannot chart a dose it has no stock for.
     */
    private void takeFromWardStock(Admission a, InpatientVisits.InpatientOrder order, WitnessVerifier.Verified witness) {
        drugNames.wardStockOf(order.drugName(), a.facilityId).ifPresent(ws -> stock.issueForAdministration(ws.storeId(), ws.itemId(), 1,
                new StockService.Movement("WARD_ADMIN_OUT", "Administration", a.getId(), a.patientId, order.drugName() + " given on the ward",
                        new StockService.Witness(witness.userId(), witness.name()))));
    }

    private void checkGivable(Admission a, InpatientVisits.InpatientOrder order) {
        if (courseComplete(order)) throw new ApiException(HttpStatus.CONFLICT, "COURSE_COMPLETE", "The prescribed course has ended");
        boolean allergic = patients.activeDrugAllergies(a.patientId).stream().anyMatch(s -> drugNames.mayBeSame(order.drugName(), s));
        if (allergic && !order.allergyOverridden()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALLERGY_CONFLICT",
                    "The patient has a recorded allergy to " + order.drugName() + ": ask the doctor to review the order");
        }
        Integer limit = LIMIT.get(order.frequency());
        if (limit == null) return; // SOS
        // Counted per hospital calendar day; STAT over the whole stay, WEEKLY over the last seven days.
        LocalDate today = LocalDate.now(zone);
        Instant since = switch (order.frequency()) {
            case "STAT" -> Instant.EPOCH;
            case "WEEKLY" -> today.minusDays(6).atStartOfDay(zone).toInstant();
            default -> today.atStartOfDay(zone).toInstant();
        };
        if (records(a.getId()).stream().filter(r -> r.isFor(order) && r.givenSince(since)).count() >= limit) {
            throw new ApiException(HttpStatus.CONFLICT, "DOSE_LIMIT",
                    "%s (%s): the ordered doses have already been charted".formatted(order.drugName(), order.frequency()));
        }
    }

    private boolean courseComplete(InpatientVisits.InpatientOrder order) {
        LocalDate end = order.orderedAt().atZone(zone).toLocalDate().plusDays(order.durationDays());
        return !LocalDate.now(zone).isBefore(end);
    }

    /** A wrong entry stays visible, struck through, and no longer counts towards the dose limit. */
    @Transactional
    List<MarLine> markError(UUID id, UUID recordId, String reason) {
        Admission a = open(id, "mar.write", "MAR_ERROR");
        requireAdmitted(a);
        if (records(id).stream().noneMatch(r -> r.record().id().equals(recordId))) throw ApiException.notFound("Medication record");
        int added = jdbc.sql("""
                insert into inpatient.medication_error (administration_id, reason, recorded_by_name) values (?, ?, ?)
                on conflict do nothing""").params(recordId, reason.trim(), CurrentUser.name()).update();
        if (added == 0) throw new ApiException(HttpStatus.CONFLICT, "ALREADY_MARKED", "This entry is already marked as an error");
        audit.recordPatient("MEDICATION_ENTRY_ERROR", a.patientId, "SUCCESS", Map.of("recordId", recordId.toString()));
        return lines(a);
    }

    /** Newest first. */
    private List<Entry> records(UUID admissionId) {
        return jdbc.sql("""
                select m.id, m.prescription_id, m.line_no, m.status, m.note, m.administered_at, m.nurse_name, m.witness_name, e.reason as error_reason
                from inpatient.medication_administration m
                left join inpatient.medication_error e on e.administration_id = m.id
                where m.admission_id = ? order by m.administered_at desc""").param(admissionId)
                .query((rs, i) -> new Entry(rs.getObject("prescription_id", UUID.class), rs.getInt("line_no"),
                        new DoseRecord(rs.getObject("id", UUID.class), DoseStatus.valueOf(rs.getString("status")), rs.getString("note"),
                                rs.getTimestamp("administered_at").toInstant(), rs.getString("nurse_name"), rs.getString("error_reason"),
                                rs.getString("witness_name"))))
                .list();
    }

    private List<MarLine> lines(Admission a) {
        List<Entry> entries = records(a.getId());
        Instant startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant();
        return visits.orders(a.encounterId).stream().map(o -> {
            List<Entry> mine = entries.stream().filter(r -> r.isFor(o)).toList();
            return new MarLine(o.prescriptionId(), o.lineNo(), o.drugName(), o.strength(), o.route(), o.dose(), o.frequency(),
                    o.instructions(), o.cancelled(), courseComplete(o), (int) mine.stream().filter(r -> r.givenSince(startOfDay)).count(),
                    mine.stream().map(Entry::record).toList());
        }).toList();
    }

    // ---- discharge ---------------------------------------------------------------------------------

    @Transactional
    AdmissionView saveSummary(UUID id, SummaryRequest req) {
        Admission a = open(id, "discharge.write", "DISCHARGE_SUMMARY");
        requireAdmitted(a);
        DischargeSummary s = summaries.findByAdmissionId(id).orElseGet(() -> {
            DischargeSummary fresh = new DischargeSummary();
            fresh.admissionId = id;
            return fresh;
        });
        s.outcome = req.outcome();
        s.diagnosisSummary = req.diagnosisSummary();
        s.courseInHospital = req.courseInHospital();
        s.conditionAtDischarge = req.conditionAtDischarge();
        s.advice = req.advice();
        s.followUpOn = req.followUpOn();
        summaries.saveAndFlush(s);
        return view(a, true);
    }

    /** Signs the summary, closes the visit and frees the bed, all or nothing. */
    @Transactional
    AdmissionView discharge(UUID id) {
        Admission a = open(id, "discharge.write", "DISCHARGE");
        requireAdmitted(a);
        DischargeSummary s = summaries.findByAdmissionId(id).orElse(null);
        if (s == null || s.outcome == null || isBlank(s.diagnosisSummary) || isBlank(s.courseInHospital) || isBlank(s.conditionAtDischarge)) {
            throw new ApiException(HttpStatus.CONFLICT, "SUMMARY_INCOMPLETE",
                    "Complete the outcome, diagnosis, course in hospital and condition before discharge");
        }
        if (s.followUpOn != null && !s.followUpOn.isAfter(LocalDate.now(zone))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FOLLOW_UP_DATE", "Follow-up must be a future date");
        }
        s.signedByName = CurrentUser.name();
        s.signedAt = Instant.now();
        visits.close(a.encounterId, s.followUpOn, s.advice);
        beds.release(a.bedId);
        endStay(id);
        a.status = Admission.Status.DISCHARGED;
        a.dischargedAt = s.signedAt;
        summaries.saveAndFlush(s);
        admissions.saveAndFlush(a);
        raiseNightCharges(a);
        return view(a, true);
    }

    // ---- bed charges -------------------------------------------------------------------------------

    @Transactional
    BedChargeView billNights(UUID id) {
        Admission a = open(id, "billing.create", "BED_CHARGE");
        BedChargeView raised = raiseNightCharges(a);
        if (raised.billId() == null && raised.unpricedNights() == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTHING_TO_BILL", "Every night that has ended is already billed");
        }
        return raised;
    }

    /**
     * Puts the unbilled nights on one draft bill, each at the ward the patient was in when that day ended. The discharge
     * day is not a night, except when the stay began and ended on the same day.
     */
    private BedChargeView raiseNightCharges(Admission a) {
        // Serialises billing of one stay, so a night cannot land on two bills.
        jdbc.sql("select id from inpatient.admission where id = ? for update").param(a.getId()).query(UUID.class).single();
        jdbc.sql("select distinct bill_id from inpatient.bed_charge where admission_id = ?").param(a.getId()).query(UUID.class).list()
                .stream().filter(billing::isCancelled)
                .forEach(bill -> jdbc.sql("delete from inpatient.bed_charge where bill_id = ?").param(bill).update());
        Set<LocalDate> billed = new HashSet<>(jdbc.sql("select night from inpatient.bed_charge where admission_id = ?")
                .param(a.getId()).query((rs, i) -> rs.getObject("night", LocalDate.class)).list());

        LocalDate first = a.admittedAt.atZone(zone).toLocalDate();
        LocalDate end = (a.dischargedAt != null ? a.dischargedAt : Instant.now()).atZone(zone).toLocalDate();
        if (a.dischargedAt != null && first.equals(end)) end = end.plusDays(1);

        Map<BedDirectory.NightRate, List<LocalDate>> byWard = new LinkedHashMap<>();
        int unpriced = 0;
        for (LocalDate night = first; night.isBefore(end); night = night.plusDays(1)) {
            if (billed.contains(night)) continue;
            var rate = beds.nightRate(bedAtEndOf(a.getId(), night));
            if (rate.dailyRate() == null) unpriced++;
            else byWard.computeIfAbsent(rate, r -> new ArrayList<>()).add(night);
        }
        if (byWard.isEmpty()) return new BedChargeView(null, 0, BigDecimal.ZERO, unpriced);

        List<BillingService.ExternalLine> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        int nights = 0;
        for (var entry : byWard.entrySet()) {
            var rate = entry.getKey();
            int count = entry.getValue().size();
            lines.add(new BillingService.ExternalLine("Bed charge: %s, from %s (%s)".formatted(rate.wardName(),
                    entry.getValue().getFirst(), a.admissionNumber), count, rate.dailyRate(), rate.gstRate()));
            BigDecimal amount = rate.dailyRate().multiply(BigDecimal.valueOf(count));
            total = total.add(amount.add(amount.multiply(rate.gstRate()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)));
            nights += count;
        }
        UUID bill = billing.createItemisedBill(a.patientId, a.facilityId, lines);
        byWard.values().forEach(days -> days.forEach(night ->
                jdbc.sql("insert into inpatient.bed_charge (admission_id, night, bill_id) values (?, ?, ?)")
                        .params(a.getId(), night, bill).update()));
        return new BedChargeView(bill, nights, total, unpriced);
    }

    private UUID bedAtEndOf(UUID admissionId, LocalDate day) {
        return jdbc.sql("select bed_id from inpatient.bed_stay where admission_id = ? and from_at < ? order by from_at desc limit 1")
                .params(admissionId, java.sql.Timestamp.from(day.plusDays(1).atStartOfDay(zone).toInstant()))
                .query(UUID.class).single();
    }

    // ---- helpers -----------------------------------------------------------------------------------

    /** Facility check, then the patient-record check (restricted records, break-glass, access audit). */
    private Admission open(UUID id, String permission, String action) {
        Admission a = admissions.findById(id).orElseThrow(() -> ApiException.notFound("Admission"));
        FacilityScope.require(a.facilityId, permission);
        patients.assertAccess(a.patientId, action);
        return a;
    }

    private static void requireAdmitted(Admission a) {
        if (a.status != Admission.Status.ADMITTED) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_ADMITTED", "The patient has been discharged");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** The discharge summary is clinical content: only holders of encounter.read see it. */
    private AdmissionView view(Admission a, boolean detail) {
        var place = beds.place(a.bedId);
        List<StayView> stays = !detail ? List.of() : jdbc.sql("""
                select bed_id, from_at, to_at, reason, moved_by_name from inpatient.bed_stay
                where admission_id = ? order by from_at""").param(a.getId()).query((rs, i) -> {
            var bed = beds.place(rs.getObject("bed_id", UUID.class));
            var to = rs.getTimestamp("to_at");
            return new StayView(bed.bedCode(), bed.wardName(), rs.getTimestamp("from_at").toInstant(),
                    to == null ? null : to.toInstant(), rs.getString("reason"), rs.getString("moved_by_name"));
        }).list();
        SummaryView summary = detail && FacilityScope.allows(a.facilityId, "encounter.read")
                ? summaries.findByAdmissionId(a.getId()).map(SummaryView::of).orElse(null) : null;
        return new AdmissionView(a.getId(), a.admissionNumber, patients.summaries(List.of(a.patientId)).get(a.patientId), a.encounterId,
                a.facilityId, staff.find(a.doctorId).map(StaffDirectory.StaffSummary::fullName).orElse(null), a.bedId, place.bedCode(),
                place.wardName(), a.status, a.reason, a.admittedAt, a.dischargedAt, stays, summary);
    }
}
