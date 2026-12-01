package com.medicore.hms.portal;

import com.medicore.hms.platform.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;

/** Everything under /api/v1/portal is its own world: its own tokens, and no staff token works there. */
@Configuration
class PortalSecurity {

    private static final String BASE = "/api/v1/portal";

    @Bean
    @Order(1)
    SecurityFilterChain portalChain(HttpSecurity http, PortalTokens tokens) throws Exception {
        var perms = new JwtGrantedAuthoritiesConverter();
        perms.setAuthoritiesClaimName("perms");
        perms.setAuthorityPrefix("");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(perms);
        return http
                .securityMatcher(BASE + "/**")
                .csrf(c -> c.disable()) // bearer tokens only; nothing here uses cookies
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, BASE + "/activate", BASE + "/sign-in", BASE + "/sms-code", BASE + "/sms-sign-in").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(tokens.decoder()).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint(PortalSecurity::unauthorized))
                .exceptionHandling(e -> e.authenticationEntryPoint(PortalSecurity::unauthorized))
                .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives("default-src 'self'; frame-ancestors 'none'")))
                .build();
    }

    private static void unauthorized(HttpServletRequest req, HttpServletResponse res, AuthenticationException e) throws IOException {
        res.setStatus(401);
        res.setContentType("application/problem+json");
        res.getWriter().write("""
                {"title":"Unauthorized","status":401,"code":"UNAUTHENTICATED","detail":"Sign in again","requestId":"%s"}"""
                .formatted(MDC.get(RequestIdFilter.MDC_KEY)));
    }
}
