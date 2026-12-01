package com.medicore.hms.ambulance;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ambulances and their trips: requested, assigned, en route, arrived, then completed or cancelled. */
@RestController
@RequestMapping("/api/v1/ambulance")
@Tag(name = "Ambulance")
class AmbulanceController {

    record VehicleRequest(@NotNull UUID facilityId, @NotBlank @Size(max = 20) String registration,
                          @NotNull @Pattern(regexp = "BASIC|ADVANCED|TRANSPORT") String type) {}

    record VehicleStateRequest(boolean active) {}

    record VehicleView(UUID id, String registration, String type, boolean active, boolean busy) {}

    record TripRequest(@NotNull UUID facilityId, @NotBlank @Size(max = 120) String callerName,
                       @NotBlank @Pattern(regexp = "[0-9+ -]{6,20}") String callerPhone, @NotBlank @Size(max = 300) String pickup,
                       @NotBlank @Size(max = 200) String destination, @NotNull @Pattern(regexp = "EMERGENCY|ROUTINE") String priority,
                       @Size(max = 300) String note) {}

    record TripAssignRequest(@NotNull UUID vehicleId, @NotBlank @Size(max = 120) String driverName) {}

    record TripStatusRequest(@NotNull @Pattern(regexp = "EN_ROUTE|ARRIVED|COMPLETED") String status) {}

    record TripCancelRequest(@NotBlank @Size(max = 300) String reason) {}

    record TripView(UUID id, String number, String callerName, String callerPhone, String pickup, String destination, String priority,
                    String note, String status, String registration, String driverName, Instant requestedAt, String cancelReason) {}

    private record Trip(UUID facilityId, String status) {}

    /** Which state each step must come from, and the column that records when. */
    private static final Map<String, String[]> STEPS = Map.of(
            "EN_ROUTE", new String[]{"ASSIGNED", "en_route_at"},
            "ARRIVED", new String[]{"EN_ROUTE", "arrived_at"},
            "COMPLETED", new String[]{"ARRIVED", "closed_at"});

    private static final String TRIP = """
            select t.id, t.number, t.caller_name, t.caller_phone_enc, t.pickup_enc, t.destination, t.priority, t.note, t.status,
                   v.registration, t.driver_name, t.requested_at, t.cancel_reason
            from ambulance.trip t left join ambulance.vehicle v on v.id = t.vehicle_id\s""";

    private final JdbcClient jdbc;
    private final FieldCrypto crypto;
    private final DocumentNumbers numbers;
    private final AuditSink audit;

