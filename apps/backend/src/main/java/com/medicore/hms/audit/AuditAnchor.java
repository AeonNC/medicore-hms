package com.medicore.hms.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Writes the newest audit chain position and hash to a file outside the database. Someone who rewrites history in the
 * database, even recomputing every later hash, cannot also change what was written elsewhere: {@link #check()} compares.
 * Keep the file on separate, append-only or regularly copied storage.
 */
@Component
public class AuditAnchor {

    private static final Logger log = LoggerFactory.getLogger(AuditAnchor.class);

    public record Anchor(Instant at, long position, String hash) {}

    public record Check(long checked, long bad) {}

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Optional<Path> file;

    AuditAnchor(JdbcClient jdbc, AuditService audit, @Value("${medicore.audit.anchor-file:}") String file) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.file = file.isBlank() ? Optional.empty() : Optional.of(Path.of(file));
    }

    public boolean configured() {
        return file.isPresent();
    }

    @Scheduled(cron = "${medicore.audit.anchor-cron:0 5 0 * * *}")
    void daily() {
        if (configured()) write();
    }

    /** Seals what is waiting, then appends the head of the chain. */
    public Anchor write() {
        Path target = file.orElseThrow(() -> new IllegalStateException("No anchor file configured"));
        audit.seal();
        var head = jdbc.sql("select chain_pos, hash from audit.audit_log where chain_pos is not null order by chain_pos desc limit 1")
                .query((rs, i) -> new Object[]{rs.getLong(1), HexFormat.of().formatHex(rs.getBytes(2))}).optional();
        if (head.isEmpty()) throw new IllegalStateException("The audit trail is empty");
        Anchor anchor = new Anchor(Instant.now(), (long) head.get()[0], (String) head.get()[1]);
        try {
            if (target.getParent() != null) Files.createDirectories(target.getParent());
            Files.writeString(target, "%s %d %s%n".formatted(anchor.at(), anchor.position(), anchor.hash()),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        log.info("Audit chain anchored at position {}", anchor.position());
        return anchor;
    }

    /** Every written anchor must still match the chain. An unreadable or altered line counts as bad. */
    public Check check() {
        if (file.isEmpty() || !Files.exists(file.get())) return new Check(0, 0);
        List<String> lines;
        try {
            lines = Files.readAllLines(file.get());
        } catch (IOException e) {
            return new Check(0, 1);
        }
        long checked = 0, bad = 0;
        for (String line : lines) {
            if (line.isBlank()) continue;
            checked++;
            String[] part = line.trim().split(" ");
            boolean same = false;
            try {
                same = part.length == 3 && jdbc.sql("select hash from audit.audit_log where chain_pos = ?").param(Long.parseLong(part[1]))
                        .query((rs, i) -> HexFormat.of().formatHex(rs.getBytes(1))).optional().map(part[2]::equals).orElse(false);
            } catch (NumberFormatException ignored) {
                // counted as bad below
            }
            if (!same) bad++;
        }
        return new Check(checked, bad);
    }
}
