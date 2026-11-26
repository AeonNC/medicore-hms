package com.medicore.hms.platform;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

/** Consecutive numbers per series and Indian financial year (April–March), e.g. INV/2026-27/000042. Atomic under concurrency. */
@Component
public class DocumentNumbers {

    private final JdbcClient jdbc;
    private final ZoneId zone;

    DocumentNumbers(JdbcClient jdbc, @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    public String next(String series) {
        LocalDate today = LocalDate.now(zone);
        int start = today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1;
        String fy = "%d-%02d".formatted(start, (start + 1) % 100);
        int n = jdbc.sql("""
                insert into core.number_series (series, fin_year, last_value) values (?, ?, 1)
                on conflict (series, fin_year) do update set last_value = core.number_series.last_value + 1
                returning last_value""").params(series, fy).query(Integer.class).single();
        return "%s/%s/%06d".formatted(series, fy, n);
    }
}
