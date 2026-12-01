package com.medicore.hms.bloodbank;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** Donors, donations and screening. A donation's units stay in quarantine until every screening test is entered. */
@RestController
@RequestMapping("/api/v1/blood-bank")
@Tag(name = "Blood donors")
class DonorController {

    record DonorRequest(@NotNull UUID facilityId, @NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "MALE|FEMALE|OTHER") String sex,
                        @NotNull @Past LocalDate dateOfBirth, @Pattern(regexp = "[6-9]\\d{9}") String phone,
                        Boolean confirmNotDuplicate) {}

    record DonationRequest(@Min(100) @Max(600) int volumeMl, @NotEmpty @Size(max = 4) Set<Blood.Component> components) {}

    record ScreeningRequest(@NotNull Boolean hivReactive, @NotNull Boolean hbsagReactive, @NotNull Boolean hcvReactive,
                            @NotNull Boolean syphilisReactive, @NotNull Boolean malariaReactive, @NotNull Blood.Abo abo, @NotNull Blood.Rh rh) {}

    record DonorView(UUID id, String donorNumber, String name, String sex, LocalDate dateOfBirth, String group, boolean deferred,
                     Instant lastDonatedAt) {}

    record DonationUnitView(UUID id, String unitNumber, Blood.Component component, Instant expiresAt) {}

    record DonationView(UUID id, String donationNumber, String donorName, Instant collectedAt, String status, List<DonationUnitView> units) {}

    private final JdbcClient jdbc;
    private final FieldCrypto crypto;
    private final DocumentNumbers numbers;
    private final AuditSink audit;

    DonorController(JdbcClient jdbc, FieldCrypto crypto, DocumentNumbers numbers, AuditSink audit) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.numbers = numbers;
        this.audit = audit;
    }

    @GetMapping("/donors")
    @PreAuthorize("hasAuthority('bb.donor')")
    List<DonorView> donors(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "bb.donor");
        return findDonors("d.facility_id = ?", facilityId);
    }

    @PostMapping("/donors")
    @PreAuthorize("hasAuthority('bb.donor')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    DonorView register(@Valid @RequestBody DonorRequest req) {
        FacilityScope.require(req.facilityId(), "bb.donor");
        int age = Period.between(req.dateOfBirth(), LocalDate.now()).getYears();
        if (age < 18 || age > 65) throw new ApiException(HttpStatus.BAD_REQUEST, "DONOR_AGE", "Donors must be 18 to 65 years old");
        // Same name and birth date, in any facility. A permanently deferred donor must not come back under a new number.
        List<Boolean> alike = jdbc.sql("select deferred from bloodbank.donor where lower(name) = lower(?) and date_of_birth = ?")
                .params(req.name().trim(), req.dateOfBirth()).query(Boolean.class).list();
        if (alike.contains(true)) {
            throw new ApiException(HttpStatus.CONFLICT, "DONOR_DEFERRED", "A donor with this name and birth date is permanently deferred");
        }
        if (!alike.isEmpty() && !Boolean.TRUE.equals(req.confirmNotDuplicate())) {
            throw new ApiException(HttpStatus.CONFLICT, "POSSIBLE_DUPLICATE_DONOR", "A donor with this name and birth date is already registered");
        }
        UUID id = Uuid7.next();
        jdbc.sql("insert into bloodbank.donor (id, donor_number, facility_id, name, sex, date_of_birth, phone_enc) values (?, ?, ?, ?, ?, ?, ?)")
                .params(id, numbers.next("BD"), req.facilityId(), req.name().trim(), req.sex(), req.dateOfBirth(), crypto.encrypt(req.phone()))
                .update();
        audit.record(null, "DONOR_REGISTERED", "Donor", id, "SUCCESS", null);
        return findDonors("d.id = ?", id).getFirst();
    }

    @PostMapping("/donors/{id}/donations")
    @PreAuthorize("hasAuthority('bb.donor')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    DonationView donate(@PathVariable UUID id, @Valid @RequestBody DonationRequest req) {
        var donor = jdbc.sql("select facility_id, sex, deferred from bloodbank.donor where id = ? for update").param(id)
                .query((rs, i) -> new Object[]{rs.getObject("facility_id", UUID.class), rs.getString("sex"), rs.getBoolean("deferred")})
                .optional().orElseThrow(() -> ApiException.notFound("Donor"));
        UUID facility = (UUID) donor[0];
        FacilityScope.require(facility, "bb.donor");
        int gap = donor[1].equals("MALE") ? 90 : 120;
        boolean tooSoon = jdbc.sql("select count(*) from bloodbank.donation where donor_id = ? and collected_at > ?")
                .params(id, Timestamp.from(Instant.now().minus(Duration.ofDays(gap)))).query(Long.class).single() > 0;
        if ((boolean) donor[2] || tooSoon) {
            throw new ApiException(HttpStatus.CONFLICT, "DONOR_DEFERRED",
                    (boolean) donor[2] ? "This donor is permanently deferred" : "At least " + gap + " days are needed between donations");
        }
        UUID donation = Uuid7.next();
        jdbc.sql("insert into bloodbank.donation (id, donation_number, donor_id, volume_ml, status, collected_by_name) values (?, ?, ?, ?, 'AWAITING_SCREENING', ?)")
                .params(donation, numbers.next("DN"), id, req.volumeMl(), CurrentUser.name()).update();
        for (Blood.Component component : req.components()) {
            jdbc.sql("insert into bloodbank.unit (id, unit_number, donation_id, facility_id, component, expires_at, status) values (?, ?, ?, ?, ?, ?, 'QUARANTINE')")
                    .params(Uuid7.next(), numbers.next("BU"), donation, facility, component.name(),
                            Timestamp.from(Instant.now().plus(component.shelfLife))).update();
        }
        audit.record(null, "BLOOD_DONATION", "Donation", donation, "SUCCESS", null);
        return findDonations("n.id = ?", donation).getFirst();
    }

    /** Donations still waiting for screening. */
    @GetMapping("/donations")
    @PreAuthorize("hasAuthority('bb.screen')")
    List<DonationView> awaitingScreening(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "bb.screen");
        return findDonations("d.facility_id = ? and n.status = 'AWAITING_SCREENING'", facilityId);
    }

    @PostMapping("/donations/{id}/screening")
    @PreAuthorize("hasAuthority('bb.screen')")
    @Transactional
    DonationView screen(@PathVariable UUID id, @Valid @RequestBody ScreeningRequest req) {
        var row = jdbc.sql("""
                select d.facility_id, d.id as donor_id, d.abo, d.rh, n.status from bloodbank.donation n
                join bloodbank.donor d on d.id = n.donor_id where n.id = ? for update""").param(id)
                .query((rs, i) -> new Object[]{rs.getObject("facility_id", UUID.class), rs.getObject("donor_id", UUID.class),
                        rs.getString("abo"), rs.getString("rh"), rs.getString("status")})
                .optional().orElseThrow(() -> ApiException.notFound("Donation"));
        FacilityScope.require((UUID) row[0], "bb.screen");
        if (!row[4].equals("AWAITING_SCREENING")) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "This donation is already screened");
        if (row[2] != null && (!row[2].equals(req.abo().name()) || !row[3].equals(req.rh().name()))) {
            throw new ApiException(HttpStatus.CONFLICT, "GROUP_MISMATCH", "This donor was grouped differently before. Recheck the sample.");
        }
        boolean reactive = req.hivReactive() || req.hbsagReactive() || req.hcvReactive() || req.syphilisReactive() || req.malariaReactive();
        jdbc.sql("""
                update bloodbank.donation set status = ?, hiv_reactive = ?, hbsag_reactive = ?, hcv_reactive = ?, syphilis_reactive = ?,
                    malaria_reactive = ?, screened_by_name = ?, screened_at = now() where id = ?""")
                .params(reactive ? "REJECTED" : "CLEARED", req.hivReactive(), req.hbsagReactive(), req.hcvReactive(), req.syphilisReactive(),
                        req.malariaReactive(), CurrentUser.name(), id).update();
        jdbc.sql("update bloodbank.donor set abo = ?, rh = ?, deferred = deferred or ? where id = ?")
                .params(req.abo().name(), req.rh().name(), reactive, row[1]).update();
        jdbc.sql("update bloodbank.unit set abo = ?, rh = ?, status = ?, discard_reason = ? where donation_id = ? and status = 'QUARANTINE'")
                .params(req.abo().name(), req.rh().name(), reactive ? "DISCARDED" : "AVAILABLE", reactive ? "Reactive screening" : null, id)
                .update();
        audit.record(null, "BLOOD_SCREENING", "Donation", id, "SUCCESS", null); // never the results themselves
        return findDonations("n.id = ?", id).getFirst();
    }

    private List<DonorView> findDonors(String where, UUID value) {
        return jdbc.sql("""
                select d.*, (select max(collected_at) from bloodbank.donation n where n.donor_id = d.id) as last
                from bloodbank.donor d where %s order by d.name limit 500""".formatted(where)).param(value)
                .query((rs, i) -> new DonorView(rs.getObject("id", UUID.class), rs.getString("donor_number"), rs.getString("name"),
                        rs.getString("sex"), rs.getObject("date_of_birth", LocalDate.class), Blood.label(rs.getString("abo"), rs.getString("rh")),
                        rs.getBoolean("deferred"), rs.getTimestamp("last") == null ? null : rs.getTimestamp("last").toInstant()))
                .list();
    }

    private List<DonationView> findDonations(String where, UUID value) {
        return jdbc.sql("""
                select n.id, n.donation_number, d.name, n.collected_at, n.status from bloodbank.donation n
                join bloodbank.donor d on d.id = n.donor_id where %s order by n.collected_at""".formatted(where)).param(value)
                .query((rs, i) -> new Object[]{rs.getObject("id", UUID.class), rs.getString("donation_number"), rs.getString("name"),
                        rs.getTimestamp("collected_at").toInstant(), rs.getString("status")})
                .list().stream()
                .map(n -> new DonationView((UUID) n[0], (String) n[1], (String) n[2], (Instant) n[3], (String) n[4], unitsOf((UUID) n[0])))
                .toList();
    }

    private List<DonationUnitView> unitsOf(UUID donation) {
        return jdbc.sql("select id, unit_number, component, expires_at from bloodbank.unit where donation_id = ? order by unit_number")
                .param(donation).query((rs, i) -> new DonationUnitView(rs.getObject("id", UUID.class), rs.getString("unit_number"),
                        Blood.Component.valueOf(rs.getString("component")), rs.getTimestamp("expires_at").toInstant())).list();
    }
}
