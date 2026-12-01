package com.medicore.hms.theatre;

import com.medicore.hms.billing.BillingService;
import com.medicore.hms.clinical.EncounterDirectory;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import com.medicore.hms.workforce.StaffDirectory;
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
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Booking → checklists → operation → recovery → completed. */
@RestController
@RequestMapping("/api/v1/theatre")
@Tag(name = "Operation theatre")
class TheatreController {

    enum Stage { PREOP, SIGN_IN, TIME_OUT, SIGN_OUT }

    enum NoteKind { OPERATION, ANAESTHESIA }

    /** Short form of the usual surgical safety checklist. Have a clinician review the wording before real use. */
    static final Map<Stage, List<String>> ITEMS = Map.of(
            Stage.PREOP, List.of("Consent signed", "Fasting confirmed", "Operation site marked", "Allergies reviewed", "Investigations available"),
            Stage.SIGN_IN, List.of("Identity, site and procedure confirmed", "Anaesthesia machine and drugs checked", "Pulse oximeter working", "Airway and blood loss risk assessed"),
            Stage.TIME_OUT, List.of("Team introduced by name and role", "Patient, site and procedure said aloud", "Antibiotic prophylaxis considered", "Critical steps and concerns discussed"),
            Stage.SIGN_OUT, List.of("Procedure recorded", "Instrument, sponge and needle counts correct", "Specimens labelled", "Recovery concerns handed over"));

    record TheatreRequest(@NotNull UUID facilityId, @NotBlank @Pattern(regexp = "[A-Z0-9-]{2,20}") String code, @NotBlank @Size(max = 120) String name) {}

    record TheatreView(UUID id, String code, String name) {}

    record SurgeryRequest(@NotNull UUID encounterId, @NotNull UUID theatreId, @NotNull UUID surgeonId, @NotBlank @Size(max = 120) String anaesthetist,
                          @NotBlank @Size(max = 200) String procedureName, @NotNull Surgery.Urgency urgency, @NotNull Instant start,
                          @Min(15) @Max(1440) int minutes, UUID tariffId) {}

    record SurgerySlotRequest(@NotNull UUID theatreId, @NotNull Instant start, @Min(15) @Max(1440) int minutes) {}

    record ChecklistRequest(@NotNull Stage stage, @NotNull @Size(max = 30) List<String> confirmed) {}

    record SurgeryNoteRequest(@NotNull NoteKind kind, @NotBlank @Size(max = 8000) String text) {}

    record SurgeryCancelRequest(@NotBlank @Size(max = 300) String reason) {}

    record ChecklistView(Stage stage, List<String> items, String by, Instant at) {}

    record SurgeryNoteView(NoteKind kind, String text, String by, Instant at) {}

    record SurgerySummary(UUID id, String surgeryNumber, PatientService.PatientSummary patient, String theatreName, String surgeonName,
                          String procedureName, Surgery.Urgency urgency, Instant startsAt, Instant endsAt, Surgery.Status status) {}

    record SurgeryView(UUID id, String surgeryNumber, PatientService.PatientSummary patient, UUID encounterId, UUID facilityId,
                       UUID theatreId, String theatreName, String surgeonName, String anaesthetist, String procedureName,
                       Surgery.Urgency urgency, Instant startsAt, Instant endsAt, Surgery.Status status, String cancelReason,
                       List<ChecklistView> checklists, List<SurgeryNoteView> notes) {}

    private final TheatreRepository theatres;
    private final SurgeryRepository surgeries;
    private final EncounterDirectory encounters;
    private final PatientService patients;
    private final StaffDirectory staff;
    private final BillingService billing;
    private final DocumentNumbers numbers;
    private final JdbcClient jdbc;
    private final ZoneId zone;

    TheatreController(TheatreRepository theatres, SurgeryRepository surgeries, EncounterDirectory encounters, PatientService patients,
                      StaffDirectory staff, BillingService billing, DocumentNumbers numbers, JdbcClient jdbc,
                      @Value("${medicore.timezone}") String zone) {
        this.theatres = theatres;
        this.surgeries = surgeries;
        this.encounters = encounters;
        this.patients = patients;
        this.staff = staff;
        this.billing = billing;
        this.numbers = numbers;
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    @GetMapping("/theatres")
    @PreAuthorize("hasAuthority('ot.read')")
    List<TheatreView> theatres(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "ot.read");
        return theatres.findByFacilityIdOrderByName(facilityId).stream().filter(t -> t.active)
                .map(t -> new TheatreView(t.getId(), t.code, t.name)).toList();
    }

