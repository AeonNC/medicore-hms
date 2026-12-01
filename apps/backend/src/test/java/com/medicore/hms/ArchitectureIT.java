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
    private static final Set<String> PUBLIC = Set.of("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout",
            "/api/v1/public/appointment-requests", "/api/v1/public/events",
            "/api/v1/public/payment-webhook",
            "/api/v1/portal/activate", "/api/v1/portal/sign-in", "/api/v1/portal/sms-code", "/api/v1/portal/sms-sign-in");

    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;

    @Test
    void modulesRespectTheirBoundaries() {
        ApplicationModules.of(BackendApplication.class).verify();
    }

    /**
     * The OpenAPI document names schemas by simple class name, so two records called the same with different fields
     * silently overwrite each other in the spec (and in the generated web types). Same name is allowed only for same shape.
     */
    @Test
    void recordsSharingANameHaveTheSameShape() throws Exception {
        var scanner = new org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter((reader, factory) -> true);
        java.util.Map<String, java.util.Set<String>> shapes = new java.util.TreeMap<>();
        for (var bean : scanner.findCandidateComponents("com.medicore.hms")) {
            Class<?> type = Class.forName(bean.getBeanClassName());
            if (!type.isRecord() || type.isLocalClass()) continue;
            String shape = java.util.Arrays.stream(type.getRecordComponents())
                    .map(c -> c.getName() + ":" + c.getType().getSimpleName()).toList().toString();
            shapes.computeIfAbsent(type.getSimpleName(), k -> new java.util.TreeSet<>()).add(shape);
        }
        assertThat(shapes.entrySet().stream().filter(e -> e.getValue().size() > 1).map(java.util.Map.Entry::getKey).toList())
                .as("record names reused with different fields").isEmpty();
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
