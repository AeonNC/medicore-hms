package com.medicore.hms.access;

import com.medicore.hms.platform.FacilityScope;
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

    /** @param limits permission → facility ids, only for permissions that are not held hospital-wide */
    public record Grants(List<String> roles, List<String> permissions, Map<String, List<String>> limits) {
        public boolean allows(String permission, UUID facilityId) {
            if (!permissions.contains(permission)) return false;
            List<String> facilities = limits.get(permission);
            return facilities == null || facilityId != null && facilities.contains(facilityId.toString());
        }
    }

    /**
     * Permissions that control access itself, or salaries. Only holders may hand them out; clinical roles can be granted by
     * HR/admins.
     */
    static final Set<String> PRIVILEGED = Set.of("user.manage", "role.assign", "audit.read", "patient.read.restricted",
            "payroll.manage", "payroll.finalise");

    public static boolean isPrivileged(Grants grants) {
        return grants.permissions().stream().anyMatch(PRIVILEGED::contains);
    }

    @Transactional(readOnly = true)
    public boolean isPrivileged(UUID userId) {
        return isPrivileged(grantsFor(userId));
    }

    /**
     * May the caller reset this user's sign-in details? Taking over an account is as powerful as changing its roles, so
     * the caller must hold the user's privileged permissions and manage users wherever the user has a role.
     */
    @Transactional(readOnly = true)
    public void requireMayAdminister(UUID userId) {
        requireNotMorePrivileged(grantsFor(userId));
        List<UserRole> grants = userRoles.findByUserId(userId);
        if (grants.isEmpty()) FacilityScope.require(null, "user.manage");
        grants.forEach(g -> FacilityScope.require(g.getFacilityId(), "user.manage"));
    }

    private static void requireNotMorePrivileged(Grants target) {
        if (target.permissions().stream().anyMatch(p -> PRIVILEGED.contains(p) && !coversAll(target, p))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "TARGET_PRIVILEGED", "This user holds permissions you do not have");
        }
    }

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
        Map<UUID, Role> byId = new HashMap<>();
        assigned.forEach(r -> byId.put(r.getId(), r));
        Set<String> everywhere = new HashSet<>();
        Map<String, Set<String>> somewhere = new TreeMap<>();
        for (UserRole grant : userRoles.findByUserId(userId)) {
            Role role = byId.get(grant.getRoleId());
            if (role == null) continue;
            for (String permission : role.getPermissions()) {
                if (grant.getFacilityId() == null) everywhere.add(permission);
                else somewhere.computeIfAbsent(permission, k -> new TreeSet<>()).add(grant.getFacilityId().toString());
            }
        }
        somewhere.keySet().removeAll(everywhere);
        Map<String, List<String>> limits = new TreeMap<>();
        somewhere.forEach((permission, facilities) -> limits.put(permission, List.copyOf(facilities)));
        return new Grants(
                assigned.stream().map(Role::getCode).sorted().toList(),
                assigned.stream().flatMap(r -> r.getPermissions().stream()).distinct().sorted().toList(),
                limits);
    }

    /**
     * Replaces the user's roles. Privileged permissions can only be granted by someone who holds them (no escalation),
     * and both the removed and the new grants must be within the facilities where the caller may assign roles.
     */
    @Transactional
    public void assignRoles(UUID userId, Set<String> roleCodes, UUID facilityId) {
        List<Role> found = roles.findByCodeIn(roleCodes);
        if (found.size() != roleCodes.size()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_ROLE", "One or more roles do not exist");
        }
        if (CurrentUser.id().map(userId::equals).orElse(false)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SELF_ASSIGNMENT", "You cannot change your own roles; ask another administrator");
        }
        // Revoking counts too: nobody may change the roles of a user who holds privileged permissions they lack.
        Grants current = grantsFor(userId);
        List<UserRole> existing = userRoles.findByUserId(userId);
        requireNotMorePrivileged(current);
        FacilityScope.require(facilityId, "role.assign");
        existing.forEach(g -> FacilityScope.require(g.getFacilityId(), "role.assign"));
        List<String> previous = current.roles();
        if (found.stream().flatMap(r -> r.getPermissions().stream()).anyMatch(p -> PRIVILEGED.contains(p) && !FacilityScope.allows(facilityId, p))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "PRIVILEGE_ESCALATION", "You cannot grant permissions you do not hold");
        }
        userRoles.deleteAll(existing);
        userRoles.flush(); // deletes must reach the database before re-inserting the same role
        found.forEach(r -> userRoles.save(new UserRole(userId, r.getId(), facilityId)));
        audit.record(null, "ROLES_ASSIGNED", "UserAccount", userId, "SUCCESS",
                Map.of("roles", new TreeSet<>(roleCodes), "previousRoles", previous, "facilityId", String.valueOf(facilityId)));
    }

    /** True if the caller holds the permission everywhere the other user holds it. */
    private static boolean coversAll(Grants other, String permission) {
        List<String> facilities = other.limits().get(permission);
        return facilities == null ? FacilityScope.allows(null, permission)
                : facilities.stream().allMatch(f -> FacilityScope.allows(UUID.fromString(f), permission));
    }

    @Transactional(readOnly = true)
    List<Role> allRoles() {
        return roles.findAll(Sort.by("code"));
    }
}
