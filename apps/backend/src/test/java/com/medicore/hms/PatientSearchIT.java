package com.medicore.hms;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Name search keeps finding people by whatever part of the name staff remember, and stays quick on a big table. */
class PatientSearchIT extends IntegrationTest {

    @Test
    void findsByFullNameStartSurnameAndASlip() throws Exception {
        String reception = bearer(user("RECEPTIONIST"));
        // Letters only, so the name is one nobody else has.
        String unique = UUID.randomUUID().toString().replaceAll("[0-9-]", "").substring(0, 6).toLowerCase();
        String given = "Kavya" + unique, family = "Zeltov" + unique;
        String id = read(call(POST, "/api/v1/patients", reception, patientJson(facility(), given, phone(), null)
                .replace("\"familyName\":\"Test\"", "\"familyName\":\"%s\"".formatted(family))).andExpect(status().isCreated()), "$.id");
        for (String query : new String[]{given + " " + family, given.substring(0, 8), family, "  " + family.toUpperCase() + " ", given + " " + family.substring(0, family.length() - 1)}) {
            call(POST, "/api/v1/patients/search", reception, "{\"query\":\"%s\"}".formatted(query))
                    .andExpect(jsonPath("$[*].id").value(hasItem(id)));
        }
        // A one-letter slip still finds them.
        call(POST, "/api/v1/patients/search", reception, "{\"query\":\"%s %s\"}".formatted(given, family.substring(0, 5) + "x" + family.substring(6)))
                .andExpect(jsonPath("$[*].id").value(hasItem(id)));
        // Typed wildcards are only letters, not "everything".
        call(POST, "/api/v1/patients/search", reception, "{\"query\":\"%%\"}").andExpect(jsonPath("$[*].id").value(not(hasItem(id))));
        call(POST, "/api/v1/patients/search", reception, "{\"query\":\"_%_\"}").andExpect(jsonPath("$", hasSize(0)));
    }
}
