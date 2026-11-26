package com.medicore.hms.platform;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class CurrentUser {

    private CurrentUser() {}

    public static Optional<UUID> id() {
        return SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken t
                ? Optional.of(UUID.fromString(t.getName()))
                : Optional.empty();
    }

    /** Display name from the token, stored as a signature snapshot on clinical records. */
    public static String name() {
        return SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken t
                ? String.valueOf(t.getToken().getClaimAsString("name"))
                : "system";
    }

    public static Set<String> permissions() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? Set.of()
                : auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }
}
