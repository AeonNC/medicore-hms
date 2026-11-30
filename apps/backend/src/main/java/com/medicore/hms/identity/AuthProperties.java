package com.medicore.hms.identity;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("medicore.auth")
record AuthProperties(String issuer, Duration accessTtl, Duration refreshTtl, String privateKey,
                      boolean cookieSecure, int maxFailedLogins, Duration lockout,
                      boolean requireTwoFactorForPrivileged) {}
