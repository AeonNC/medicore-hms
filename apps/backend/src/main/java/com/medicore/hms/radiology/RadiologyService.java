package com.medicore.hms.radiology;

import com.medicore.hms.billing.BillingService;
import com.medicore.hms.clinical.EncounterDirectory;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

import static com.medicore.hms.radiology.RadiologyApi.*;

/** Order → schedule → perform → report → sign. */
@Service
class RadiologyService {

    private final ImagingProcedureRepository procedures;
    private final ImagingOrderRepository orders;
    private final ImagingReportRepository reports;
    private final ImagingArchive archive;
    private final EncounterDirectory encounters;
    private final PatientService patients;
    private final BillingService billing;
    private final DocumentNumbers numbers;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    RadiologyService(ImagingProcedureRepository procedures, ImagingOrderRepository orders, ImagingReportRepository reports,
                     ImagingArchive archive, EncounterDirectory encounters, PatientService patients, BillingService billing,
                     DocumentNumbers numbers) {
        this.procedures = procedures;
        this.orders = orders;
        this.reports = reports;
        this.archive = archive;
        this.encounters = encounters;
        this.patients = patients;
        this.billing = billing;
        this.numbers = numbers;
    }

    @Transactional(readOnly = true)
    List<ImagingProcedureView> procedures() {
        return procedures.findByActiveTrueOrderByName().stream().map(RadiologyService::view).toList();
    }

    @Transactional
    ImagingProcedureView createProcedure(ImagingProcedureRequest req) {
        FacilityScope.require(null, "rad.catalog"); // one list for every facility
        if (!Set.of(0, 5, 12, 18, 28).contains(req.gstRate().intValue()) || req.gstRate().stripTrailingZeros().scale() > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GST_RATE", "GST rate must be 0, 5, 12, 18 or 28 per cent");
        }
        if (procedures.existsByCode(req.code())) {
            throw new ApiException(HttpStatus.CONFLICT, "PROCEDURE_CODE_TAKEN", "Procedure code already exists");
        }
        ImagingProcedure p = new ImagingProcedure();
        p.code = req.code();
        p.name = req.name().trim();
        p.modality = req.modality();
        p.price = req.price();
        p.gstRate = req.gstRate();
        return view(procedures.save(p));
    }

    @Transactional
    ImagingOrderView order(ImagingOrderRequest req) {
        var visit = encounters.require(req.encounterId());
        FacilityScope.require(visit.facilityId(), "rad.order");
        patients.assertAccess(visit.patientId(), "IMAGING_ORDER");
        if (!visit.open()) throw new ApiException(HttpStatus.CONFLICT, "ENCOUNTER_CLOSED", "The visit is closed");
        ImagingProcedure p = procedures.findById(req.procedureId()).filter(x -> x.active)
                .orElseThrow(() -> ApiException.notFound("Imaging procedure"));
        ImagingOrder o = new ImagingOrder();
        o.orderNumber = numbers.next("IMG");
        o.patientId = visit.patientId();
        o.encounterId = visit.id();
        o.facilityId = visit.facilityId();
        o.procedureId = p.getId();
        o.procedureName = p.name;
        o.modality = p.modality;
        o.price = p.price;
        o.gstRate = p.gstRate;
        o.priority = req.priority();
        o.clinicalNotes = req.clinicalNotes();
        o.orderedByName = CurrentUser.name();
        return view(orders.save(o));
    }