    AmbulanceController(JdbcClient jdbc, FieldCrypto crypto, DocumentNumbers numbers, AuditSink audit) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.numbers = numbers;
        this.audit = audit;
    }

    @GetMapping("/vehicles")
    @PreAuthorize("hasAuthority('amb.manage')")
    List<VehicleView> vehicles(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "amb.manage");
        return jdbc.sql("""
                select v.id, v.registration, v.type, v.active,
                       exists (select 1 from ambulance.trip t where t.vehicle_id = v.id and t.status in ('ASSIGNED', 'EN_ROUTE', 'ARRIVED'))
                from ambulance.vehicle v where v.facility_id = ? order by v.registration""").param(facilityId)
                .query((rs, i) -> new VehicleView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                        rs.getBoolean(5))).list();
    }

    @PostMapping("/vehicles")
    @PreAuthorize("hasAuthority('amb.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    VehicleView addVehicle(@Valid @RequestBody VehicleRequest req) {
        FacilityScope.require(req.facilityId(), "amb.manage");
        UUID id = Uuid7.next();
        String registration = req.registration().trim().toUpperCase();
        jdbc.sql("insert into ambulance.vehicle (id, facility_id, registration, type) values (?, ?, ?, ?)")
                .params(id, req.facilityId(), registration, req.type()).update();
        audit.record("AMBULANCE_ADDED", "Vehicle", id);
        return new VehicleView(id, registration, req.type(), true, false);
    }

    @PutMapping("/vehicles/{id}/active")
    @PreAuthorize("hasAuthority('amb.manage')")
    @Transactional
    VehicleView vehicleState(@PathVariable UUID id, @RequestBody VehicleStateRequest req) {
        UUID facility = jdbc.sql("select facility_id from ambulance.vehicle where id = ?").param(id).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Vehicle"));
        FacilityScope.require(facility, "amb.manage");
        jdbc.sql("update ambulance.vehicle set active = ? where id = ?").params(req.active(), id).update();
        audit.record("AMBULANCE_CHANGED", "Vehicle", id);
        return vehicles(facility).stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow();
    }

    /** Open requests first, then the most recent others. */
    @GetMapping("/trips")
    @PreAuthorize("hasAuthority('amb.manage')")
    List<TripView> trips(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "amb.manage");
        return jdbc.sql(TRIP + """
                        where t.facility_id = ?
                        order by t.status in ('COMPLETED', 'CANCELLED'), t.priority, t.requested_at desc limit 100""")
                .param(facilityId).query((rs, i) -> view(rs)).list();
    }

    @PostMapping("/trips")
    @PreAuthorize("hasAuthority('amb.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    TripView request(@Valid @RequestBody TripRequest req) {
        FacilityScope.require(req.facilityId(), "amb.manage");
        UUID id = Uuid7.next();
        jdbc.sql("""
                insert into ambulance.trip (id, number, facility_id, caller_name, caller_phone_enc, pickup_enc, destination, priority,
                                            note, requested_by_name)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, numbers.next("AMB"), req.facilityId(), req.callerName().trim(), crypto.encrypt(req.callerPhone().trim()),
                        crypto.encrypt(req.pickup().trim()), req.destination().trim(), req.priority(), req.note(), CurrentUser.name())
                .update();
        audit.record("AMBULANCE_REQUESTED", "Trip", id);
        return find(id);
    }

    @PostMapping("/trips/{id}/assign")
    @PreAuthorize("hasAuthority('amb.manage')")
    @Transactional
    TripView assign(@PathVariable UUID id, @Valid @RequestBody TripAssignRequest req) {
        Trip trip = open(id);
        if (!trip.status().equals("REQUESTED")) throw invalid();
        boolean usable = jdbc.sql("select exists (select 1 from ambulance.vehicle where id = ? and facility_id = ? and active)")
                .params(req.vehicleId(), trip.facilityId()).query(Boolean.class).single();
        if (!usable) throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_FACILITY", "Choose a vehicle in use at this facility");
        try {
            jdbc.sql("update ambulance.trip set status = 'ASSIGNED', vehicle_id = ?, driver_name = ?, assigned_at = now() where id = ?")
                    .params(req.vehicleId(), req.driverName().trim(), id).update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "VEHICLE_BUSY", "That vehicle is on another trip");
        }
        audit.record("AMBULANCE_ASSIGNED", "Trip", id);
        return find(id);
    }

    @PostMapping("/trips/{id}/status")
    @PreAuthorize("hasAuthority('amb.manage')")
    @Transactional
    TripView advance(@PathVariable UUID id, @Valid @RequestBody TripStatusRequest req) {
        Trip trip = open(id);
        String[] step = STEPS.get(req.status());
        if (!trip.status().equals(step[0])) throw invalid();
        // The column name comes from the fixed table above, never from the request.
        jdbc.sql("update ambulance.trip set status = ?, " + step[1] + " = ? where id = ?")
                .params(req.status(), Timestamp.from(Instant.now()), id).update();
        audit.record("AMBULANCE_" + req.status(), "Trip", id);
        return find(id);
    }

    @PostMapping("/trips/{id}/cancel")
    @PreAuthorize("hasAuthority('amb.manage')")
    @Transactional
    TripView cancel(@PathVariable UUID id, @Valid @RequestBody TripCancelRequest req) {
        Trip trip = open(id);
        if (trip.status().equals("COMPLETED") || trip.status().equals("CANCELLED")) throw invalid();
        jdbc.sql("update ambulance.trip set status = 'CANCELLED', cancel_reason = ?, closed_at = now() where id = ?")
                .params(req.reason().trim(), id).update();
        audit.record("AMBULANCE_CANCELLED", "Trip", id);
        return find(id);
    }

    private Trip open(UUID id) {
        Trip trip = jdbc.sql("select facility_id, status from ambulance.trip where id = ? for update").param(id)
                .query((rs, i) -> new Trip(rs.getObject(1, UUID.class), rs.getString(2))).optional()
                .orElseThrow(() -> ApiException.notFound("Trip"));
        FacilityScope.require(trip.facilityId(), "amb.manage");
        return trip;
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "The trip is not at that stage; reload the list");
    }

    private TripView find(UUID id) {
        return jdbc.sql(TRIP + "where t.id = ?").param(id).query((rs, i) -> view(rs)).single();
    }

    private TripView view(ResultSet rs) throws SQLException {
        return new TripView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), crypto.decrypt(rs.getString(4)),
                crypto.decrypt(rs.getString(5)), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getTimestamp(12).toInstant(), rs.getString(13));
    }
}
