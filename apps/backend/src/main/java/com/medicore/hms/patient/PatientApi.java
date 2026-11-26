package com.medicore.hms.patient;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Request and response shapes of the patient API. */
final class PatientApi {

    private PatientApi() {}

    static final String MOBILE = "(\\+?91[\\s-]?)?[6-9]\\d{9}";

    record Address(@Size(max = 200) String line, @Size(max = 80) String city, @Size(max = 80) String state,
                   @Pattern(regexp = "[1-9]\\d{5}", message = "must be a 6-digit PIN code") String pincode) {}

    record IdentifierInput(@NotNull Patient.IdentifierType type, @NotBlank @Size(max = 64) String value) {}

    record ContactInput(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 40) String relationship,
                        @NotBlank @Pattern(regexp = MOBILE, message = "must be a 10-digit mobile number") String phone) {}

    record InsuranceInput(@NotNull Patient.Scheme scheme, @NotBlank @Size(max = 120) String payerName,
                          @NotBlank @Size(max = 64) String policyNumber, LocalDate validUntil) {}

    /**
     * Used for registration (facilityId and noticeVersion required) and for corrections (version required).
     * On correction, a null list leaves that list unchanged (clients only ever see masked identifiers).
     */
    record PatientRequest(@NotBlank @Size(max = 80) String givenName,
                          @Size(max = 80) String familyName,
                          @NotNull Patient.Sex sex,
                          @PastOrPresent LocalDate dateOfBirth,
                          @Min(0) @Max(130) Integer ageYears,
                          @Pattern(regexp = MOBILE, message = "must be a 10-digit mobile number") String phone,
                          @Email @Size(max = 120) String email,
                          @Valid Address address,
                          @Size(max = 10) List<@Valid IdentifierInput> identifiers,
                          @Size(max = 5) List<@Valid ContactInput> emergencyContacts,
                          @Size(max = 5) List<@Valid InsuranceInput> insurance,
                          boolean restricted,
                          UUID facilityId,
                          @Size(max = 20) String noticeVersion,
                          boolean confirmNotDuplicate,
                          Long version) {}

    record IdentifierView(Patient.IdentifierType type, String maskedValue) {}

    record InsuranceView(Patient.Scheme scheme, String payerName, String policyNumberMasked, LocalDate validUntil) {}

    record AllergyRequest(@NotBlank @Size(max = 120) String substance, @NotNull Allergy.Category category,
                          @NotNull Allergy.Severity severity, @Size(max = 200) String reaction) {}

    record AllergyView(UUID id, String substance, Allergy.Category category, Allergy.Severity severity, String reaction, boolean active) {
        static AllergyView of(Allergy a) {
            return new AllergyView(a.getId(), a.substance, a.category, a.severity, a.reaction, a.active);
        }
    }

    record ConsentRequest(@NotNull Consent.Purpose purpose, boolean granted, @NotBlank @Size(max = 20) String noticeVersion,
                          @NotBlank @Size(max = 200) String evidence) {}

    record ConsentView(UUID id, Consent.Purpose purpose, boolean granted, String noticeVersion, String evidence, Instant withdrawnAt) {
        static ConsentView of(Consent c) {
            return new ConsentView(c.getId(), c.purpose, c.granted, c.noticeVersion, c.evidence, c.withdrawnAt);
        }
    }

    record BreakGlassRequest(@NotNull BreakGlass.ReasonCode reasonCode, @NotBlank @Size(min = 10, max = 500) String reason) {}

    record SearchRequest(@NotBlank @Size(max = 100) String query) {}

    record PatientView(UUID id, String mrn, String givenName, String familyName, Patient.Sex sex, LocalDate dateOfBirth,
                       boolean dobEstimated, Integer ageYears, String phone, String email, Address address, UUID facilityId,
                       boolean restricted, String noticeVersion, Long version, List<IdentifierView> identifiers,
                       List<ContactInput> emergencyContacts, List<InsuranceView> insurance, List<AllergyView> allergies,
                       List<ConsentView> consents) {}
}
