package com.medicore.hms.platform;

import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * A sliding window held in memory: it resets on restart and counts per application instance. Addresses come from the
 * trusted proxy's forwarding header (server.forward-headers-strategy).
 */
public final class RateLimit {

    private final int most;
    private final Duration window;
    private final Map<String, Deque<Instant>> seen = new HashMap<>();

    public RateLimit(int most, Duration window) {
        this.most = most;
        this.window = window;
    }

    /** Counts a call, or refuses it with 429 when the key has made too many. */
    public synchronized void take(String key) {
        Instant now = Instant.now(), from = now.minus(window);
        // Bounds memory when many addresses call once.
        if (seen.size() > 10_000) seen.values().removeIf(times -> times.getLast().isBefore(from));
        Deque<Instant> times = seen.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!times.isEmpty() && times.getFirst().isBefore(from)) times.removeFirst();
        if (times.size() >= most) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", "Too many requests. Please try again later");
        }
        times.add(now);
    }
}
