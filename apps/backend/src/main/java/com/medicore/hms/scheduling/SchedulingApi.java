package com.medicore.hms.scheduling;

import com.medicore.hms.patient.PatientService.PatientSummary;
import com.medicore.hms.workforce.StaffDirectory.StaffSummary;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/** Request/response shapes and endpoints for OPD scheduling and queues. */
final class SchedulingApi {

    private SchedulingApi() {}

    record AvailabilityInput(@Min(1) @Max(7) int dayOfWeek, @NotNull LocalTime startTime, @NotNull LocalTime endTime,
                             @Min(5) @Max(120) int slotMinutes) {}

    record Slot(Instant startAt, Instant endAt, boolean available) {}

    record BookRequest(@NotNull UUID patientId, @NotNull UUID doctorId, @NotNull Instant startAt,
                       @NotNull Appointment.Type type, @Size(max = 200) String reason) {}

    record WalkInRequest(@NotNull UUID patientId, @NotNull UUID doctorId, @NotNull Appointment.Type type, @Size(max = 200) String reason) {}

    record CancelRequest(@NotBlank @Size(max = 200) String reason) {}

    record AppointmentView(UUID id, PatientSummary patient, UUID doctorId, String doctorName, Instant startAt, Instant endAt,
                           Appointment.Source source, Appointment.Type type, Appointment.Status status, String reason,
                           String cancelReason, Integer tokenNumber, Long version) {
        static AppointmentView of(Appointment a, PatientSummary p, StaffSummary d, Integer token) {
            return new AppointmentView(a.getId(), p, a.doctorId, d == null ? null : d.fullName(), a.startAt, a.endAt, a.source,
                    a.type, a.status, a.reason, a.cancelReason, token, a.getVersion());
        }
    }

    record TokenView(UUID id, UUID appointmentId, int tokenNumber, QueueToken.Status status, Instant calledAt, PatientSummary patient) {
        static TokenView of(QueueToken t, PatientSummary p) {
            return new TokenView(t.getId(), t.appointmentId, t.tokenNumber, t.status, t.calledAt, p);
        }
    }
}

@RestController
@RequestMapping("/api/v1")
@Tag(name = "OPD scheduling")
class SchedulingController {

    private final SchedulingService scheduling;

    SchedulingController(SchedulingService scheduling) {
        this.scheduling = scheduling;
    }

    @GetMapping("/doctors/{doctorId}/availability")
    @PreAuthorize("hasAuthority('appointment.read')")
    List<SchedulingApi.AvailabilityInput> timetable(@PathVariable UUID doctorId) {
        return scheduling.timetable(doctorId);
    }

    @PutMapping("/doctors/{doctorId}/availability")
    @PreAuthorize("hasAuthority('availability.manage')")
    List<SchedulingApi.AvailabilityInput> setTimetable(@PathVariable UUID doctorId,
                                                       @Valid @RequestBody @Size(max = 21) List<SchedulingApi.AvailabilityInput> sessions) {
        return scheduling.replaceTimetable(doctorId, sessions);
    }

    @GetMapping("/doctors/{doctorId}/slots")
    @PreAuthorize("hasAuthority('appointment.read')")
    List<SchedulingApi.Slot> slots(@PathVariable UUID doctorId, @RequestParam LocalDate date) {
        return scheduling.slotsFor(doctorId, date);
    }

    @GetMapping("/appointments")
    @PreAuthorize("hasAuthority('appointment.read')")
    List<SchedulingApi.AppointmentView> list(@RequestParam(required = false) UUID facilityId, @RequestParam(required = false) UUID doctorId,
                                             @RequestParam(required = false) LocalDate date) {
        if (facilityId == null && doctorId == null) {
            throw new com.medicore.hms.platform.ApiException(HttpStatus.BAD_REQUEST, "FILTER_REQUIRED", "Give facilityId or doctorId");
        }
        return scheduling.list(facilityId, doctorId, date != null ? date : scheduling.today());
    }

    @PostMapping("/appointments")
    @PreAuthorize("hasAuthority('appointment.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    SchedulingApi.AppointmentView book(@Valid @RequestBody SchedulingApi.BookRequest req) {
        return scheduling.book(req);
    }

    @PostMapping("/appointments/walk-in")
    @PreAuthorize("hasAuthority('appointment.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    SchedulingApi.AppointmentView walkIn(@Valid @RequestBody SchedulingApi.WalkInRequest req) {
        return scheduling.walkIn(req);
    }

    @PostMapping("/appointments/{id}/check-in")
    @PreAuthorize("hasAuthority('appointment.manage')")
    SchedulingApi.AppointmentView checkIn(@PathVariable UUID id) {
        return scheduling.checkIn(id);
    }

    @PostMapping("/appointments/{id}/cancel")
    @PreAuthorize("hasAuthority('appointment.manage')")
    SchedulingApi.AppointmentView cancel(@PathVariable UUID id, @Valid @RequestBody SchedulingApi.CancelRequest req) {
        return scheduling.cancel(id, req.reason());
    }

    @PostMapping("/appointments/{id}/no-show")
    @PreAuthorize("hasAuthority('appointment.manage')")
    SchedulingApi.AppointmentView noShow(@PathVariable UUID id) {
        return scheduling.noShow(id);
    }

    @GetMapping("/doctors/{doctorId}/queue")
    @PreAuthorize("hasAuthority('queue.read')")
    List<SchedulingApi.TokenView> queue(@PathVariable UUID doctorId, @RequestParam(required = false) LocalDate date) {
        return scheduling.queue(doctorId, date != null ? date : scheduling.today());
    }

    @PostMapping("/queue/{tokenId}/{action}")
    @PreAuthorize("hasAuthority('queue.manage')")
    SchedulingApi.TokenView moveToken(@PathVariable UUID tokenId, @PathVariable String action) {
        QueueToken.Status next = switch (action) {
            case "call" -> QueueToken.Status.CALLED;
            case "serve" -> QueueToken.Status.SERVED;
            case "skip" -> QueueToken.Status.SKIPPED;
            case "requeue" -> QueueToken.Status.WAITING;
            default -> throw com.medicore.hms.platform.ApiException.notFound("Queue action");
        };
        return scheduling.moveToken(tokenId, next);
    }
}
