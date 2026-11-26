package com.medicore.hms.patient;

import com.medicore.hms.platform.ApiException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.medicore.hms.patient.PatientApi.*;

@RestController
@RequestMapping("/api/v1/patients")
@Tag(name = "Patients")
class PatientController {

    private final PatientService patients;

    PatientController(PatientService patients) {
        this.patients = patients;
    }

    /** POST so that names and phone numbers never appear in URLs or access logs. */
    @PostMapping("/search")
    @PreAuthorize("hasAuthority('patient.read')")
    List<PatientService.PatientSummary> search(@Valid @RequestBody SearchRequest req) {
        return patients.search(req.query());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('patient.create')")
    @ResponseStatus(HttpStatus.CREATED)
    PatientView register(@Valid @RequestBody PatientRequest req) {
        return patients.register(req);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('patient.read')")
    PatientView get(@PathVariable UUID id) {
        return patients.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('patient.update')")
    PatientView update(@PathVariable UUID id, @Valid @RequestBody PatientRequest req) {
        return patients.update(id, req);
    }

    @PostMapping("/{id}/break-glass")
    @PreAuthorize("hasAuthority('patient.breakglass')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void breakGlass(@PathVariable UUID id, @Valid @RequestBody BreakGlassRequest req) {
        patients.breakGlass(id, req);
    }

    @PostMapping("/{id}/allergies")
    @PreAuthorize("hasAuthority('allergy.write')")
    @ResponseStatus(HttpStatus.CREATED)
    AllergyView addAllergy(@PathVariable UUID id, @Valid @RequestBody AllergyRequest req) {
        return patients.addAllergy(id, req);
    }

    @PostMapping("/{id}/allergies/{allergyId}/inactivate")
    @PreAuthorize("hasAuthority('allergy.write')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void inactivateAllergy(@PathVariable UUID id, @PathVariable UUID allergyId) {
        patients.inactivateAllergy(id, allergyId);
    }

    @PostMapping("/{id}/consents")
    @PreAuthorize("hasAuthority('consent.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    ConsentView recordConsent(@PathVariable UUID id, @Valid @RequestBody ConsentRequest req) {
        return patients.recordConsent(id, req);
    }

    @PostMapping("/{id}/consents/{consentId}/withdraw")
    @PreAuthorize("hasAuthority('consent.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void withdrawConsent(@PathVariable UUID id, @PathVariable UUID consentId) {
        patients.withdrawConsent(id, consentId);
    }
}

/** Scans and paper records attached to a patient, stored in Postgres behind this small API. */
@RestController
@RequestMapping("/api/v1/patients/{patientId}/documents")
@Tag(name = "Patient documents")
class PatientDocumentController {

    enum Category { ID_PROOF, INSURANCE, REFERRAL, REPORT, CONSENT_FORM, OTHER }

    record DocumentView(UUID id, String title, String category, String contentType, int sizeBytes, Instant createdAt) {}

    private static final Set<String> ALLOWED_TYPES = Set.of("application/pdf", "image/jpeg", "image/png");

    private final PatientService patients;
    private final JdbcClient jdbc;

    PatientDocumentController(PatientService patients, JdbcClient jdbc) {
        this.patients = patients;
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('document.read')")
    @Transactional
    List<DocumentView> list(@PathVariable UUID patientId) {
        patients.open(patientId, "DOCUMENT_LIST");
        return jdbc.sql("""
                select id, title, category, content_type, size_bytes, created_at from patient.document
                where patient_id = ? and deleted_at is null order by created_at desc""")
                .param(patientId).query(DocumentView.class).list();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('document.write')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    DocumentView upload(@PathVariable UUID patientId, @RequestParam String title, @RequestParam Category category,
                        @RequestParam MultipartFile file) throws IOException, NoSuchAlgorithmException {
        if (!ALLOWED_TYPES.contains(file.getContentType())) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "FILE_TYPE", "Only PDF, JPEG and PNG files are accepted");
        }
        if (title.isBlank() || title.length() > 120) throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Title is required (max 120)");
        patients.open(patientId, "DOCUMENT_UPLOAD");
        byte[] bytes = file.getBytes();
        UUID id = com.medicore.hms.platform.Uuid7.next();
        jdbc.sql("""
                insert into patient.document (id, patient_id, title, category, content_type, size_bytes, sha256, content, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, patientId, title.trim(), category.name(), file.getContentType(), bytes.length,
                        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), bytes,
                        com.medicore.hms.platform.CurrentUser.id().orElse(null))
                .update();
        return new DocumentView(id, title.trim(), category.name(), file.getContentType(), bytes.length, Instant.now());
    }

    @GetMapping("/{documentId}/content")
    @PreAuthorize("hasAuthority('document.read')")
    @Transactional
    ResponseEntity<byte[]> download(@PathVariable UUID patientId, @PathVariable UUID documentId) {
        patients.open(patientId, "DOCUMENT_DOWNLOAD");
        record Content(String contentType, byte[] content) {}
        Content c = jdbc.sql("select content_type, content from patient.document where id = ? and patient_id = ? and deleted_at is null")
                .params(documentId, patientId).query(Content.class).optional()
                .orElseThrow(() -> ApiException.notFound("Document"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(c.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment") // file name omitted: titles may contain patient details
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(c.content());
    }
}