    @PostMapping("/theatres")
    @PreAuthorize("hasAuthority('ot.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    TheatreView createTheatre(@Valid @RequestBody TheatreRequest req) {
        FacilityScope.require(req.facilityId(), "ot.manage");
        if (theatres.existsByFacilityIdAndCode(req.facilityId(), req.code())) {
            throw new ApiException(HttpStatus.CONFLICT, "THEATRE_CODE_TAKEN", "Theatre code already exists");
        }
        Theatre t = new Theatre();
        t.facilityId = req.facilityId();
        t.code = req.code();
        t.name = req.name().trim();
        theatres.save(t);
        return new TheatreView(t.getId(), t.code, t.name);
    }

    @GetMapping("/checklists")
    @PreAuthorize("hasAuthority('ot.read')")
    Map<Stage, List<String>> checklists() {
        return new EnumMap<>(ITEMS);
    }

    @GetMapping("/surgeries")
    @PreAuthorize("hasAuthority('ot.read')")
    @Transactional
    List<SurgerySummary> list(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) LocalDate date,
                              @RequestParam(required = false) UUID encounterId) {
        List<Surgery> found;
        if (encounterId != null) {
            var visit = encounters.require(encounterId);
            FacilityScope.require(visit.facilityId(), "ot.read");
            patients.assertAccess(visit.patientId(), "SURGERY_LIST");
            found = surgeries.findByEncounterIdOrderByStartsAt(encounterId);
        } else {
            FacilityScope.require(facilityId, "ot.read");
            LocalDate day = date != null ? date : LocalDate.now(zone);
            found = surgeries.findByFacilityIdAndStartsAtGreaterThanEqualAndStartsAtLessThanOrderByStartsAt(
                    facilityId, day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant());
        }
        var people = patients.summaries(found.stream().map(s -> s.patientId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        var doctors = staff.summaries(found.stream().map(s -> s.surgeonId).toList());
        return found.stream().map(s -> new SurgerySummary(s.getId(), s.surgeryNumber, people.get(s.patientId), theatreName(s.theatreId),
                name(doctors.get(s.surgeonId)), hidden.contains(s.patientId) ? "Restricted" : s.procedureName, s.urgency, s.startsAt,
                s.endsAt, s.status)).toList();
    }

    @GetMapping("/surgeries/{id}")
    @PreAuthorize("hasAuthority('ot.read')")
    @Transactional
    SurgeryView get(@PathVariable UUID id) {
        return view(open(id, "ot.read", "SURGERY_VIEW"));
    }

    @PostMapping("/surgeries")
    @PreAuthorize("hasAuthority('ot.book')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    SurgeryView book(@Valid @RequestBody SurgeryRequest req) {
        var visit = encounters.require(req.encounterId());
        FacilityScope.require(visit.facilityId(), "ot.book");
        patients.assertAccess(visit.patientId(), "SURGERY_BOOK");
        if (!visit.open()) throw new ApiException(HttpStatus.CONFLICT, "ENCOUNTER_CLOSED", "The visit is closed");
        staff.find(req.surgeonId())
                .filter(s -> s.active() && s.staffType().equals("DOCTOR") && s.facilityId().equals(visit.facilityId()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "NOT_A_DOCTOR", "Pick an active doctor of this facility"));
        if (req.tariffId() != null) billing.tariffLine(req.tariffId()); // fails early if the tariff is unknown
        Surgery s = new Surgery();
        s.surgeryNumber = numbers.next("OT");
        s.patientId = visit.patientId();
        s.encounterId = visit.id();
        s.facilityId = visit.facilityId();
        s.surgeonId = req.surgeonId();
        s.anaesthetist = req.anaesthetist().trim();
        s.procedureName = req.procedureName().trim();
        s.urgency = req.urgency();
        s.tariffId = req.tariffId();
        place(s, req.theatreId(), req.start(), req.minutes());
        return view(surgeries.saveAndFlush(s));
    }

    @PutMapping("/surgeries/{id}/slot")
    @PreAuthorize("hasAuthority('ot.book')")
    @Transactional
    SurgeryView move(@PathVariable UUID id, @Valid @RequestBody SurgerySlotRequest req) {
        Surgery s = open(id, "ot.book", "SURGERY_MOVE");
        expect(s, Surgery.Status.BOOKED);
        place(s, req.theatreId(), req.start(), req.minutes());
        return view(surgeries.saveAndFlush(s));
    }

    @PostMapping("/surgeries/{id}/cancel")
    @PreAuthorize("hasAuthority('ot.book')")
    @Transactional
    SurgeryView cancel(@PathVariable UUID id, @Valid @RequestBody SurgeryCancelRequest req) {
        Surgery s = open(id, "ot.book", "SURGERY_CANCEL");
        expect(s, Surgery.Status.BOOKED);
        s.status = Surgery.Status.CANCELLED;
        s.cancelReason = req.reason().trim();
        return view(s);
    }

    @PostMapping("/surgeries/{id}/checklist")
    @PreAuthorize("hasAuthority('ot.checklist')")
    @Transactional
    SurgeryView checklist(@PathVariable UUID id, @Valid @RequestBody ChecklistRequest req) {
        Surgery s = open(id, "ot.checklist", "SURGERY_CHECKLIST");
        expect(s, req.stage() == Stage.SIGN_OUT ? Surgery.Status.IN_PROGRESS : Surgery.Status.BOOKED);
        if (done(id).contains(req.stage())) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "This checklist is already recorded");
        if (!new HashSet<>(req.confirmed()).containsAll(ITEMS.get(req.stage()))) {
            throw new ApiException(HttpStatus.CONFLICT, "CHECKLIST_INCOMPLETE", "Confirm every item");
        }
        jdbc.sql("insert into theatre.checklist (surgery_id, stage, items, by_name) values (?, ?, ?, ?)")
                .params(id, req.stage().name(), String.join("\n", ITEMS.get(req.stage())), CurrentUser.name()).update();
        return view(s);
    }

    @PostMapping("/surgeries/{id}/start")
    @PreAuthorize("hasAuthority('ot.note')")
    @Transactional
    SurgeryView start(@PathVariable UUID id) {
        Surgery s = open(id, "ot.note", "SURGERY_START");
        expect(s, Surgery.Status.BOOKED);
        if (!done(id).containsAll(EnumSet.of(Stage.PREOP, Stage.SIGN_IN, Stage.TIME_OUT))) {
            throw new ApiException(HttpStatus.CONFLICT, "CHECKLIST_INCOMPLETE", "Complete the pre-operative, sign-in and time-out checklists first");
        }
        s.status = Surgery.Status.IN_PROGRESS;
        return view(s);
    }

    @PostMapping("/surgeries/{id}/notes")
    @PreAuthorize("hasAuthority('ot.note')")
    @Transactional
    SurgeryView note(@PathVariable UUID id, @Valid @RequestBody SurgeryNoteRequest req) {
        Surgery s = open(id, "ot.note", "SURGERY_NOTE");
        expect(s, Surgery.Status.IN_PROGRESS, Surgery.Status.RECOVERY, Surgery.Status.COMPLETED);
        jdbc.sql("insert into theatre.note (id, surgery_id, kind, text, by_name) values (?, ?, ?, ?, ?)")
                .params(Uuid7.next(), id, req.kind().name(), req.text().trim(), CurrentUser.name()).update();
        return view(s);
    }

    @PostMapping("/surgeries/{id}/finish")
    @PreAuthorize("hasAuthority('ot.note')")
    @Transactional
    SurgeryView finish(@PathVariable UUID id) {
        Surgery s = open(id, "ot.note", "SURGERY_FINISH");
        expect(s, Surgery.Status.IN_PROGRESS);
        if (!done(id).contains(Stage.SIGN_OUT)) {
            throw new ApiException(HttpStatus.CONFLICT, "CHECKLIST_INCOMPLETE", "Complete the sign-out checklist first");
        }
        var written = notesOf(id).stream().map(SurgeryNoteView::kind).collect(java.util.stream.Collectors.toSet());
        if (written.size() < NoteKind.values().length) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTE_REQUIRED", "Write the operation note and the anaesthesia note first");
        }
        s.status = Surgery.Status.RECOVERY;
        if (s.tariffId != null) {
            s.billId = billing.createItemisedBill(s.patientId, s.facilityId, List.of(billing.tariffLine(s.tariffId)));
        }
        return view(s);
    }

    @PostMapping("/surgeries/{id}/complete")
    @PreAuthorize("hasAuthority('ot.note')")
    @Transactional
    SurgeryView complete(@PathVariable UUID id) {
        Surgery s = open(id, "ot.note", "SURGERY_COMPLETE");
        expect(s, Surgery.Status.RECOVERY);
        s.status = Surgery.Status.COMPLETED;
        return view(s);
    }

    /** Locks the theatre and the surgeon (always in that order), so simultaneous bookings queue and the check is true. */
    private void place(Surgery s, UUID theatreId, Instant start, int minutes) {
        Theatre theatre = theatres.findById(theatreId).filter(t -> t.active && t.facilityId.equals(s.facilityId))
                .orElseThrow(() -> ApiException.notFound("Theatre"));
        jdbc.sql("select id from theatre.theatre where id = ? for update").param(theatre.getId()).query(UUID.class).single();
        jdbc.sql("select id from hr.staff where id = ? for update").param(s.surgeonId).query(UUID.class).single();
        Instant from = start.truncatedTo(ChronoUnit.MINUTES);
        Instant to = from.plus(Duration.ofMinutes(minutes));
        if (taken("theatre_id", theatreId, s.getId(), from, to)) {
            throw new ApiException(HttpStatus.CONFLICT, "THEATRE_BUSY", "The theatre is booked at that time");
        }
        if (taken("surgeon_id", s.surgeonId, s.getId(), from, to)) {
            throw new ApiException(HttpStatus.CONFLICT, "SURGEON_BUSY", "The surgeon is operating at that time");
        }
        s.theatreId = theatreId;
        s.startsAt = from;
        s.endsAt = to;
    }

    private boolean taken(String column, UUID value, UUID self, Instant from, Instant to) {
        return jdbc.sql("select count(*) from theatre.surgery where " + column
                        + " = ? and id <> ? and status <> 'CANCELLED' and deleted_at is null and starts_at < ? and ends_at > ?")
                .params(value, self, Timestamp.from(to), Timestamp.from(from)).query(Long.class).single() > 0;
    }

    private Surgery open(UUID id, String permission, String action) {
        Surgery s = surgeries.findById(id).orElseThrow(() -> ApiException.notFound("Surgery"));
        FacilityScope.require(s.facilityId, permission);
        patients.assertAccess(s.patientId, action);
        return s;
    }

    private static void expect(Surgery s, Surgery.Status... allowed) {
        if (!Arrays.asList(allowed).contains(s.status)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "The surgery is " + s.status.name().toLowerCase().replace('_', ' '));
        }
    }

    private Set<Stage> done(UUID surgeryId) {
        Set<Stage> stages = EnumSet.noneOf(Stage.class);
        jdbc.sql("select stage from theatre.checklist where surgery_id = ?").param(surgeryId).query(String.class).list()
                .forEach(s -> stages.add(Stage.valueOf(s)));
        return stages;
    }

    private List<SurgeryNoteView> notesOf(UUID surgeryId) {
        return jdbc.sql("select kind, text, by_name, written_at from theatre.note where surgery_id = ? order by written_at").param(surgeryId)
                .query((rs, i) -> new SurgeryNoteView(NoteKind.valueOf(rs.getString("kind")), rs.getString("text"), rs.getString("by_name"),
                        rs.getObject("written_at", Timestamp.class).toInstant())).list();
    }

    private String theatreName(UUID id) {
        return theatres.findById(id).map(t -> t.name).orElse(null);
    }

    private static String name(StaffDirectory.StaffSummary s) {
        return s == null ? null : s.fullName();
    }

    private SurgeryView view(Surgery s) {
        List<ChecklistView> checklists = jdbc.sql("select stage, items, by_name, done_at from theatre.checklist where surgery_id = ? order by done_at")
                .param(s.getId()).query((rs, i) -> new ChecklistView(Stage.valueOf(rs.getString("stage")),
                        List.of(rs.getString("items").split("\n")), rs.getString("by_name"), rs.getObject("done_at", Timestamp.class).toInstant()))
                .list();
        return new SurgeryView(s.getId(), s.surgeryNumber, patients.summaries(List.of(s.patientId)).get(s.patientId), s.encounterId,
                s.facilityId, s.theatreId, theatreName(s.theatreId), staff.find(s.surgeonId).map(StaffDirectory.StaffSummary::fullName).orElse(null),
                s.anaesthetist, s.procedureName, s.urgency, s.startsAt, s.endsAt, s.status, s.cancelReason, checklists, notesOf(s.getId()));
    }
}
