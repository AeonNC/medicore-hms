package com.medicore.hms;

import com.jayway.jsonpath.JsonPath;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Full application against a throwaway Postgres 18 container (same major version as the local server). */
@SpringBootTest(properties = {"medicore.auth.cookie-secure=false",
        "medicore.pii-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=", // test-only key
        "medicore.integrations.demo-payments=true", "medicore.integrations.payment-secret=test-payment-secret",
        "medicore.portal.sms-sign-in=true"})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
abstract class IntegrationTest {

    static final String PASSWORD = "Correct-Horse-42";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired PasswordEncoder encoder;

    /** Creates a user with the given roles directly in the database and returns its username. */
    String user(String... roles) {
        UUID id = UUID.randomUUID();
        String username = "u" + id.toString().substring(0, 8);
        jdbc.sql("insert into iam.user_account (id, username, display_name, password_hash) values (?, ?, 'Test user', ?)")
                .params(id, username, encoder.encode(PASSWORD)).update();
        for (String role : roles) {
            jdbc.sql("insert into access.user_role (id, user_id, role_id) select ?, ?, id from access.role where code = ?")
                    .params(UUID.randomUUID(), id, role).update();
        }
        return username;
    }

    /** Adds a role grant limited to one facility. */
    void grantAt(String username, UUID facility, String role) {
        jdbc.sql("""
                insert into access.user_role (id, user_id, role_id, facility_id)
                select ?, u.id, r.id, ? from iam.user_account u, access.role r where u.username = ? and r.code = ?""")
                .params(UUID.randomUUID(), facility, username, role).update();
    }

    /** A user whose roles apply only at the given facility. */
    String userAt(UUID facility, String... roles) {
        String username = user();
        for (String role : roles) grantAt(username, facility, role);
        return username;
    }

    ResultActions login(String username, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)));
    }

    String bearer(String username) throws Exception {
        String body = login(username, PASSWORD).andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    ResultActions call(org.springframework.http.HttpMethod method, String path, String bearer, String json) throws Exception {
        var req = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(method, path).header("Authorization", bearer);
        return mvc.perform(json == null ? req : req.contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions call(org.springframework.http.HttpMethod method, String path, String bearer) throws Exception {
        return call(method, path, bearer, null);
    }

    static String read(ResultActions result, String jsonPath) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), jsonPath).toString();
    }

    static String patientJson(UUID facility, String name, String phone, String extra) {
        return """
                {"givenName":"%s","familyName":"Test","sex":"FEMALE","ageYears":40,"phone":"%s","facilityId":"%s",
                 "noticeVersion":"v1","emergencyContacts":[],"insurance":[]%s}"""
                .formatted(name, phone, facility, extra != null && extra.contains("\"identifiers\"") ? "," + extra
                        : ",\"identifiers\":[]" + (extra == null ? "" : "," + extra));
    }

    /** Unique 10-digit mobile number. nanoTime alone is too short to slice soon after a reboot. */
    static String phone() {
        return "9%09d".formatted(Math.floorMod(System.nanoTime(), 1_000_000_000L));
    }

    UUID facility() {
        UUID hospital = UUID.randomUUID(), facility = UUID.randomUUID();
        jdbc.sql("insert into org.hospital (id, code, name) values (?, ?, 'Test hospital')").params(hospital, hospital.toString()).update();
        jdbc.sql("insert into org.facility (id, hospital_id, code, name) values (?, ?, 'MAIN', 'Main campus')").params(facility, hospital).update();
        return facility;
    }
}
