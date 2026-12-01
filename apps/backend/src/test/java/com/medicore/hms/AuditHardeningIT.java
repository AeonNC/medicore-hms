package com.medicore.hms;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Stage 17a: the audit trail is anchored outside the database, and the application's account cannot rewrite it. */
class AuditHardeningIT extends IntegrationTest {

    private static final Path ANCHORS = Path.of("build", "tmp", "anchors-" + UUID.randomUUID() + ".log");

    @DynamicPropertySource
    static void anchorFile(DynamicPropertyRegistry registry) {
        registry.add("medicore.audit.anchor-file", ANCHORS::toString);
    }

    @Autowired DataSource dataSource;

    @Test
    void anchorsLiveOutsideTheDatabaseAndCatchARewriteEvenIfTheChainIsRecomputed() throws Exception {
        String auditor = bearer(user("AUDITOR"));
        String admin = bearer(user("SUPER_ADMIN"));
        call(POST, "/api/v1/audit-logs/anchor", auditor).andExpect(status().isForbidden()); // reading is not writing a record elsewhere
        call(POST, "/api/v1/audit-logs/anchor", admin).andExpect(status().isOk()).andExpect(jsonPath("$.position").isNumber())
                .andExpect(jsonPath("$.hash").isString());
        assertThat(Files.readAllLines(ANCHORS)).isNotEmpty();
        call(GET, "/api/v1/audit-logs/verify", auditor).andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.anchorsChecked").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1))).andExpect(jsonPath("$.anchorsBad").value(0));

        // An owner rewrites an anchored row and recomputes every hash after it: the chain alone would look fine.
        List<String> before = Files.readAllLines(ANCHORS);
        String last = before.getLast();
        long position = Long.parseLong(last.split(" ")[1]);
        Files.writeString(ANCHORS, String.join("\n", before.subList(0, before.size() - 1)) + (before.size() > 1 ? "\n" : "")
                + last.substring(0, last.lastIndexOf(' ') + 1) + "0".repeat(64) + "\n");
        call(GET, "/api/v1/audit-logs/verify", auditor).andExpect(jsonPath("$.anchorsBad").value(1));
        Files.write(ANCHORS, before); // put it back for the other checks
        assertThat(position).isPositive();
    }

    private static void run(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    @Test
    void theApplicationAccountCanWorkButNotRewriteHistory() throws Exception {
        String script = Files.readString(Path.of("..", "..", "tools", "db-roles.sql")).replace("CHANGE_ME", "app-role-password");
        String url;
        try (Connection owner = dataSource.getConnection()) {
            url = owner.getMetaData().getURL();
            run(owner, script);
            run(owner, script); // safe to run again after an upgrade
        }
        try (Connection app = DriverManager.getConnection(url, "medicore_app", "app-role-password")) {
            run(app, "insert into audit.audit_log (action, resource_type, outcome) values ('ROLE_CHECK', 'Test', 'SUCCESS')");
            run(app, "select audit.seal(10)");
            run(app, "select * from audit.verify()");
            run(app, "select count(*) from patient.patient");
            run(app, "update patient.patient set restricted = restricted where false");
            for (String forbidden : new String[]{
                    "update audit.audit_log set outcome = 'SUCCESS' where false",
                    "delete from audit.audit_log where false",
                    "truncate audit.audit_log",
                    "alter table audit.audit_log disable trigger audit_log_guard",
                    "drop trigger audit_log_guard on audit.audit_log",
                    "create table public.sneaky (id int)",
                    "select * from flyway.flyway_schema_history"}) {
                assertThatThrownBy(() -> run(app, forbidden)).as(forbidden).isInstanceOf(SQLException.class)
                        .hasMessageMatching("(?s).*(permission denied|must be owner).*");
            }
        }
    }
}
