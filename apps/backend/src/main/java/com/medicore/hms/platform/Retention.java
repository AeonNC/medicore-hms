package com.medicore.hms.platform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps personal data no longer than it is useful. The periods are defaults for the data protection officer to confirm
 * and change. Clinical records are not touched here.
 */
@Component
public class Retention {

    private static final Logger log = LoggerFactory.getLogger(Retention.class);

    public record Removed(int websiteRequests, int portalCodes, int messages) {}

    private final JdbcClient jdbc;
    private final int handledDays, waitingDays, codeDays, messageDays;

    Retention(JdbcClient jdbc, @Value("${medicore.retention.website-handled-days:180}") int handledDays,
              @Value("${medicore.retention.website-waiting-days:365}") int waitingDays,
              @Value("${medicore.retention.portal-code-days:30}") int codeDays,
              @Value("${medicore.retention.message-days:365}") int messageDays) {
        this.jdbc = jdbc;
        this.handledDays = handledDays;
        this.waitingDays = waitingDays;
        this.codeDays = codeDays;
        this.messageDays = messageDays;
    }

    @Scheduled(cron = "${medicore.retention.cron:0 30 2 * * *}")
    void daily() {
        Removed removed = purge();
        log.info("Retention removed {} website requests, {} portal codes, {} messages", removed.websiteRequests(), removed.portalCodes(), removed.messages());
    }

    @Transactional
    public Removed purge() {
        int requests = jdbc.sql("""
                delete from website.appointment_request
                where (status <> 'NEW' and consented_at < now() - make_interval(days => ?))
                   or (status = 'NEW' and consented_at < now() - make_interval(days => ?))""").params(handledDays, waitingDays).update();
        int codes = jdbc.sql("""
                delete from portal.code where greatest(coalesce(used_at, expires_at), expires_at) < now() - make_interval(days => ?)""")
                .param(codeDays).update();
        int messages = jdbc.sql("delete from integration.message where created_at < now() - make_interval(days => ?)").param(messageDays).update();
        return new Removed(requests, codes, messages);
    }
}
