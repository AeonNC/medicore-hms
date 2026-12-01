package com.medicore.hms.inpatient;

import com.medicore.hms.clinical.InpatientVisits;
import com.medicore.hms.organization.BedDirectory;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** Cancelling a mistaken admission, missed doses, nursing notes and intake/output. */
@RestController
@RequestMapping("/api/v1/inpatient/admissions")
@Tag(name = "Ward care")
class WardCareController {

    /** Usual ward drug round times. Nursing leadership must confirm them. */
    private static final Map<String, List<LocalTime>> ROUND_TIMES = Map.of(
            "OD", times(9), "BD", times(9, 21), "TDS", times(8, 14, 20), "QID", times(6, 12, 18, 22), "HS", times(22));
    private static final Duration GRACE = Duration.ofHours(1);

    record AdmissionCancelRequest(@NotBlank @Size(max = 300) String reason) {}

    record NursingNoteRequest(@NotBlank @Size(max = 4000) String text) {}

    record FluidRequest(@NotNull @Pattern(regexp = "IN|OUT") String direction, @NotBlank @Size(max = 60) String kind,
                        @Min(1) @Max(5000) int volumeMl) {}

    record StrikeRequest(@NotBlank @Size(max = 300) String reason) {}

    record NursingNoteView(String text, String by, Instant at) {}

    record FluidView(UUID id, String direction, String kind, int volumeMl, String by, Instant at, String struckReason) {}

    record NursingView(List<NursingNoteView> notes, List<FluidView> fluids, int intakeToday, int outputToday) {}

    record OverdueDose(UUID admissionId, PatientService.PatientSummary patient, String wardName, String bedCode, String drugName,
                       String dose, String frequency, int missed) {}

    private final AdmissionRepository admissions;
    private final InpatientService inpatient;
    private final InpatientVisits visits;
    private final BedDirectory beds;
    private final PatientService patients;
    private final AuditSink audit;
    private final JdbcClient jdbc;
    private final ZoneId zone;

