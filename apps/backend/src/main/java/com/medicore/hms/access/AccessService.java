package com.medicore.hms.access;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.CurrentUser;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class AccessService {

    public record Grants(List<String> roles, List<String> permissions) {}

    /** Permissions that control access itself. Only holders may hand them out; clinical roles can be granted by HR/admins. */
    static final Set<String> PRIVILEGED = Set.of("user.manage", "role.assign", "audit.read", "patient.read.restricted");

    private final RoleRepository roles;
    private final UserRoleRepository userRoles;
    private final AuditSink audit;

    AccessService(RoleRepository roles, UserRoleRepository userRoles, AuditSink audit) {
        this.roles = roles;
        this.userRoles = userRoles;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Grants grantsFor(UUID userId) {
        List<Role> assigned = roles.findAssignedTo(userId);
        return new Grants(
                assigned.stream().map(Role::getCode).sorted().toList(),
                assigned.stream().flatMap(r -> r.getPermissions().stream()).distinct().sorted().toList());
    }

    /** Replaces the user's roles. Privileged permissions can only be granted by someone who holds them (no escalation). */
    @Transactional
    public void assignRoles(UUID userId, Set<String> roleCodes, UUID facilityId) {
        List<Role> found = roles.findByCodeIn(roleCodes);
        if (found.size() != roleCodes.size()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_ROLE", "One or more roles do not exist");
        }
        if (CurrentUser.id().map(userId::equals).orElse(false)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SELF_ASSIGNMENT", "You cannot change your own roles; ask another administrator");
        }
        Set<String> mine = CurrentUser.permissions();
        // Revoking counts too: nobody may change the roles of a user who holds privileged permissions they lack.
        if (grantsFor(userId).permissions().stream().anyMatch(p -> PRIVILEGED.contains(p) && !mine.contains(p))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "TARGET_PRIVILEGED", "This user holds permissions you do not have");
        }
        List<String> previous = grantsFor(userId).roles();
        if (found.stream().flatMap(r -> r.getPermissions().stream()).anyMatch(p -> PRIVILEGED.contains(p) && !mine.contains(p))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "PRIVILEGE_ESCALATION", "You cannot grant permissions you do not hold");
        }
        userRoles.deleteAll(userRoles.findByUserId(userId));
        userRoles.flush(); // deletes must reach the database before re-inserting the same role
        found.forEach(r -> userRoles.save(new UserRole(userId, r.getId(), facilityId)));
        audit.record(null, "ROLES_ASSIGNED", "UserAccount", userId, "SUCCESS",
                Map.of("roles", new TreeSet<>(roleCodes), "previousRoles", previous, "facilityId", String.valueOf(facilityId)));
    }

    @Transactional(readOnly = true)
    List<Role> allRoles() {
        return roles.findAll(Sort.by("code"));
    }
}
