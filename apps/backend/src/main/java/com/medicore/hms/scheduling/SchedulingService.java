package com.medicore.hms.scheduling;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.workforce.StaffDirectory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.medicore.hms.scheduling.SchedulingApi.*;

@Service
public class SchedulingService {

    private static final Duration WALK_IN_SLOT = Duration.ofMinutes(15);

    private final AvailabilityRepository availability;
    private final AppointmentRepository appointments;
    private final QueueTokenRepository tokens;
    private final StaffDirectory staff;
    private final PatientService patients;
    private final JdbcClient jdbc;
    private final ZoneId zone;
    private final org.springframework.context.ApplicationEventPublisher events;

    SchedulingService(AvailabilityRepository availability, AppointmentRepository appointments, QueueTokenRepository tokens,
                      StaffDirectory staff, PatientService patients, JdbcClient jdbc, @Value("${medicore.timezone}") String zone,
                      org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.availability = availability;
        this.appointments = appointments;
        this.tokens = tokens;
        this.staff = staff;
        this.patients = patients;
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    // ---- timetable and slots -----------------------------------------------------------------------

    @Transactional(readOnly = true)
    List<AvailabilityInput> timetable(UUID doctorId) {
        requireDoctorFacility(doctorId, "appointment.read");
        return availability.findByDoctorIdOrderByDayOfWeekAscStartTimeAsc(doctorId).stream()
                .map(a -> new AvailabilityInput(a.dayOfWeek, a.startTime, a.endTime, a.slotMinutes)).toList();
    }

    /** Replaces the doctor's weekly OPD timetable. Existing appointments are untouched. */
    @Transactional
    List<AvailabilityInput> replaceTimetable(UUID doctorId, List<AvailabilityInput> sessions) {
        var doctor = doctor(doctorId);
        FacilityScope.require(doctor.facilityId(), "availability.manage");
        sessions.forEach(s -> {
            if (!s.endTime().isAfter(s.startTime())) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SESSION", "Session end must be after its start");
        });
        availability.findByDoctorIdOrderByDayOfWeekAscStartTimeAsc(doctorId).forEach(a -> a.softDelete());
        sessions.forEach(s -> {
            Availability a = new Availability();
            a.doctorId = doctorId;
            a.facilityId = doctor.facilityId();
            a.dayOfWeek = s.dayOfWeek();
            a.startTime = s.startTime();
            a.endTime = s.endTime();
            a.slotMinutes = s.slotMinutes();
            availability.save(a);
        });
        return sessions;
    }

    @Transactional(readOnly = true)
    List<Slot> slotsFor(UUID doctorId, LocalDate date) {
        requireDoctorFacility(doctorId, "appointment.read");
        return slots(doctorId, date);
    }

    private List<Slot> slots(UUID doctorId, LocalDate date) {
        Instant now = Instant.now();
        Set<Instant> taken = appointments.findByDoctorIdAndStartAtBetweenOrderByStartAt(doctorId, startOf(date), startOf(date.plusDays(1))).stream()
                .filter(a -> a.source == Appointment.Source.BOOKED && a.status != Appointment.Status.CANCELLED && a.status != Appointment.Status.NO_SHOW)
                .map(a -> a.startAt).collect(Collectors.toSet());
        List<Slot> out = new ArrayList<>();
        for (Availability a : availability.findByDoctorIdAndDayOfWeek(doctorId, date.getDayOfWeek().getValue())) {
            for (LocalTime t = a.startTime; !t.plusMinutes(a.slotMinutes).isAfter(a.endTime); t = t.plusMinutes(a.slotMinutes)) {
                Instant start = date.atTime(t).atZone(zone).toInstant();
                if (start.isAfter(now)) out.add(new Slot(start, start.plus(Duration.ofMinutes(a.slotMinutes)), !taken.contains(start)));
            }
        }
        out.sort(Comparator.comparing(Slot::startAt));
        return out;
    }

    // ---- appointment lifecycle ---------------------------------------------------------------------

    /**
     * Not one transaction on purpose: the unique index on (doctor, slot) is the final judge between two
     * receptionists booking the same slot, and the loser gets SLOT_UNAVAILABLE with the next free slots.
     */
    AppointmentView book(BookRequest req) {
        FacilityScope.require(doctor(req.doctorId()).facilityId(), "appointment.manage");
        return place(req);
    }

    /** For the clinical module, which authorises the doctor against the visit that asks for the follow-up. */
    public void bookFollowUp(UUID patientId, UUID doctorId, Instant startAt) {
        place(new BookRequest(patientId, doctorId, startAt, Appointment.Type.FOLLOW_UP, "Follow-up"));
    }

    private AppointmentView place(BookRequest req) {
        var doctor = doctor(req.doctorId());
        requirePatient(req.patientId());
        LocalDate day = req.startAt().atZone(zone).toLocalDate();
        Slot slot = slots(req.doctorId(), day).stream().filter(s -> s.startAt().equals(req.startAt())).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "NOT_A_SLOT", "The doctor has no OPD slot at that time"));
        Appointment a = new Appointment();
        a.patientId = req.patientId();
        a.doctorId = req.doctorId();
        a.facilityId = doctor.facilityId();
        a.startAt = slot.startAt();
        a.endAt = slot.endAt();
        a.source = Appointment.Source.BOOKED;
        a.type = req.type();
        a.status = Appointment.Status.BOOKED;
        a.reason = req.reason();
        try {
            appointments.saveAndFlush(a);
        } catch (DataIntegrityViolationException e) {
            List<Slot> free = slots(req.doctorId(), day).stream().filter(Slot::available).limit(3).toList();
            throw new ApiException(HttpStatus.CONFLICT, "SLOT_UNAVAILABLE", "That slot was just booked", Map.of("alternatives", free));
        }
        events.publishEvent(new AppointmentEvents.Booked(a.getId(), a.patientId, a.startAt));
        return views(List.of(a)).getFirst();
    }

    /** Walk-in: appointment starts now, patient is checked in and receives a token straight away. */
    @Transactional
    AppointmentView walkIn(WalkInRequest req) {
        var doctor = doctor(req.doctorId());
        FacilityScope.require(doctor.facilityId(), "appointment.manage");
        requirePatient(req.patientId());
        Appointment a = new Appointment();
        a.patientId = req.patientId();
        a.doctorId = req.doctorId();
        a.facilityId = doctor.facilityId();
        a.startAt = Instant.now();
        a.endAt = a.startAt.plus(WALK_IN_SLOT);
        a.source = Appointment.Source.WALK_IN;
        a.type = req.type();
        a.status = Appointment.Status.CHECKED_IN;
        a.reason = req.reason();
        appointments.save(a);
        issueToken(a);
        events.publishEvent(new AppointmentEvents.CheckedIn(a.getId(), a.patientId, a.doctorId, a.facilityId));
        return views(List.of(a)).getFirst();
    }

    @Transactional
    AppointmentView checkIn(UUID id) {
        Appointment a = manageable(id);
        if (!a.startAt.atZone(zone).toLocalDate().equals(LocalDate.now(zone))) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_TODAY", "Patients can only be checked in on the day of the appointment");
        }
        patients.requireAlive(a.patientId);
        a.moveTo(Appointment.Status.CHECKED_IN);
        issueToken(a);
        events.publishEvent(new AppointmentEvents.CheckedIn(a.getId(), a.patientId, a.doctorId, a.facilityId));
        return views(List.of(a)).getFirst();
    }

    @Transactional
    AppointmentView cancel(UUID id, String reason) {
        Appointment a = manageable(id);
        a.moveTo(Appointment.Status.CANCELLED);
        a.cancelReason = reason.trim();
        tokens.findByAppointmentId(id).filter(t -> t.status == QueueToken.Status.WAITING).ifPresent(t -> t.moveTo(QueueToken.Status.SKIPPED));
        events.publishEvent(new AppointmentEvents.Cancelled(id));
        events.publishEvent(new QueueStream.QueueChanged(a.doctorId));
        return views(List.of(a)).getFirst();
    }

    @Transactional
    AppointmentView noShow(UUID id) {
        Appointment a = manageable(id);
        if (a.startAt.isAfter(Instant.now())) throw new ApiException(HttpStatus.CONFLICT, "TOO_EARLY", "The appointment time has not passed yet");
        a.moveTo(Appointment.Status.NO_SHOW);
        return views(List.of(a)).getFirst();
    }

    @Transactional(readOnly = true)
    List<AppointmentView> list(UUID facilityId, UUID doctorId, LocalDate date) {
        Instant from = startOf(date), to = startOf(date.plusDays(1));
        if (doctorId == null) FacilityScope.require(facilityId, "appointment.read");
        List<Appointment> found = doctorId != null
                ? appointments.findByDoctorIdAndStartAtBetweenOrderByStartAt(doctorId, from, to)
                : appointments.findByFacilityIdAndStartAtBetweenOrderByStartAt(facilityId, from, to);
        return views(found.stream().filter(a -> FacilityScope.allows(a.facilityId, "appointment.read")).toList());
    }

    // ---- queue -------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    List<TokenView> queue(UUID doctorId, LocalDate date) {
        List<QueueToken> list = tokens.findByDoctorIdAndTokenDateOrderByTokenNumber(doctorId, date);
        Map<UUID, Appointment> appts = appointments.findAllById(list.stream().map(t -> t.appointmentId).toList()).stream()
                .collect(Collectors.toMap(Appointment::getId, Function.identity()));
        var people = patients.summaries(appts.values().stream().map(a -> a.patientId).toList());
        return list.stream().filter(t -> FacilityScope.allows(appts.get(t.appointmentId).facilityId, "queue.read"))
                .map(t -> TokenView.of(t, people.get(appts.get(t.appointmentId).patientId))).toList();
    }

    /** Calling a token starts the consultation; serving it completes the visit. */
    @Transactional
    TokenView moveToken(UUID tokenId, QueueToken.Status next) {
        QueueToken t = tokens.findById(tokenId).orElseThrow(() -> ApiException.notFound("Token"));
        Appointment a = appointment(t.appointmentId);
        FacilityScope.require(a.facilityId, "queue.manage");
        t.moveTo(next);
        switch (next) {
            case CALLED -> a.moveTo(Appointment.Status.IN_CONSULTATION);
            case SERVED -> a.moveTo(Appointment.Status.COMPLETED);
            case WAITING, SKIPPED -> { if (a.status == Appointment.Status.IN_CONSULTATION) a.moveTo(Appointment.Status.CHECKED_IN); }
        }
        events.publishEvent(new QueueStream.QueueChanged(a.doctorId));
        return TokenView.of(t, patients.summaries(List.of(a.patientId)).get(a.patientId));
    }

    /** Called by the clinical module when the doctor finishes the visit: completes the appointment and serves the token. */
    @Transactional
    public void completeVisit(UUID appointmentId) {
        Appointment a = appointment(appointmentId);
        QueueToken t = tokens.findByAppointmentId(appointmentId).orElse(null);
        if (t != null && t.status != QueueToken.Status.CALLED && t.status != QueueToken.Status.SERVED) t.moveTo(QueueToken.Status.CALLED);
        if (t != null && t.status == QueueToken.Status.CALLED) t.moveTo(QueueToken.Status.SERVED);
        if (a.status == Appointment.Status.CHECKED_IN) a.moveTo(Appointment.Status.IN_CONSULTATION);
        if (a.status == Appointment.Status.IN_CONSULTATION) a.moveTo(Appointment.Status.COMPLETED);
        events.publishEvent(new QueueStream.QueueChanged(a.doctorId));
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private void issueToken(Appointment a) {
        LocalDate today = LocalDate.now(zone);
        // Atomic per-doctor, per-day counter: concurrent check-ins never get the same number.
        int number = jdbc.sql("""
                insert into sched.token_counter (doctor_id, token_date, last_number) values (?, ?, 1)
                on conflict (doctor_id, token_date) do update set last_number = sched.token_counter.last_number + 1
                returning last_number""").params(a.doctorId, today).query(Integer.class).single();
        QueueToken t = new QueueToken();
        t.appointmentId = a.getId();
        t.doctorId = a.doctorId;
        t.tokenDate = today;
        t.tokenNumber = number;
        tokens.save(t);
        events.publishEvent(new QueueStream.QueueChanged(a.doctorId));
    }

    private List<AppointmentView> views(List<Appointment> list) {
        var people = patients.summaries(list.stream().map(a -> a.patientId).toList());
        var doctors = staff.summaries(list.stream().map(a -> a.doctorId).toList());
        Map<UUID, Integer> tokenNumbers = tokens.findByAppointmentIdIn(list.stream().map(Appointment::getId).toList()).stream()
                .collect(Collectors.toMap(t -> t.appointmentId, t -> t.tokenNumber));
        return list.stream().map(a -> AppointmentView.of(a, people.get(a.patientId), doctors.get(a.doctorId), tokenNumbers.get(a.getId()))).toList();
    }

    private StaffDirectory.StaffSummary doctor(UUID id) {
        return staff.find(id).filter(s -> s.active() && s.staffType().equals("DOCTOR"))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "NOT_A_DOCTOR", "Pick an active doctor"));
    }

    private void requirePatient(UUID id) {
        if (patients.summaries(List.of(id)).isEmpty()) throw ApiException.notFound("Patient");
        patients.requireAlive(id);
    }

    private Appointment appointment(UUID id) {
        return appointments.findById(id).orElseThrow(() -> ApiException.notFound("Appointment"));
    }

    private Appointment manageable(UUID id) {
        Appointment a = appointment(id);
        FacilityScope.require(a.facilityId, "appointment.manage");
        return a;
    }

    private void requireDoctorFacility(UUID doctorId, String permission) {
        var doctor = staff.find(doctorId).orElseThrow(() -> ApiException.notFound("Doctor"));
        FacilityScope.require(doctor.facilityId(), permission);
    }

    private Instant startOf(LocalDate date) {
        return date.atStartOfDay(zone).toInstant();
    }

    LocalDate today() {
        return LocalDate.now(zone);
    }
}