    WardCareController(AdmissionRepository admissions, InpatientService inpatient, InpatientVisits visits, BedDirectory beds,
                       PatientService patients, AuditSink audit, JdbcClient jdbc, @Value("${medicore.timezone}") String zone) {
        this.admissions = admissions;
        this.inpatient = inpatient;
        this.visits = visits;
        this.beds = beds;
        this.patients = patients;
        this.audit = audit;
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    /** Only for a stay on which nothing has happened; anything else ends with a discharge. */
    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('admission.manage')")
    @Transactional
    InpatientApi.AdmissionView cancel(@PathVariable UUID id, @Valid @RequestBody AdmissionCancelRequest req) {
        Admission a = open(id, "admission.manage", "ADMISSION_CANCEL");
        jdbc.sql("select id from inpatient.admission where id = ? for update").param(id).query(UUID.class).single();
        requireAdmitted(a);
        boolean cared = jdbc.sql("""
                select exists (select 1 from clinical.vital_sign where encounter_id = :encounter)
                    or exists (select 1 from clinical.clinical_note where encounter_id = :encounter)
                    or exists (select 1 from clinical.diagnosis where encounter_id = :encounter)
                    or exists (select 1 from clinical.prescription where encounter_id = :encounter)
                    or exists (select 1 from clinical.referral where encounter_id = :encounter)
                    or exists (select 1 from lab.lab_order where encounter_id = :encounter and status <> 'CANCELLED')
                    or exists (select 1 from radiology.imaging_order where encounter_id = :encounter and status <> 'CANCELLED')
                    or exists (select 1 from theatre.surgery where encounter_id = :encounter and status <> 'CANCELLED')
                    or exists (select 1 from bloodbank.request where encounter_id = :encounter and status <> 'CANCELLED')
                    or exists (select 1 from inpatient.medication_administration where admission_id = :admission)
                    or exists (select 1 from inpatient.nursing_note where admission_id = :admission)
                    or exists (select 1 from inpatient.fluid_entry where admission_id = :admission)
                    or exists (select 1 from inpatient.bed_charge c join billing.bill b on b.id = c.bill_id
                               where c.admission_id = :admission and b.status <> 'CANCELLED')""")
                .param("encounter", a.encounterId).param("admission", id).query(Boolean.class).single();
        if (cared) {
            throw new ApiException(HttpStatus.CONFLICT, "CARE_RECORDED", "Care is already recorded on this stay: discharge the patient instead");
        }
        a.status = Admission.Status.CANCELLED;
        a.cancelReason = req.reason().trim();
        admissions.saveAndFlush(a);
        visits.cancel(a.encounterId);
        beds.release(a.bedId);
        jdbc.sql("update inpatient.bed_stay set to_at = now() where admission_id = ? and to_at is null").param(id).update();
        audit.recordPatient("ADMISSION_CANCELLED", a.patientId, "SUCCESS", Map.of("admission", a.admissionNumber));
        return inpatient.get(id);
    }

    /** Doses whose round time passed in the last day with nothing recorded against them. */
    @GetMapping("/overdue-doses")
    @PreAuthorize("hasAuthority('mar.write')")
    @Transactional(readOnly = true)
    List<OverdueDose> overdue(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "mar.write");
        List<Admission> current = admissions.findByFacilityIdAndStatusOrderByAdmittedAt(facilityId, Admission.Status.ADMITTED);
        var people = patients.summaries(current.stream().map(a -> a.patientId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        Instant until = Instant.now().minus(GRACE);
        Instant since = until.minus(Duration.ofDays(1));
        List<OverdueDose> out = new ArrayList<>();
        for (Admission a : current) {
            var place = beds.place(a.bedId);
            for (var order : visits.orders(a.encounterId)) {
                if (order.cancelled() || !order.orderedAt().atZone(zone).toLocalDate().plusDays(order.durationDays())
                        .isAfter(LocalDate.now(zone))) continue;
                int due = dueBetween(order.frequency(), order.orderedAt(), since, until);
                if (due == 0) continue;
                long recorded = jdbc.sql("""
                        select count(*) from inpatient.medication_administration m
                        where m.admission_id = ? and m.prescription_id = ? and m.line_no = ? and m.administered_at > ?
                          and not exists (select 1 from inpatient.medication_error e where e.administration_id = m.id)""")
                        .params(a.getId(), order.prescriptionId(), order.lineNo(),
                                Timestamp.from(order.frequency().equals("STAT") ? Instant.EPOCH : since))
                        .query(Long.class).single();
                int missed = due - (int) recorded;
                if (missed <= 0) continue;
                boolean withheld = hidden.contains(a.patientId);
                out.add(new OverdueDose(a.getId(), people.get(a.patientId), place.wardName(), place.bedCode(),
                        withheld ? "Restricted" : order.drugName(), withheld ? null : order.dose(), withheld ? null : order.frequency(), missed));
            }
        }
        return out;
    }

    private int dueBetween(String frequency, Instant ordered, Instant since, Instant until) {
        if (frequency.equals("STAT")) return ordered.isAfter(until) ? 0 : 1;
        int due = 0;
        for (LocalDate day = since.atZone(zone).toLocalDate(); !day.isAfter(until.atZone(zone).toLocalDate()); day = day.plusDays(1)) {
            for (LocalTime time : ROUND_TIMES.getOrDefault(frequency, List.of())) {
                Instant at = day.atTime(time).atZone(zone).toInstant();
                if (at.isAfter(since) && !at.isAfter(until) && at.isAfter(ordered)) due++;
            }
        }
        return due;
    }

    @GetMapping("/{id}/nursing")
    @PreAuthorize("hasAuthority('encounter.read')")
    @Transactional
    NursingView nursing(@PathVariable UUID id) {
        open(id, "encounter.read", "NURSING_VIEW");
        return view(id);
    }

    @PostMapping("/{id}/nursing/notes")
    @PreAuthorize("hasAuthority('mar.write')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    NursingView note(@PathVariable UUID id, @Valid @RequestBody NursingNoteRequest req) {
        requireAdmitted(open(id, "mar.write", "NURSING_NOTE"));
        jdbc.sql("insert into inpatient.nursing_note (id, admission_id, text, by_name) values (?, ?, ?, ?)")
                .params(Uuid7.next(), id, req.text().trim(), CurrentUser.name()).update();
        return view(id);
    }

    @PostMapping("/{id}/nursing/fluids")
    @PreAuthorize("hasAuthority('mar.write')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    NursingView fluid(@PathVariable UUID id, @Valid @RequestBody FluidRequest req) {
        requireAdmitted(open(id, "mar.write", "FLUID_ENTRY"));
        jdbc.sql("insert into inpatient.fluid_entry (id, admission_id, direction, kind, volume_ml, by_name) values (?, ?, ?, ?, ?, ?)")
                .params(Uuid7.next(), id, req.direction(), req.kind().trim(), req.volumeMl(), CurrentUser.name()).update();
        return view(id);
    }

    @PostMapping("/{id}/nursing/fluids/{entryId}/error")
    @PreAuthorize("hasAuthority('mar.write')")
    @Transactional
    NursingView strike(@PathVariable UUID id, @PathVariable UUID entryId, @Valid @RequestBody StrikeRequest req) {
        open(id, "mar.write", "FLUID_STRUCK");
        int struck = jdbc.sql("""
                update inpatient.fluid_entry set struck_reason = ?, struck_by_name = ?
                where id = ? and admission_id = ? and struck_reason is null""")
                .params(req.reason().trim(), CurrentUser.name(), entryId, id).update();
        if (struck == 0) throw ApiException.notFound("Fluid entry");
        return view(id);
    }

    private NursingView view(UUID admissionId) {
        List<NursingNoteView> notes = jdbc.sql("select text, by_name, written_at from inpatient.nursing_note where admission_id = ? order by written_at desc")
                .param(admissionId).query((rs, i) -> new NursingNoteView(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant())).list();
        List<FluidView> fluids = jdbc.sql("""
                select id, direction, kind, volume_ml, by_name, recorded_at, struck_reason from inpatient.fluid_entry
                where admission_id = ? order by recorded_at desc limit 200""").param(admissionId)
                .query((rs, i) -> new FluidView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                        rs.getTimestamp(6).toInstant(), rs.getString(7))).list();
        Instant today = LocalDate.now(zone).atStartOfDay(zone).toInstant();
        var counted = fluids.stream().filter(f -> f.struckReason() == null && !f.at().isBefore(today)).toList();
        return new NursingView(notes, fluids,
                counted.stream().filter(f -> f.direction().equals("IN")).mapToInt(FluidView::volumeMl).sum(),
                counted.stream().filter(f -> f.direction().equals("OUT")).mapToInt(FluidView::volumeMl).sum());
    }

    private Admission open(UUID id, String permission, String action) {
        Admission a = admissions.findById(id).orElseThrow(() -> ApiException.notFound("Admission"));
        FacilityScope.require(a.facilityId, permission);
        patients.assertAccess(a.patientId, action);
        return a;
    }

    private static void requireAdmitted(Admission a) {
        if (a.status != Admission.Status.ADMITTED) throw new ApiException(HttpStatus.CONFLICT, "NOT_ADMITTED", "This stay has ended");
    }

    private static List<LocalTime> times(int... hours) {
        return Arrays.stream(hours).mapToObj(h -> LocalTime.of(h, 0)).toList();
    }
}
