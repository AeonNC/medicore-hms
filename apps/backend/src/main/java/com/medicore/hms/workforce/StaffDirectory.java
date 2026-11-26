package com.medicore.hms.workforce;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.BaseEntity;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@Entity
@Table(schema = "hr", name = "staff")
@SQLRestriction("deleted_at is null")
class Staff extends BaseEntity {

    enum Type { DOCTOR, NURSE, TECHNICIAN, PHARMACIST, ADMINISTRATIVE, SUPPORT }

    UUID userId;
    String employeeCode;
    String fullName;
    @Enumerated(EnumType.STRING) Type staffType;
    UUID facilityId;
    UUID departmentId;
    String specialization;
    String qualification;
    String registrationNumber;
    boolean active = true;
}

interface StaffRepository extends JpaRepository<Staff, UUID> {
    boolean existsByEmployeeCode(String code);

    Optional<Staff> findByUserId(UUID userId);
}

/** Public lookup for other modules (scheduling shows doctor names, checks a staff member is a doctor). */
@Service
public class StaffDirectory {

    public record StaffSummary(UUID id, String fullName, String staffType, UUID facilityId, UUID departmentId, String specialization, boolean active) {}

    private final StaffRepository staff;

    StaffDirectory(StaffRepository staff) {
        this.staff = staff;
    }

    @Transactional(readOnly = true)
    public Optional<StaffSummary> forUser(UUID userId) {
        return staff.findByUserId(userId).map(StaffDirectory::summary);
    }

    @Transactional(readOnly = true)
    public Optional<StaffSummary> find(UUID id) {
        return staff.findById(id).map(StaffDirectory::summary);
    }

    @Transactional(readOnly = true)
    public Map<UUID, StaffSummary> summaries(Collection<UUID> ids) {
        Map<UUID, StaffSummary> out = new HashMap<>();
        staff.findAllById(ids).forEach(s -> out.put(s.getId(), summary(s)));
        return out;
    }

    static StaffSummary summary(Staff s) {
        return new StaffSummary(s.getId(), s.fullName, s.staffType.name(), s.facilityId, s.departmentId, s.specialization, s.active);
    }
}

@RestController
@RequestMapping("/api/v1/staff")
@Tag(name = "Staff")
class StaffController {

    record StaffRequest(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,20}") String employeeCode,
                        @NotBlank @Size(max = 120) String fullName,
                        @NotNull Staff.Type staffType,
                        @NotNull UUID facilityId,
                        UUID departmentId,
                        UUID userId,
                        @Size(max = 120) String specialization,
                        @Size(max = 120) String qualification,
                        @Size(max = 40) String registrationNumber,
                        boolean active,
                        Long version) {}

    record StaffView(UUID id, String employeeCode, String fullName, Staff.Type staffType, UUID facilityId, UUID departmentId,
                     UUID userId, String specialization, String qualification, String registrationNumber, boolean active, Long version) {
        static StaffView of(Staff s) {
            return new StaffView(s.getId(), s.employeeCode, s.fullName, s.staffType, s.facilityId, s.departmentId, s.userId,
                    s.specialization, s.qualification, s.registrationNumber, s.active, s.getVersion());
        }
    }

    private final StaffRepository staff;

    StaffController(StaffRepository staff) {
        this.staff = staff;
    }

    /** The staff profile linked to the signed-in user (e.g. a doctor opening their own queue). */
    @GetMapping("/me")
    @PreAuthorize("hasAuthority('staff.read')")
    StaffView me() {
        UUID user = com.medicore.hms.platform.CurrentUser.id().orElseThrow();
        return staff.findByUserId(user).map(StaffView::of).orElseThrow(() -> ApiException.notFound("Staff profile for this user"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('staff.read')")
    List<StaffView> list(@RequestParam(required = false) Staff.Type type, @RequestParam(required = false) UUID departmentId) {
        return staff.findAll(Sort.by("fullName")).stream()
                .filter(s -> FacilityScope.allows(s.facilityId, "staff.read"))
                .filter(s -> type == null || s.staffType == type)
                .filter(s -> departmentId == null || departmentId.equals(s.departmentId))
                .map(StaffView::of).toList();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('staff.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    StaffView create(@Valid @RequestBody StaffRequest req) {
        FacilityScope.require(req.facilityId(), "staff.manage");
        if (staff.existsByEmployeeCode(req.employeeCode())) {
            throw new ApiException(HttpStatus.CONFLICT, "EMPLOYEE_CODE_TAKEN", "Employee code already exists");
        }
        Staff s = new Staff();
        s.employeeCode = req.employeeCode();
        apply(s, req);
        return StaffView.of(staff.save(s));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('staff.manage')")
    @Transactional
    StaffView update(@PathVariable UUID id, @Valid @RequestBody StaffRequest req) {
        Staff s = staff.findById(id).orElseThrow(() -> ApiException.notFound("Staff member"));
        FacilityScope.require(s.facilityId, "staff.manage");
        FacilityScope.require(req.facilityId(), "staff.manage");
        if (!Objects.equals(req.version(), s.getVersion())) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "The record was changed by someone else; reload and retry");
        }
        apply(s, req);
        return StaffView.of(staff.saveAndFlush(s));
    }

    private static void apply(Staff s, StaffRequest req) {
        s.fullName = req.fullName().trim();
        s.staffType = req.staffType();
        s.facilityId = req.facilityId();
        s.departmentId = req.departmentId();
        s.userId = req.userId();
        s.specialization = req.specialization();
        s.qualification = req.qualification();
        s.registrationNumber = req.registrationNumber();
        s.active = req.active();
    }
}
