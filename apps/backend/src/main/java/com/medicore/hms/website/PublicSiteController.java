package com.medicore.hms.website;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.FieldCrypto;
import com.medicore.hms.platform.Uuid7;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * The only endpoints a stranger can write to. Nothing here reads anything back or touches a patient record, every value
 * is bounded, and each address and the whole endpoint are rate limited.
 */
@RestController
@RequestMapping("/api/v1/public")
@Tag(name = "Public website")
class PublicSiteController {

    /** @param website left empty by people; robots fill every field */
    record EnquiryRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Pattern(regexp = "[0-9+ ()-]{6,20}") String phone,
                          @Size(max = 60) String service, LocalDate preferredDate, @Size(max = 500) String message,
                          @AssertTrue boolean consent, @NotBlank @Size(max = 20) String noticeVersion, @Size(max = 200) String website) {}

    record SiteEventRequest(@NotNull @Pattern(regexp = "PAGE_VIEW|CTA_CLICK|REQUEST_SENT") String event,
                            @NotNull @Pattern(regexp = "/|/services/|/contact/|/thank-you/|/privacy/|/terms/") String page) {}

    private final JdbcClient jdbc;
    private final FieldCrypto crypto;
    private final ZoneId zone;
    private final RateLimit requestsPerAddress = new RateLimit(4, Duration.ofMinutes(10));
    private final RateLimit requestsInAll = new RateLimit(200, Duration.ofHours(1));
    private final RateLimit eventsPerAddress = new RateLimit(60, Duration.ofMinutes(1));

    PublicSiteController(JdbcClient jdbc, FieldCrypto crypto, @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.zone = ZoneId.of(zone);
    }

    /** Answers the same whether or not anything was stored, so a robot learns nothing. */
    @PostMapping("/appointment-requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void request(@Valid @RequestBody EnquiryRequest req, HttpServletRequest http) {
        if (req.website() != null && !req.website().isBlank()) return;
        String phone = FieldCrypto.digits(req.phone());
        if (phone.length() < 10 || phone.length() > 15) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PHONE", "Give a phone number with 10 to 15 digits");
        }
        if (req.preferredDate() != null && req.preferredDate().isBefore(LocalDate.now(zone))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PAST_DATE", "Choose today or a later date");
        }
        requestsPerAddress.take(http.getRemoteAddr());
        requestsInAll.take("all");
        jdbc.sql("""
                insert into website.appointment_request (id, name, phone_enc, service, preferred_date, message_enc, notice_version)
                values (?, ?, ?, ?, ?, ?, ?)""")
                .params(Uuid7.next(), req.name().trim(), crypto.encrypt(phone), blankToNull(req.service()), req.preferredDate(),
                        blankToNull(req.message()) == null ? null : crypto.encrypt(req.message().trim()), req.noticeVersion()).update();
    }

    /** Sent by the website only after the visitor agrees. */
    @PostMapping("/events")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void event(@Valid @RequestBody SiteEventRequest req, HttpServletRequest http) {
        eventsPerAddress.take(http.getRemoteAddr());
        jdbc.sql("""
                insert into website.daily_count (day, page, event, total) values (?, ?, ?, 1)
                on conflict (day, page, event) do update set total = website.daily_count.total + 1""")
                .params(LocalDate.now(zone), req.page(), req.event()).update();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * A sliding window held in memory: it resets on restart and counts per application instance. The address comes from
     * the trusted proxy's forwarding header (server.forward-headers-strategy).
     */
    private static final class RateLimit {

        private final int most;
        private final Duration window;
        private final Map<String, Deque<Instant>> seen = new HashMap<>();

        RateLimit(int most, Duration window) {
            this.most = most;
            this.window = window;
        }

        synchronized void take(String key) {
            Instant now = Instant.now(), from = now.minus(window);
            // Bounds memory when many addresses call once.
            if (seen.size() > 10_000) seen.values().removeIf(times -> times.getLast().isBefore(from));
            Deque<Instant> times = seen.computeIfAbsent(key, k -> new ArrayDeque<>());
            while (!times.isEmpty() && times.getFirst().isBefore(from)) times.removeFirst();
            if (times.size() >= most) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", "Too many requests. Please call us instead");
            }
            times.add(now);
        }
    }
}
