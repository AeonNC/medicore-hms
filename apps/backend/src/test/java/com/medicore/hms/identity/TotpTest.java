package com.medicore.hms.identity;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class TotpTest {

    private static final String SECRET = Totp.base32("12345678901234567890".getBytes(StandardCharsets.US_ASCII));

    @Test
    void matchesTheRfc6238Sha1Vectors() { // last six digits of the RFC's eight-digit values
        assertThat(Totp.code(SECRET, 59 / 30)).isEqualTo("287082");
        assertThat(Totp.code(SECRET, 1111111109L / 30)).isEqualTo("081804");
        assertThat(Totp.code(SECRET, 1234567890L / 30)).isEqualTo("005924");
        assertThat(Totp.code(SECRET, 20000000000L / 30)).isEqualTo("353130");
    }

    @Test
    void encodesBase32() {
        assertThat(SECRET).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    }

    @Test
    void acceptsOneStepOfDriftAndNeverAnEarlierOrUsedStep() {
        assertThat(Totp.match(SECRET, Totp.code(SECRET, 100), 101, null)).isEqualTo(100L);
        assertThat(Totp.match(SECRET, Totp.code(SECRET, 102), 101, null)).isEqualTo(102L);
        assertThat(Totp.match(SECRET, Totp.code(SECRET, 99), 101, null)).isNull();
        assertThat(Totp.match(SECRET, Totp.code(SECRET, 101), 101, 101L)).isNull();
        assertThat(Totp.match(SECRET, "abc", 101, null)).isNull();
    }
}
