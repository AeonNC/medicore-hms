package com.medicore.hms.lab;

import com.medicore.hms.billing.BillingService;
import com.medicore.hms.clinical.EncounterDirectory;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

import static com.medicore.hms.lab.LabApi.*;

/** Order → collect → receive → result → validate. Every read of a patient's tests goes through the patient access check. */
@Service
class LabService {

    private final LabTestRepository tests;
    private final LabOrderRepository orders;
    private final LabItemRepository items;
    private final LabResultRepository results;
    private final CriticalAlertRepository alerts;
    private final EncounterDirectory encounters;
    private final PatientService patients;
    private final BillingService billing;
    private final DocumentNumbers numbers;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    LabService(LabTestRepository tests, LabOrderRepository orders, LabItemRepository items, LabResultRepository results,
               CriticalAlertRepository alerts, EncounterDirectory encounters, PatientService patients, BillingService billing,
               DocumentNumbers numbers) {
        this.tests = tests;
        this.orders = orders;
        this.items = items;
        this.results = results;
        this.alerts = alerts;
        this.encounters = encounters;
        this.patients = patients;
        this.billing = billing;
        this.numbers = numbers;
    }

    // ---- catalog -----------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    List<LabTestView> tests() {
        return tests.findByActiveTrueOrderByName().stream().map(LabService::view).toList();
    }

    @Transactional
    LabTestView createTest(LabTestRequest req) {
        FacilityScope.require(null, "lab.catalog"); // one catalog for every facility
        if (!Set.of(0, 5, 12, 18, 28).contains(req.gstRate().intValue()) || req.gstRate().stripTrailingZeros().scale() > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GST_RATE", "GST rate must be 0, 5, 12, 18 or 28 per cent");
        }
        if (above(req.refLow(), req.refHigh()) || above(req.criticalLow(), req.criticalHigh())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RANGE", "The low limit is above the high limit");
        }
        if (tests.existsByCode(req.code())) throw new ApiException(HttpStatus.CONFLICT, "TEST_CODE_TAKEN", "Test code already exists");
        LabTest t = new LabTest();
        t.code = req.code();
        t.name = req.name().trim();
        t.specimen = req.specimen();
        t.unit = req.unit() == null || req.unit().isBlank() ? null : req.unit().trim();
        t.refLow = req.refLow();
        t.refHigh = req.refHigh();
        t.criticalLow = req.criticalLow();
        t.criticalHigh = req.criticalHigh();
        t.price = req.price();
        t.gstRate = req.gstRate();
        return view(tests.save(t));
    }

    // ---- ordering ----------------------------------------------------------------------------------

    @Transactional
    List<LabOrderView> order(LabOrderRequest req) {
        var visit = encounters.require(req.encounterId());
        FacilityScope.require(visit.facilityId(), "lab.order");
        patients.assertAccess(visit.patientId(), "LAB_ORDER");
        if (!visit.open()) throw new ApiException(HttpStatus.CONFLICT, "ENCOUNTER_CLOSED", "The visit is closed");
        List<LabTest> chosen = tests.findAllById(new LinkedHashSet<>(req.testIds())).stream().filter(t -> t.active).toList();
        if (chosen.size() != new HashSet<>(req.testIds()).size()) throw ApiException.notFound("Lab test");

        List<LabOrder> placed = new ArrayList<>();
        chosen.stream().collect(Collectors.groupingBy(t -> t.specimen, () -> new EnumMap<>(LabTest.Specimen.class), Collectors.toList()))
                .forEach((specimen, group) -> {
                    LabOrder o = new LabOrder();
                    o.orderNumber = numbers.next("LO");
                    o.patientId = visit.patientId();
                    o.encounterId = visit.id();
                    o.facilityId = visit.facilityId();
                    o.specimen = specimen;
                    o.priority = req.priority();
                    o.orderedByName = CurrentUser.name();
                    orders.save(o);
                    group.forEach(t -> items.save(item(o.getId(), t)));
                    placed.add(o);
                });
        return placed.stream().map(this::view).toList();
    }

    @Transactional
    LabOrderView cancel(UUID id, String reason) {
        LabOrder o = open(id, "lab.order", "LAB_CANCEL");
        expect(o, LabOrder.Status.ORDERED);
        o.status = LabOrder.Status.CANCELLED;
        o.cancelReason = reason.trim();
        return view(o);
    }

    // ---- reading -----------------------------------------------------------------------------------

    @Transactional // not read-only: opening a patient's tests is audited
    List<LabOrderSummary> list(UUID facilityId, UUID patientId, UUID encounterId) {
        List<LabOrder> found;
        if (encounterId != null) {
            var visit = encounters.require(encounterId);
            FacilityScope.require(visit.facilityId(), "lab.read");
            patients.assertAccess(visit.patientId(), "LAB_LIST");
            found = orders.findByEncounterIdOrderByCreatedAtDesc(encounterId);
        } else if (patientId != null) {
            patients.assertAccess(patientId, "LAB_LIST");
            found = orders.findByPatientIdOrderByCreatedAtDesc(patientId).stream()
                    .filter(o -> FacilityScope.allows(o.facilityId, "lab.read")).toList();
        } else {
            FacilityScope.require(facilityId, "lab.read");
            found = orders.findTop200ByFacilityIdAndStatusNotOrderByCreatedAtDesc(facilityId, LabOrder.Status.CANCELLED);
        }
        var people = patients.summaries(found.stream().map(o -> o.patientId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        var names = items.findByOrderIdInOrderByName(found.stream().map(LabOrder::getId).toList()).stream()
                .collect(Collectors.groupingBy(i -> i.orderId, Collectors.mapping(i -> i.name, Collectors.toList())));
        return found.stream().map(o -> new LabOrderSummary(o.getId(), o.orderNumber, o.sampleNumber, people.get(o.patientId),
                o.encounterId, o.specimen, o.priority, o.status, o.getCreatedAt(),
                hidden.contains(o.patientId) ? List.of("Restricted") : names.getOrDefault(o.getId(), List.of()))).toList();
    }

    @Transactional
    LabOrderView get(UUID id) {
        return view(open(id, "lab.read", "LAB_VIEW"));
    }

    // ---- bench -------------------------------------------------------------------------------------

    @Transactional
    LabOrderView collect(UUID id) {
        LabOrder o = open(id, "lab.collect", "LAB_COLLECT");
        expect(o, LabOrder.Status.ORDERED);
        o.status = LabOrder.Status.COLLECTED;
        o.sampleNumber = numbers.next("LAB");
        o.collectedAt = Instant.now();
        o.collectedByName = CurrentUser.name();
        o.billId = billing.createItemisedBill(o.patientId, o.facilityId, itemsOf(o).stream()
                .map(i -> new BillingService.ExternalLine("Lab: " + i.name, 1, i.price, i.gstRate)).toList());
        return view(o);
    }

    @Transactional
    LabOrderView receive(UUID id) {
        LabOrder o = open(id, "lab.result", "LAB_RECEIVE");
        expect(o, LabOrder.Status.COLLECTED);
        o.status = LabOrder.Status.RECEIVED;
        o.receivedAt = Instant.now();
        return view(o);
    }

    @Transactional
    LabOrderView enter(UUID id, LabResultRequest req) {
        LabOrder o = open(id, "lab.result", "LAB_RESULT");
        expect(o, LabOrder.Status.RECEIVED, LabOrder.Status.RESULTED, LabOrder.Status.VALIDATED);
        List<LabItem> lines = itemsOf(o);
        LabItem item = lines.stream().filter(i -> i.getId().equals(req.itemId())).findFirst()
                .orElseThrow(() -> ApiException.notFound("Test on this order"));
        LabResult previous = latest(results.findByItemIdIn(List.of(item.getId())));
        String reason = req.correctionReason() == null || req.correctionReason().isBlank() ? null : req.correctionReason().trim();
        if (previous != null && reason == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REASON_REQUIRED", "Say why the earlier result is being corrected");
        }
        LabResult r = new LabResult();
        r.itemId = item.getId();
        r.value = req.value().trim();
        r.flag = flag(item, r.value);
        r.enteredByName = CurrentUser.name();
        r.supersedesId = previous == null ? null : previous.getId();
        r.correctionReason = previous == null ? null : reason;
        results.saveAndFlush(r);

        // Urgent news does not wait for validation.
        if (r.flag == LabResult.Flag.CRITICAL) {
            CriticalAlert a = new CriticalAlert();
            a.orderId = o.getId();
            a.resultId = r.getId();
            a.testName = item.name;
            alerts.save(a);
        }
        Set<UUID> done = results.findByItemIdIn(lines.stream().map(LabItem::getId).toList()).stream()
                .map(x -> x.itemId).collect(Collectors.toSet());
        if (done.size() == lines.size()) o.status = LabOrder.Status.RESULTED;
        return view(o);
    }

    @Transactional
    LabOrderView validate(UUID id) {
        LabOrder o = open(id, "lab.validate", "LAB_VALIDATE");
        if (o.status == LabOrder.Status.RECEIVED) {
            throw new ApiException(HttpStatus.CONFLICT, "RESULTS_MISSING", "Enter every result before validating");
        }
        expect(o, LabOrder.Status.RESULTED);
        Instant now = Instant.now();
        byItem(itemsOf(o)).values().forEach(chain -> {
            LabResult r = latest(chain);
            if (r != null && r.validatedAt == null) {
                r.validatedAt = now;
                r.validatedByName = CurrentUser.name();
            }
        });
        o.status = LabOrder.Status.VALIDATED;
        results.flush(); // the message below reads the validated results with SQL
        events.publishEvent(new LabEvents.ResultsValidated(o.getId(), o.patientId));
        return view(o);
    }

    // ---- critical alerts ---------------------------------------------------------------------------

    @Transactional(readOnly = true)
    List<LabAlertView> alerts(UUID facilityId) {
        FacilityScope.require(facilityId, "lab.read");
        List<CriticalAlert> open = alerts.open(facilityId);
        Map<UUID, LabOrder> byId = orders.findAllById(open.stream().map(a -> a.orderId).toList()).stream()
                .collect(Collectors.toMap(LabOrder::getId, o -> o));
        var people = patients.summaries(byId.values().stream().map(o -> o.patientId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        return open.stream().map(a -> {
            UUID patient = byId.get(a.orderId).patientId;
            // The alert is always listed so it is not lost; what was found is for those who may open the record.
            if (hidden.contains(patient)) {
                return new LabAlertView(a.getId(), a.orderId, people.get(patient), "Restricted", null, null, a.raisedAt);
            }
            LabResult r = results.findById(a.resultId).orElseThrow();
            String unit = items.findById(r.itemId).map(i -> i.unit).orElse(null);
            return new LabAlertView(a.getId(), a.orderId, people.get(byId.get(a.orderId).patientId), a.testName, r.value, unit, a.raisedAt);
        }).toList();
    }

    @Transactional
    void acknowledge(UUID alertId, String note) {
        CriticalAlert a = alerts.findById(alertId).orElseThrow(() -> ApiException.notFound("Alert"));
        LabOrder o = orders.findById(a.orderId).orElseThrow(() -> ApiException.notFound("Lab order"));
        FacilityScope.require(o.facilityId, "lab.order", "lab.collect");
        patients.assertAccess(o.patientId, "LAB_ALERT_ACKNOWLEDGE");
        if (a.acknowledgedAt != null) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Already acknowledged");
        a.acknowledgedAt = Instant.now();
        a.acknowledgedByName = CurrentUser.name();
        a.note = note.trim();
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private LabOrder open(UUID id, String permission, String action) {
        LabOrder o = orders.findById(id).orElseThrow(() -> ApiException.notFound("Lab order"));
        FacilityScope.require(o.facilityId, permission);
        patients.assertAccess(o.patientId, action);
        return o;
    }

    private static void expect(LabOrder o, LabOrder.Status... allowed) {
        if (!Arrays.asList(allowed).contains(o.status)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "The order is " + o.status.name().toLowerCase());
        }
    }

    private List<LabItem> itemsOf(LabOrder o) {
        return items.findByOrderIdInOrderByName(List.of(o.getId()));
    }

    private Map<UUID, List<LabResult>> byItem(List<LabItem> lines) {
        return results.findByItemIdIn(lines.stream().map(LabItem::getId).toList()).stream()
                .collect(Collectors.groupingBy(r -> r.itemId));
    }

    /** The end of the correction chain: the one no other result replaces. */
    private static LabResult latest(List<LabResult> chain) {
        Set<UUID> replaced = chain.stream().map(r -> r.supersedesId).filter(Objects::nonNull).collect(Collectors.toSet());
        return chain.stream().filter(r -> !replaced.contains(r.getId())).findFirst().orElse(null);
    }

    private static LabResult.Flag flag(LabItem item, String value) {
        if (item.unit == null && item.refLow == null && item.refHigh == null && item.criticalLow == null && item.criticalHigh == null) {
            return null; // a text result
        }
        BigDecimal v;
        try {
            v = new BigDecimal(value);
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NUMBER_REQUIRED", "This test needs a number");
        }
        if (above(item.criticalLow, v) || above(v, item.criticalHigh)) return LabResult.Flag.CRITICAL;
        if (above(item.refLow, v)) return LabResult.Flag.LOW;
        if (above(v, item.refHigh)) return LabResult.Flag.HIGH;
        return LabResult.Flag.NORMAL;
    }

    private static boolean above(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) > 0;
    }

    private static LabItem item(UUID orderId, LabTest t) {
        LabItem i = new LabItem();
        i.orderId = orderId;
        i.testId = t.getId();
        i.name = t.name;
        i.unit = t.unit;
        i.refLow = t.refLow;
        i.refHigh = t.refHigh;
        i.criticalLow = t.criticalLow;
        i.criticalHigh = t.criticalHigh;
        i.price = t.price;
        i.gstRate = t.gstRate;
        return i;
    }

    private static LabTestView view(LabTest t) {
        return new LabTestView(t.getId(), t.code, t.name, t.specimen, t.unit, t.refLow, t.refHigh, t.price);
    }

    /** People who work on results see the newest value; everyone else sees only the newest validated one. */
    private LabOrderView view(LabOrder o) {
        boolean bench = FacilityScope.allows(o.facilityId, "lab.result", "lab.validate");
        List<LabItem> lines = itemsOf(o);
        Map<UUID, List<LabResult>> chains = byItem(lines);
        List<LabItemView> views = lines.stream().map(i -> {
            List<LabResult> chain = chains.getOrDefault(i.getId(), List.of());
            Map<UUID, LabResult> byId = chain.stream().collect(Collectors.toMap(LabResult::getId, r -> r));
            LabResult shown = latest(chain);
            while (!bench && shown != null && shown.validatedAt == null) shown = byId.get(shown.supersedesId);
            LabResultView result = shown == null ? null : new LabResultView(shown.value, shown.flag, shown.enteredByName,
                    shown.enteredAt, shown.validatedByName, shown.validatedAt, shown.correctionReason,
                    shown.supersedesId == null ? null : byId.get(shown.supersedesId).value);
            return new LabItemView(i.getId(), i.testId, i.name, i.unit, i.refLow, i.refHigh, result);
        }).toList();
        return new LabOrderView(o.getId(), o.orderNumber, o.sampleNumber, patients.summaries(List.of(o.patientId)).get(o.patientId),
                o.encounterId, o.facilityId, o.specimen, o.priority, o.status, o.orderedByName, o.getCreatedAt(), o.collectedByName,
                o.collectedAt, o.receivedAt, o.cancelReason, views);
    }
}
