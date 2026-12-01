package com.medicore.hms.scheduling;

import java.util.UUID;

/** Published inside the scheduling transaction; listeners (clinical, billing) run in the same transaction. */
public final class AppointmentEvents {

    private AppointmentEvents() {}

    public record CheckedIn(UUID appointmentId, UUID patientId, UUID doctorId, UUID facilityId) {}

    public record Cancelled(UUID appointmentId) {}

    public record Booked(UUID appointmentId, UUID patientId, java.time.Instant startAt) {}
}