    @Transactional // not read-only: opening a patient's imaging is audited
    List<ImagingOrderSummary> list(UUID facilityId, UUID patientId, UUID encounterId) {
        List<ImagingOrder> found;
        if (encounterId != null) {
            var visit = encounters.require(encounterId);
            FacilityScope.require(visit.facilityId(), "rad.read");
            patients.assertAccess(visit.patientId(), "IMAGING_LIST");
            found = orders.findByEncounterIdOrderByCreatedAtDesc(encounterId);
        } else if (patientId != null) {
            patients.assertAccess(patientId, "IMAGING_LIST");
            found = orders.findByPatientIdOrderByCreatedAtDesc(patientId).stream()
                    .filter(o -> FacilityScope.allows(o.facilityId, "rad.read")).toList();
        } else {
            FacilityScope.require(facilityId, "rad.read");
            found = orders.findTop200ByFacilityIdAndStatusNotOrderByCreatedAtDesc(facilityId, ImagingOrder.Status.CANCELLED);
        }
        var people = patients.summaries(found.stream().map(o -> o.patientId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        return found.stream().map(o -> new ImagingOrderSummary(o.getId(), o.orderNumber, people.get(o.patientId),
                hidden.contains(o.patientId) ? "Restricted" : o.procedureName, hidden.contains(o.patientId) ? null : o.modality,
                o.priority, o.status, o.getCreatedAt(), o.scheduledAt)).toList();
    }

    @Transactional
    ImagingOrderView get(UUID id) {
        return view(open(id, "rad.read", "IMAGING_VIEW"));
    }

    @Transactional
    ImagingOrderView schedule(UUID id, Instant at) {
        ImagingOrder o = open(id, "rad.perform", "IMAGING_SCHEDULE");
        expect(o, ImagingOrder.Status.ORDERED, ImagingOrder.Status.SCHEDULED);
        o.status = ImagingOrder.Status.SCHEDULED;
        o.scheduledAt = at;
        if (o.accessionNumber == null) o.accessionNumber = numbers.next("RAD");
        return view(o);
    }

    @Transactional
    ImagingOrderView perform(UUID id) {
        ImagingOrder o = open(id, "rad.perform", "IMAGING_PERFORM");
        expect(o, ImagingOrder.Status.SCHEDULED);
        o.status = ImagingOrder.Status.PERFORMED;
        o.performedAt = Instant.now();
        o.studyUid = archive.register(o.accessionNumber);
        o.billId = billing.createItemisedBill(o.patientId, o.facilityId,
                List.of(new BillingService.ExternalLine("Imaging: " + o.procedureName, 1, o.price, o.gstRate)));
        return view(o);
    }

    @Transactional
    ImagingOrderView cancel(UUID id, String reason) {
        ImagingOrder o = open(id, "rad.order", "IMAGING_CANCEL");
        expect(o, ImagingOrder.Status.ORDERED, ImagingOrder.Status.SCHEDULED);
        o.status = ImagingOrder.Status.CANCELLED;
        o.cancelReason = reason.trim();
        return view(o);
    }

    /** Saves the draft, or starts an addendum if the latest report is already signed. */
    @Transactional
    ImagingOrderView report(UUID id, ImagingReportRequest req) {
        ImagingOrder o = open(id, "rad.report", "IMAGING_REPORT");
        expect(o, ImagingOrder.Status.PERFORMED, ImagingOrder.Status.REPORTED, ImagingOrder.Status.SIGNED);
        ImagingReport latest = latest(reports.findByOrderId(id));
        ImagingReport r = latest;
        if (latest == null || latest.signedAt != null) {
            r = new ImagingReport();
            r.orderId = id;
            if (latest != null) {
                if (req.addendumReason() == null || req.addendumReason().isBlank()) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "REASON_REQUIRED", "Say why the signed report is being changed");
                }
                r.supersedesId = latest.getId();
                r.addendumReason = req.addendumReason().trim();
            }
        }
        r.findings = req.findings().trim();
        r.impression = req.impression().trim();
        r.authorName = CurrentUser.name();
        // Urgent news does not wait for the signature, and unticking does not withdraw it.
        if (req.critical() && r.criticalRaisedAt == null) r.criticalRaisedAt = Instant.now();
        reports.saveAndFlush(r);
        o.status = ImagingOrder.Status.REPORTED;
        return view(o);
    }

