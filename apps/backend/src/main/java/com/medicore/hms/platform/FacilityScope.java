package com.medicore.hms.platform;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Where the signed-in user may use a permission. {@code @PreAuthorize} answers "may they at all"; every
 * facility-bound resource must also be checked here against the facility it belongs to.
 */
public final class FacilityScope {

    /** Token claim: permission → facility ids, listed only for permissions that are not held hospital-wide. */
    public static final String CLAIM = "facilityLimits";

    private FacilityScope() {}

    /** True if any of the permissions covers the facility. A null facility means hospital-wide and needs a hospital-wide grant. */
    public static boolean allows(UUID facilityId, String... anyOf) {
        var held = CurrentUser.permissions();
        Map<String, Object> limits = SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken t
                ? t.getToken().getClaimAsMap(CLAIM) : null;
        for (String permission : anyOf) {
            if (!held.contains(permission)) continue;
            if (limits == null || !(limits.get(permission) instanceof List<?> facilities)) return true;
            if (facilityId != null && facilities.contains(facilityId.toString())) return true;
        }
        return false;
    }

    /** Same answer and audit trail (403, ACCESS_DENIED) as a missing permission. */
    public static void require(UUID facilityId, String... anyOf) {
        if (!allows(facilityId, anyOf)) throw new AccessDeniedException("Not permitted at this facility");
    }
}
