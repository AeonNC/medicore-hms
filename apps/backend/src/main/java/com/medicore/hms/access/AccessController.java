package com.medicore.hms.access;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Access control")
class AccessController {

    record RoleView(String code, String name, String description, Set<String> permissions) {}

    record AssignRoles(@NotEmpty Set<String> roles, UUID facilityId) {}

    private final AccessService access;

    AccessController(AccessService access) {
        this.access = access;
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('role.read')")
    List<RoleView> roles() {
        return access.allRoles().stream()
                .map(r -> new RoleView(r.getCode(), r.getName(), r.getDescription(), new TreeSet<>(r.getPermissions())))
                .toList();
    }

    @PutMapping("/users/{userId}/roles")
    @PreAuthorize("hasAuthority('role.assign')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void assign(@PathVariable UUID userId, @Valid @RequestBody AssignRoles req) {
        access.assignRoles(userId, req.roles(), req.facilityId());
    }
}