    @Transactional
    ImagingOrderView sign(UUID id) {
        ImagingOrder o = open(id, "rad.report", "IMAGING_SIGN");
        expect(o, ImagingOrder.Status.REPORTED);
        ImagingReport r = latest(reports.findByOrderId(id));
        r.signedAt = Instant.now();
        r.signedByName = CurrentUser.name();
        o.status = ImagingOrder.Status.SIGNED;
        events.publishEvent(new RadiologyEvents.ReportSigned(o.getId(), o.patientId));
        return view(o);
    }

    @Transactional(readOnly = true)
    List<ImagingAlertView> alerts(UUID facilityId) {
        FacilityScope.require(facilityId, "rad.read");
        List<ImagingReport> open = reports.openAlerts(facilityId);
        Map<UUID, ImagingOrder> byId = orders.findAllById(open.stream().map(r -> r.orderId).toList()).stream()
                .collect(Collectors.toMap(ImagingOrder::getId, o -> o));
        var people = patients.summaries(byId.values().stream().map(o -> o.patientId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        return open.stream().map(r -> {
            ImagingOrder o = byId.get(r.orderId);
            boolean withheld = hidden.contains(o.patientId);
            return new ImagingAlertView(r.getId(), o.getId(), people.get(o.patientId), withheld ? "Restricted" : o.procedureName,
                    withheld ? null : r.impression, r.criticalRaisedAt);
        }).toList();
    }

    @Transactional
    void acknowledge(UUID reportId, String note) {
        ImagingReport r = reports.findById(reportId).filter(x -> x.criticalRaisedAt != null)
                .orElseThrow(() -> ApiException.notFound("Alert"));
        open(r.orderId, "rad.order", "IMAGING_ALERT_ACKNOWLEDGE");
        if (r.acknowledgedAt != null) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Already acknowledged");
        r.acknowledgedAt = Instant.now();
        r.acknowledgedByName = CurrentUser.name();
        r.acknowledgeNote = note.trim();
    }

    private ImagingOrder open(UUID id, String permission, String action) {
        ImagingOrder o = orders.findById(id).orElseThrow(() -> ApiException.notFound("Imaging order"));
        FacilityScope.require(o.facilityId, permission);
        patients.assertAccess(o.patientId, action);
        return o;
    }

    private static void expect(ImagingOrder o, ImagingOrder.Status... allowed) {
        if (!Arrays.asList(allowed).contains(o.status)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "The order is " + o.status.name().toLowerCase());
        }
    }

    private static ImagingReport latest(List<ImagingReport> chain) {
        Set<UUID> replaced = chain.stream().map(r -> r.supersedesId).filter(Objects::nonNull).collect(Collectors.toSet());
        return chain.stream().filter(r -> !replaced.contains(r.getId())).findFirst().orElse(null);
    }

    private static ImagingProcedureView view(ImagingProcedure p) {
        return new ImagingProcedureView(p.getId(), p.code, p.name, p.modality, p.price);
    }

    /** Radiologists see the newest draft; everyone else the newest signed report. */
    private ImagingOrderView view(ImagingOrder o) {
        List<ImagingReport> chain = reports.findByOrderId(o.getId());
        Map<UUID, ImagingReport> byId = chain.stream().collect(Collectors.toMap(ImagingReport::getId, r -> r));
        ImagingReport shown = latest(chain);
        boolean author = FacilityScope.allows(o.facilityId, "rad.report");
        while (!author && shown != null && shown.signedAt == null) shown = byId.get(shown.supersedesId);
        ImagingReportView report = shown == null ? null : new ImagingReportView(shown.findings, shown.impression, shown.authorName,
                shown.signedByName, shown.signedAt, shown.criticalRaisedAt != null, shown.addendumReason,
                shown.supersedesId == null ? null : byId.get(shown.supersedesId).impression);
        return new ImagingOrderView(o.getId(), o.orderNumber, o.accessionNumber, patients.summaries(List.of(o.patientId)).get(o.patientId),
                o.encounterId, o.facilityId, o.procedureName, o.modality, o.priority, o.status, o.clinicalNotes, o.orderedByName,
                o.getCreatedAt(), o.scheduledAt, o.performedAt, o.studyUid, o.cancelReason, report);
    }
}
