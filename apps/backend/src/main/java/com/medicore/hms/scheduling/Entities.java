package com.medicore.hms.scheduling;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

@Entity
@Table(schema = "sched", name = "availability")
@SQLRestriction("deleted_at is null")
class Availability extends BaseEntity {
    UUID doctorId;
    UUID facilityId;
    int dayOfWeek;
    LocalTime startTime;
    LocalTime endTime;
    int slotMinutes;
}

@Entity
@Table(schema = "sched", name = "appointment")
@SQLRestriction("deleted_at is null")
class Appointment extends BaseEntity {

    enum Source { BOOKED, WALK_IN }
    enum Type { NEW, FOLLOW_UP, TELECONSULT }

    enum Status {
        BOOKED, CHECKED_IN, IN_CONSULTATION, COMPLETED, CANCELLED, NO_SHOW;

        private static final Map<Status, Set<Status>> NEXT = Map.of(
                BOOKED, EnumSet.of(CHECKED_IN, CANCELLED, NO_SHOW),
                CHECKED_IN, EnumSet.of(IN_CONSULTATION, CANCELLED),
                IN_CONSULTATION, EnumSet.of(COMPLETED, CHECKED_IN),   // back to waiting if the doctor sends the patient for tests
                COMPLETED, EnumSet.noneOf(Status.class),
                CANCELLED, EnumSet.noneOf(Status.class),
                NO_SHOW, EnumSet.noneOf(Status.class));
    }

    UUID patientId;
    UUID doctorId;
    UUID facilityId;
    Instant startAt;
    Instant endAt;
    @Enumerated(EnumType.STRING) Source source;
    @Enumerated(EnumType.STRING) Type type;
    @Enumerated(EnumType.STRING) Status status;
    String reason;
    String cancelReason;

    void moveTo(Status next) {
        if (!Status.NEXT.get(status).contains(next)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION", "Appointment is " + status + " and cannot become " + next);
        }
        status = next;
    }
}

@Entity
@Table(schema = "sched", name = "queue_token")
@SQLRestriction("deleted_at is null")
class QueueToken extends BaseEntity {

    enum Status {
        WAITING, CALLED, SERVED, SKIPPED;

        private static final Map<Status, Set<Status>> NEXT = Map.of(
                WAITING, EnumSet.of(CALLED, SKIPPED),
                CALLED, EnumSet.of(SERVED, SKIPPED, WAITING),
                SKIPPED, EnumSet.of(CALLED),           // patient returned after being skipped
                SERVED, EnumSet.noneOf(Status.class));
    }

    UUID appointmentId;
    UUID doctorId;
    LocalDate tokenDate;
    int tokenNumber;
    @Enumerated(EnumType.STRING) Status status = Status.WAITING;
    Instant calledAt;

    void moveTo(Status next) {
        if (!Status.NEXT.get(status).contains(next)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION", "Token is " + status + " and cannot become " + next);
        }
        status = next;
        if (next == Status.CALLED) calledAt = Instant.now();
    }
}

interface AvailabilityRepository extends JpaRepository<Availability, UUID> {
    List<Availability> findByDoctorIdOrderByDayOfWeekAscStartTimeAsc(UUID doctorId);
    List<Availability> findByDoctorIdAndDayOfWeek(UUID doctorId, int dayOfWeek);
}

interface AppointmentRepository extends JpaRepository<Appointment, UUID> {
    List<Appointment> findByFacilityIdAndStartAtBetweenOrderByStartAt(UUID facilityId, Instant from, Instant to);
    List<Appointment> findByDoctorIdAndStartAtBetweenOrderByStartAt(UUID doctorId, Instant from, Instant to);
}

interface QueueTokenRepository extends JpaRepository<QueueToken, UUID> {
    List<QueueToken> findByDoctorIdAndTokenDateOrderByTokenNumber(UUID doctorId, LocalDate date);
    Optional<QueueToken> findByAppointmentId(UUID appointmentId);
    List<QueueToken> findByAppointmentIdIn(Collection<UUID> appointmentIds);
}
