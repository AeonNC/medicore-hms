package com.medicore.hms.diet;

import com.medicore.hms.inpatient.AdmissionDirectory;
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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Diet orders for inpatients and the meals delivered to each ward today. */
@RestController
@RequestMapping("/api/v1/diet")
@Tag(name = "Diet")
class DietController {

    record DietOrderRequest(@NotNull UUID admissionId,
                            @NotNull @Pattern(regexp = "NORMAL|SOFT|LIQUID|DIABETIC|LOW_SALT|RENAL|NIL_BY_MOUTH|OTHER") String dietType,
                            @Size(max = 300) String instructions) {}

    record MealRequest(@NotNull @Pattern(regexp = "BREAKFAST|LUNCH|DINNER") String meal) {}

    /** @param withheld a restricted record: instructions and allergies are left out */
    record DietRow(UUID admissionId, PatientService.PatientSummary patient, String wardName, String bedCode, UUID orderId,
                   String dietType, String instructions, List<String> foodAllergies, List<String> delivered, boolean withheld) {}

    private record Order(UUID id, String dietType, String instructions) {}

    private final JdbcClient jdbc;
    private final AdmissionDirectory admissions;
    private final BedDirectory beds;
    private final PatientService patients;
    private final AuditSink audit;
    private final ZoneId zone;

    DietController(JdbcClient jdbc, AdmissionDirectory admissions, BedDirectory beds, PatientService patients, AuditSink audit,
                   @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.admissions = admissions;
        this.beds = beds;
        this.patients = patients;
        this.audit = audit;
        this.zone = ZoneId.of(zone);
    }

    @GetMapping("/ward-list")
    @PreAuthorize("hasAnyAuthority('diet.order', 'diet.serve')")
    @Transactional(readOnly = true)
    List<DietRow> wardList(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "diet.order", "diet.serve");
        var stays = admissions.current(facilityId);
        var people = patients.summaries(stays.stream().map(AdmissionDirectory.Stay::patientId).toList());
        var hidden = patients.hiddenFromCurrentUser(people.keySet());
        return stays.stream().map(s -> row(s, people.get(s.patientId()), hidden.contains(s.patientId())))
                .sorted(Comparator.comparing(DietRow::wardName).thenComparing(DietRow::bedCode)).toList();
    }

    @PostMapping("/orders")
    @PreAuthorize("hasAuthority('diet.order')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    DietRow order(@Valid @RequestBody DietOrderRequest req) {
        var stay = admitted(req.admissionId(), "diet.order");
        patients.assertAccess(stay.patientId(), "DIET_ORDER");
        jdbc.sql("update diet.diet_order set ended_at = now() where admission_id = ? and ended_at is null").param(req.admissionId()).update();
        jdbc.sql("insert into diet.diet_order (id, admission_id, diet_type, instructions, ordered_by_name) values (?, ?, ?, ?, ?)")
                .params(Uuid7.next(), req.admissionId(), req.dietType(),
                        req.instructions() == null || req.instructions().isBlank() ? null : req.instructions().trim(), CurrentUser.name())
                .update();
        audit.recordPatient("DIET_ORDERED", stay.patientId(), "SUCCESS", null);
        return single(stay);
    }

    @PostMapping("/orders/{id}/meals")
    @PreAuthorize("hasAuthority('diet.serve')")
    @Transactional
    DietRow deliver(@PathVariable UUID id, @Valid @RequestBody MealRequest req) {
        var order = jdbc.sql("select admission_id, diet_type, ended_at is not null from diet.diet_order where id = ? for update").param(id)
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3)}).optional()
                .orElseThrow(() -> ApiException.notFound("Diet order"));
        var stay = admitted((UUID) order[0], "diet.serve");
        if ((boolean) order[2]) throw new ApiException(HttpStatus.CONFLICT, "ORDER_ENDED", "The diet was changed; reload the list");
        if (order[1].equals("NIL_BY_MOUTH")) {
            throw new ApiException(HttpStatus.CONFLICT, "NIL_BY_MOUTH", "This patient must not be given food");
        }
        int added = jdbc.sql("""
                insert into diet.delivery (admission_id, day, meal, order_id, delivered_by_name) values (?, ?, ?, ?, ?)
                on conflict do nothing""")
                .params(stay.admissionId(), LocalDate.now(zone), req.meal(), id, CurrentUser.name()).update();
        if (added == 0) throw new ApiException(HttpStatus.CONFLICT, "ALREADY_DELIVERED", "This meal is already recorded as delivered");
        return single(stay);
    }

    private AdmissionDirectory.Stay admitted(UUID admissionId, String permission) {
        var stay = admissions.stay(admissionId).orElseThrow(() -> ApiException.notFound("Admission"));
        FacilityScope.require(stay.facilityId(), permission);
        if (!stay.admitted()) throw new ApiException(HttpStatus.CONFLICT, "NOT_ADMITTED", "This stay has ended");
        return stay;
    }

    private DietRow single(AdmissionDirectory.Stay stay) {
        return row(stay, patients.summaries(List.of(stay.patientId())).get(stay.patientId()),
                patients.hiddenFromCurrentUser(List.of(stay.patientId())).contains(stay.patientId()));
    }

    private DietRow row(AdmissionDirectory.Stay stay, PatientService.PatientSummary patient, boolean withheld) {
        var place = beds.place(stay.bedId());
        var order = jdbc.sql("select id, diet_type, instructions from diet.diet_order where admission_id = ? and ended_at is null")
                .param(stay.admissionId())
                .query((rs, i) -> new Order(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).optional();
        List<String> delivered = jdbc.sql("""
                select meal from diet.delivery where admission_id = ? and day = ?
                order by array_position(array['BREAKFAST', 'LUNCH', 'DINNER'], meal)""")
                .params(stay.admissionId(), LocalDate.now(zone)).query(String.class).list();
        return new DietRow(stay.admissionId(), patient, place.wardName(), place.bedCode(), order.map(Order::id).orElse(null),
                order.map(Order::dietType).orElse(null), withheld ? null : order.map(Order::instructions).orElse(null),
                withheld ? List.of() : patients.activeFoodAllergies(stay.patientId()), delivered, withheld);
    }
}
