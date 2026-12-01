package com.medicore.hms.clinical;

import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.scheduling.SchedulingService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

/** Booking the follow-up straight from the visit that asked for it, without giving doctors the whole appointment desk. */
@RestController
@RequestMapping("/api/v1/encounters")
@Tag(name = "Follow-up")
class FollowUpController {

    record FollowUpBooking(@NotNull Instant startAt) {}

    private final EncounterRepository encounters;
    private final PatientService patients;
    private final SchedulingService scheduling;

    FollowUpController(EncounterRepository encounters, PatientService patients, SchedulingService scheduling) {
        this.encounters = encounters;
        this.patients = patients;
        this.scheduling = scheduling;
    }

    // Deliberately not one transaction: the booking's unique index decides who gets a contested slot.
    @PostMapping("/{id}/follow-up")
    @PreAuthorize("hasAuthority('note.write')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void book(@PathVariable UUID id, @Valid @RequestBody FollowUpBooking req) {
        Encounter e = encounters.findById(id).orElseThrow(() -> ApiException.notFound("Visit"));
        FacilityScope.require(e.facilityId, "note.write");
        patients.assertAccess(e.patientId, "FOLLOW_UP_BOOK");
        if (e.status != Encounter.Status.FINISHED || !e.type.equals("OPD")) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "Finish the outpatient visit first");
        }
        scheduling.bookFollowUp(e.patientId, e.doctorId, req.startAt());
    }
}
