package com.medicore.hms.portal;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.jwk.source.ImmutableSecret;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Patients' sign-in tokens. They use a different kind of signature and a different key from staff tokens (derived from the
 * server's private key), so neither kind is accepted where the other belongs.
 */
@Component
class PortalTokens {

    static final String ISSUER = "medicore-portal";
    static final Duration LIFETIME = Duration.ofMinutes(30);

    private final SecretKey key;
    private final JwtEncoder encoder;

    PortalTokens(KeyPair serverKeys) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(serverKeys.getPrivate().getEncoded(), "HmacSHA256"));
        this.key = new SecretKeySpec(mac.doFinal("medicore-portal-v1".getBytes()), "HmacSHA256");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    String issue(UUID patientId, String name) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(ISSUER).subject(patientId.toString()).issuedAt(now)
                .expiresAt(now.plus(LIFETIME)).claim("name", name).claim("perms", List.of("portal.patient")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    JwtDecoder decoder() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder;
    }
}
