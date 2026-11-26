package com.medicore.hms.organization;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.BaseEntity;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@Entity
@Table(schema = "org", name = "ward")
@SQLRestriction("deleted_at is null")
class Ward extends BaseEntity {

    enum Type { GENERAL, PRIVATE, SEMI_PRIVATE, ICU, HDU, NICU, EMERGENCY, DAY_CARE }

    UUID facilityId;
    UUID departmentId;
    String code;
    String name;
    @Enumerated(EnumType.STRING) Type type;
}

@Entity
@Table(schema = "org", name = "bed")
@SQLRestriction("deleted_at is null")
class Bed extends BaseEntity {

    /**
     * Housekeeping states set by nurses. OCCUPIED and its release belong to the admission workflow (Phase 4),
     * which changes them inside the same transaction as the bed assignment.
     */
    enum Status {
        AVAILABLE, OCCUPIED, RESERVED, CLEANING, MAINTENANCE;

        static final Map<Status, Set<Status>> MANUAL = Map.of(
                AVAILABLE, EnumSet.of(RESERVED, CLEANING, MAINTENANCE),
                RESERVED, EnumSet.of(AVAILABLE),
                CLEANING, EnumSet.of(AVAILABLE, MAINTENANCE),
                MAINTENANCE, EnumSet.of(AVAILABLE, CLEANING),
                OCCUPIED, EnumSet.noneOf(Status.class));
    }

    UUID wardId;
    String room;
    String code;
    @Enumerated(EnumType.STRING) Status status = Status.AVAILABLE;
}

interface WardRepository extends JpaRepository<Ward, UUID> {
    List<Ward> findByFacilityIdOrderByName(UUID facilityId);
}

interface BedRepository extends JpaRepository<Bed, UUID> {
    List<Bed> findByWardIdInOrderByCode(Collection<UUID> wardIds);
}

@RestController
@RequestMapping("/api/v1/org")
@Tag(name = "Wards and beds")
class WardController {

    record WardRequest(@NotBlank @Pattern(regexp = "[A-Z0-9_-]{2,20}") String code, @NotBlank @Size(max = 120) String name,
                       @NotNull Ward.Type type, UUID departmentId) {}

    record BedRequest(@NotBlank @Pattern(regexp = "[A-Z0-9_-]{1,20}") String code, @Size(max = 20) String room) {}

    record StatusRequest(@NotNull Bed.Status status, @NotNull Long version) {}

    record BedView(UUID id, String code, String room, Bed.Status status, Long version) {
        static BedView of(Bed b) { return new BedView(b.getId(), b.code, b.room, b.status, b.getVersion()); }
    }

    record WardView(UUID id, String code, String name, Ward.Type type, UUID departmentId, List<BedView> beds) {}

    private final WardRepository wards;
    private final BedRepository beds;
    private final FacilityRepository facilities;

    WardController(WardRepository wards, BedRepository beds, FacilityRepository facilities) {
        this.wards = wards;
        this.beds = beds;
        this.facilities = facilities;
    }

    /** Bed board: every ward of the facility with its beds and their current status. */
    @GetMapping("/facilities/{facilityId}/wards")
    @PreAuthorize("hasAuthority('bed.read')")
    List<WardView> board(@PathVariable UUID facilityId) {
        FacilityScope.require(facilityId, "bed.read");
        List<Ward> list = wards.findByFacilityIdOrderByName(facilityId);
        Map<UUID, List<BedView>> byWard = new HashMap<>();
        beds.findByWardIdInOrderByCode(list.stream().map(Ward::getId).toList())
                .forEach(b -> byWard.computeIfAbsent(b.wardId, k -> new ArrayList<>()).add(BedView.of(b)));
        return list.stream().map(w -> new WardView(w.getId(), w.code, w.name, w.type, w.departmentId, byWard.getOrDefault(w.getId(), List.of()))).toList();
    }

    @PostMapping("/facilities/{facilityId}/wards")
    @PreAuthorize("hasAuthority('bed.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    WardView createWard(@PathVariable UUID facilityId, @Valid @RequestBody WardRequest req) {
        FacilityScope.require(facilityId, "bed.manage");
        if (!facilities.existsById(facilityId)) throw ApiException.notFound("Facility");
        Ward w = new Ward();
        w.facilityId = facilityId;
        w.code = req.code();
        w.name = req.name().trim();
        w.type = req.type();
        w.departmentId = req.departmentId();
        wards.save(w);
        return new WardView(w.getId(), w.code, w.name, w.type, w.departmentId, List.of());
    }

    @PostMapping("/wards/{wardId}/beds")
    @PreAuthorize("hasAuthority('bed.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    BedView addBed(@PathVariable UUID wardId, @Valid @RequestBody BedRequest req) {
        requireWard(wardId, "bed.manage");
        Bed b = new Bed();
        b.wardId = wardId;
        b.code = req.code();
        b.room = req.room();
        return BedView.of(beds.save(b));
    }

    @PostMapping("/beds/{bedId}/status")
    @PreAuthorize("hasAuthority('bed.status')")
    @Transactional
    BedView changeStatus(@PathVariable UUID bedId, @Valid @RequestBody StatusRequest req) {
        Bed b = beds.findById(bedId).orElseThrow(() -> ApiException.notFound("Bed"));
        requireWard(b.wardId, "bed.status");
        if (!req.version().equals(b.getVersion())) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Bed status changed meanwhile; reload the board");
        }
        if (!Bed.Status.MANUAL.get(b.status).contains(req.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION", "A bed cannot go from " + b.status + " to " + req.status());
        }
        b.status = req.status();
        return BedView.of(beds.saveAndFlush(b));
    }

    private void requireWard(UUID wardId, String permission) {
        Ward ward = wards.findById(wardId).orElseThrow(() -> ApiException.notFound("Ward"));
        FacilityScope.require(ward.facilityId, permission);
    }
}
