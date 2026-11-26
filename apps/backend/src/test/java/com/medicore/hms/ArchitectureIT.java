package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ArchitectureIT extends IntegrationTest {

    /** Endpoints reachable without a token; everything else under /api must declare its permission. */
    private static final Set<String> PUBLIC = Set.of("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout");

    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;

    @Test
    void modulesRespectTheirBoundaries() {
        ApplicationModules.of(BackendApplication.class).verify();
    }

    @Test
    void everyApiEndpointDeclaresAnAuthorizationRule() {
        var unguarded = mappings.getHandlerMethods().entrySet().stream()
                .filter(e -> e.getKey().getPatternValues().stream().anyMatch(p -> p.startsWith("/api/")))
                .filter(e -> e.getKey().getPatternValues().stream().noneMatch(PUBLIC::contains))
                .filter(e -> !e.getValue().hasMethodAnnotation(PreAuthorize.class))
                .map(e -> e.getKey().toString())
                .toList();
        assertThat(unguarded).as("endpoints without @PreAuthorize").isEmpty();
    }
}
