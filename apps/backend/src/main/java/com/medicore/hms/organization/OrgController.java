package com.medicore.hms.organization;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.platform.ApiException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

interface FacilityRepository extends JpaRepository<Facility, UUID> {}

interface DepartmentRepository extends JpaRepository<Department, UUID> {
    List<Department> findByFacilityIdOrderByName(UUID facilityId);
}

@RestController
@RequestMapping("/api/v1/org")
@Tag(name = "Organization")
class OrgController {

    record FacilityView(UUID id, UUID hospitalId, String code, String name, String timezone) {}

    record DepartmentView(UUID id, UUID facilityId, String code, String name, Department.Type type, Long version) {
        static DepartmentView of(Department d) {
            return new DepartmentView(d.getId(), d.getFacilityId(), d.getCode(), d.getName(), d.getType(), d.getVersion());
        }
    }

    record CreateDepartment(@NotBlank @Pattern(regexp = "[A-Z0-9_]{2,20}") String code,
                            @NotBlank @Size(max = 120) String name,
                            @NotNull Department.Type type) {}

    private final FacilityRepository facilities;
    private final DepartmentRepository departments;

    OrgController(FacilityRepository facilities, DepartmentRepository departments) {
        this.facilities = facilities;
        this.departments = departments;
    }

    @GetMapping("/facilities")
    @PreAuthorize("hasAuthority('org.read')")
    List<FacilityView> facilities() {
        return facilities.findAll(Sort.by("name")).stream()
                .filter(f -> FacilityScope.allows(f.getId(), "org.read"))
                .map(f -> new FacilityView(f.getId(), f.getHospitalId(), f.getCode(), f.getName(), f.getTimezone()))
                .toList();
    }

    @GetMapping("/facilities/{facilityId}/departments")
    @PreAuthorize("hasAuthority('org.read')")
    List<DepartmentView> departments(@PathVariable UUID facilityId) {
        FacilityScope.require(facilityId, "org.read");
        return departments.findByFacilityIdOrderByName(facilityId).stream().map(DepartmentView::of).toList();
    }

    @PostMapping("/facilities/{facilityId}/departments")
    @PreAuthorize("hasAuthority('org.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    DepartmentView createDepartment(@PathVariable UUID facilityId, @Valid @RequestBody CreateDepartment req) {
        FacilityScope.require(facilityId, "org.manage");
        if (!facilities.existsById(facilityId)) throw ApiException.notFound("Facility");
        return DepartmentView.of(departments.save(new Department(facilityId, req.code(), req.name(), req.type())));
    }

    @DeleteMapping("/departments/{id}")
    @PreAuthorize("hasAuthority('org.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void deleteDepartment(@PathVariable UUID id) {
        Department department = departments.findById(id).orElseThrow(() -> ApiException.notFound("Department"));
        FacilityScope.require(department.getFacilityId(), "org.manage");
        department.softDelete();
    }
}
