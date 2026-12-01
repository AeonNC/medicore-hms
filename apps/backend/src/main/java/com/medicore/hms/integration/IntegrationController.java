package com.medicore.hms.integration;

import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/v1/integrations")
@Tag(name = "Integrations")
class IntegrationController {

    record SentMessageView(UUID id, Instant at, String channel, String purpose, String recipient, String body) {}

    private final JdbcClient jdbc;
    private final FieldCrypto crypto;
    private final PatientService patients;
    private final AuditSink audit;

    IntegrationController(JdbcClient jdbc, FieldCrypto crypto, PatientService patients, AuditSink audit) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.patients = patients;
        this.audit = audit;
    }

    /** Hospital-wide: the list spans every facility. Contacts are masked and sign-in codes are not shown at all. */
    @GetMapping("/messages")
    @PreAuthorize("hasAuthority('integration.view')")
    @Transactional(readOnly = true)
    List<SentMessageView> messages() {
        FacilityScope.require(null, "integration.view");
        var rows = jdbc.sql("""
                select id, created_at, channel, purpose, recipient_enc, body_enc, secret, patient_id from integration.message
                order by created_at desc limit 200""")
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getBoolean(7), rs.getObject(8, UUID.class)}).list();
        var hidden = patients.hiddenFromCurrentUser(rows.stream().map(r -> (UUID) r[7]).filter(Objects::nonNull).distinct().toList());
        return rows.stream().map(r -> {
            boolean withheld = r[7] != null && hidden.contains((UUID) r[7]);
            String body = (boolean) r[6] ? "Hidden: sign-in code" : withheld ? "Hidden: restricted record" : crypto.decrypt((String) r[5]);
            String to = r[2].equals("HL7") ? "Hospital systems" : FieldCrypto.mask(crypto.decrypt((String) r[4]));
            return new SentMessageView((UUID) r[0], (Instant) r[1], (String) r[2], (String) r[3], to, body);
        }).toList();
    }

    /** The record as a FHIR R4 bundle, the shape ABDM exchanges. Only with the patient's consent to share. */
    @GetMapping("/fhir/patients/{id}")
    @PreAuthorize("hasAuthority('integration.export')")
    @Transactional
    Map<String, Object> fhir(@PathVariable UUID id) {
        UUID facility = jdbc.sql("select facility_id from patient.patient where id = ? and deleted_at is null").param(id)
                .query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("Patient"));
        FacilityScope.require(facility, "integration.export");
        patients.assertAccess(id, "FHIR_EXPORT");
        if (!patients.hasConsent(id, "ABDM_SHARING")) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_CONSENT", "The patient has not agreed to sharing through ABDM");
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        var reference = Map.of("reference", "urn:uuid:" + id);
        jdbc.sql("select mrn, given_name, family_name, sex, date_of_birth from patient.patient where id = ?").param(id).query(rs -> {
            Map<String, Object> patient = resource("Patient", id);
            patient.put("identifier", List.of(Map.of("system", "urn:medicore:mrn", "value", rs.getString(1))));
            patient.put("name", List.of(Map.of("text",
                    rs.getString(2) + (rs.getString(3) == null ? "" : " " + rs.getString(3)))));
            patient.put("gender", rs.getString(4).toLowerCase());
            if (rs.getString(5) != null) patient.put("birthDate", rs.getString(5));
            entries.add(entry(id, patient));
        });
        jdbc.sql("""
                select r.id, i.name, r.value, i.unit, r.validated_at from lab.lab_order o
                join lab.order_item i on i.order_id = o.id join lab.result r on r.item_id = i.id
                where o.patient_id = ? and r.validated_at is not null
                  and not exists (select 1 from lab.result n where n.supersedes_id = r.id and n.validated_at is not null)
                order by r.validated_at""").param(id).query(rs -> {
            UUID result = rs.getObject(1, UUID.class);
            Map<String, Object> observation = resource("Observation", result);
            observation.put("status", "final");
            observation.put("code", Map.of("text", rs.getString(2)));
            observation.put("subject", reference);
            observation.put("effectiveDateTime", rs.getTimestamp(5).toInstant().toString());
            observation.put("valueString", rs.getString(3));
            if (rs.getString(4) != null) observation.put("note", List.of(Map.of("text", "Unit: " + rs.getString(4))));
            entries.add(entry(result, observation));
        });
        jdbc.sql("""
                select a.id, a.substance, a.category from patient.allergy a
                where a.patient_id = ? and a.active and a.deleted_at is null""").param(id).query(rs -> {
            UUID allergy = rs.getObject(1, UUID.class);
            Map<String, Object> intolerance = resource("AllergyIntolerance", allergy);
            intolerance.put("patient", reference);
            intolerance.put("code", Map.of("text", rs.getString(2)));
            entries.add(entry(allergy, intolerance));
        });
        audit.recordPatient("RECORD_EXPORTED", id, "SUCCESS", Map.of("format", "FHIR"));
        return Map.of("resourceType", "Bundle", "type", "collection", "timestamp", Instant.now().toString(), "entry", entries);
    }

    private static Map<String, Object> resource(String type, UUID id) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("resourceType", type);
        resource.put("id", id.toString());
        return resource;
    }

    private static Map<String, Object> entry(UUID id, Map<String, Object> resource) {
        return Map.of("fullUrl", "urn:uuid:" + id, "resource", resource);
    }
}
