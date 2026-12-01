package com.medicore.hms.patient;

import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.jdbc.core.simple.JdbcClient;
import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.platform.FieldCrypto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.Year;
import java.util.stream.Collectors;
import java.util.*;
import java.util.regex.Pattern;

import static com.medicore.hms.patient.PatientApi.*;

@Service
public class PatientService {

    /** What other modules may know about a patient (queues, appointments, bills). */
    public record PatientSummary(UUID id, String mrn, String name, String sex, Integer ageYears, String phoneMasked, boolean restricted) {}

    private static final Pattern MRN = Pattern.compile("[A-Z]{2,5}-\\d{2}-\\d{8}");
    private static final Duration BREAK_GLASS_WINDOW = Duration.ofMinutes(60);

    private final PatientRepository patients;
    private final AllergyRepository allergies;
    private final ConsentRepository consents;
    private final BreakGlassRepository breakGlass;
    private final FieldCrypto crypto;
    private final AuditSink audit;
    private final String mrnPrefix;

    private final JdbcClient jdbc;
    private final boolean restrictDoctors;

    PatientService(PatientRepository patients, AllergyRepository allergies, ConsentRepository consents, BreakGlassRepository breakGlass,
                   FieldCrypto crypto, AuditSink audit, @Value("${medicore.mrn-prefix}") String mrnPrefix, JdbcClient jdbc,
                   @Value("${medicore.access.restrict-doctors:false}") boolean restrictDoctors) {
        this.jdbc = jdbc;
        this.restrictDoctors = restrictDoctors;
        this.patients = patients;
        this.allergies = allergies;
        this.consents = consents;
        this.breakGlass = breakGlass;
        this.crypto = crypto;
        this.audit = audit;
        this.mrnPrefix = mrnPrefix;
    }

    // ---- registration and demographics -------------------------------------------------------------

    @Transactional
    PatientView register(PatientRequest req) {
        if (req.facilityId() == null || req.noticeVersion() == null || req.noticeVersion().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOTICE_REQUIRED", "Facility and the privacy notice version shown to the patient are required");
        }
        FacilityScope.require(req.facilityId(), "patient.create");
        String phoneHash = crypto.blindIndex(FieldCrypto.digits(req.phone()));
        if (!req.confirmNotDuplicate() && phoneHash != null) {
            String name = (req.givenName() + " " + Objects.toString(req.familyName(), "")).trim().toLowerCase();
            List<PatientSummary> similar = patients.findByPhoneHash(phoneHash).stream()
                    .filter(p -> similarity(p.fullName().toLowerCase(), name) >= 0.5)
                    .map(this::summary).toList();
            if (!similar.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT, "POSSIBLE_DUPLICATE",
                        "A patient with the same phone number and a similar name exists", Map.of("candidates", similar));
            }
        }
        Patient p = new Patient();
        p.mrn = "%s-%02d-%08d".formatted(mrnPrefix, Year.now().getValue() % 100, patients.nextMrnNumber());
        p.facilityId = req.facilityId();
        p.noticeVersion = req.noticeVersion();
        apply(p, req);
        patients.save(p);
        return view(p);
    }

    /** An emergency arrival nobody can name. The caller has authorised the registration. */
    @Transactional
    public UUID registerUnidentified(UUID facilityId, String sex, int ageYears) {
        Patient p = new Patient();
        p.mrn = "%s-%02d-%08d".formatted(mrnPrefix, Year.now().getValue() % 100, patients.nextMrnNumber());
        p.facilityId = facilityId;
        p.noticeVersion = "UNIDENTIFIED"; // nobody could be shown the notice; record it once identified
        p.givenName = "Unknown";
        p.familyName = p.mrn.substring(p.mrn.length() - 4); // tells two unknown patients apart
        p.sex = Patient.Sex.valueOf(sex);
        p.dobEstimated = true;
        p.dateOfBirth = LocalDate.now().minusYears(ageYears).withDayOfYear(1);
        return patients.saveAndFlush(p).getId();
    }

    /**
     * Notes that the unidentified record and the known one are the same person, and carries the known allergies across so
     * that prescribing on the emergency record is checked against them. Nothing else moves.
     */
    @Transactional
    public void matchRecords(UUID unidentifiedId, UUID knownId) {
        Patient unknown = patients.findById(unidentifiedId).orElseThrow(() -> ApiException.notFound("Patient"));
        Patient known = patients.findById(knownId).orElseThrow(() -> ApiException.notFound("Patient"));
        unknown.sameAs = knownId;
        if (known.restricted) unknown.restricted = true; // what is copied across stays as protected as it was
        allergies.findByPatientIdOrderByActiveDescCreatedAtDesc(knownId).stream().filter(a -> a.active).forEach(a -> {
            Allergy copy = new Allergy();
            copy.patientId = unidentifiedId;
            copy.substance = a.substance;
            copy.category = a.category;
            copy.severity = a.severity;
            copy.reaction = a.reaction;
            allergies.save(copy);
        });
        audit.recordPatient("PATIENT_MATCHED", knownId, "SUCCESS", Map.of("unidentifiedRecord", unidentifiedId.toString()));
    }

    @Transactional
    PatientView update(UUID id, PatientRequest req) {
        Patient p = open(id, "PATIENT_UPDATE");
        if (!Objects.equals(req.version(), p.getVersion())) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "The record was changed by someone else; reload and retry");
        }
        apply(p, req);
        return view(patients.saveAndFlush(p));
    }

    private void apply(Patient p, PatientRequest req) {
        if ((req.dateOfBirth() == null) == (req.ageYears() == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DOB_OR_AGE", "Give either the date of birth or the age in years");
        }
        p.givenName = req.givenName().trim();
        p.familyName = blankToNull(req.familyName());
        p.sex = req.sex();
        p.dobEstimated = req.dateOfBirth() == null;
        p.dateOfBirth = req.dateOfBirth() != null ? req.dateOfBirth() : LocalDate.now().minusYears(req.ageYears()).withDayOfYear(1);
        p.phone = FieldCrypto.digits(req.phone());
        p.phoneHash = crypto.blindIndex(p.phone);
        p.email = blankToNull(req.email());
        Address a = req.address() == null ? new Address(null, null, null, null) : req.address();
        p.addressLine = blankToNull(a.line());
        p.city = blankToNull(a.city());
        p.state = blankToNull(a.state());
        p.pincode = blankToNull(a.pincode());
        p.restricted = req.restricted();
        if (req.identifiers() != null) {
            p.identifiers.clear();
            req.identifiers().forEach(i -> {
                String value = normalize(i.type(), i.value());
                p.identifiers.add(new Patient.Identifier(i.type(), value, crypto.blindIndex(value)));
            });
        }
        if (req.emergencyContacts() != null) {
            p.emergencyContacts.clear();
            req.emergencyContacts().forEach(c -> p.emergencyContacts.add(new Patient.EmergencyContact(c.name().trim(), c.relationship().trim(), FieldCrypto.digits(c.phone()))));
        }
        if (req.insurance() != null) {
            p.insurance.clear();
            req.insurance().forEach(i -> p.insurance.add(new Patient.InsurancePolicy(i.scheme(), i.payerName().trim(), i.policyNumber().trim(), i.validUntil())));
        }
    }

    private static String normalize(Patient.IdentifierType type, String raw) {
        String v = raw.trim().toUpperCase();
        return switch (type) {
            case ABHA_NUMBER -> {
                String d = FieldCrypto.digits(v);
                if (d.length() != 14) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDENTIFIER", "ABHA number must have 14 digits");
                yield d;
            }
            case AADHAAR_LAST4 -> {
                // Full Aadhaar numbers must not be stored; only the last four digits for matching paper records.
                if (!v.matches("\\d{4}")) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDENTIFIER", "Enter only the last 4 digits of Aadhaar");
                yield v;
            }
            case ABHA_ADDRESS -> v.toLowerCase();
            default -> v;
        };
    }

    private static final int NAME_RESULTS = 20;

    /**
     * Quick searches first: names that start with the text, then names that contain it. Only if that gives too few does it
     * look for close spellings, which has to compare against every similar name. Typed % and _ are ordinary characters.
     */
    private List<Patient> searchByName(String typed) {
        String text = typed.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        Map<UUID, Patient> found = new LinkedHashMap<>();
        patients.searchByNameStart(text).forEach(p -> found.put(p.getId(), p));
        if (found.size() < NAME_RESULTS) patients.searchByNameContaining(text).forEach(p -> found.putIfAbsent(p.getId(), p));
        if (found.size() < NAME_RESULTS) {
            // A stricter match than the default, for this transaction only: fewer rows to rank.
            jdbc.sql("select set_config('pg_trgm.similarity_threshold', '0.45', true)").query(String.class).single();
            patients.searchByNameFuzzy(typed).forEach(p -> found.putIfAbsent(p.getId(), p));
        }
        return found.values().stream().limit(NAME_RESULTS).toList();
    }

    // ---- reading -----------------------------------------------------------------------------------

    @Transactional // not read-only: every search writes an audit row
    List<PatientSummary> search(String query) {
        String q = query.trim();
        String digits = FieldCrypto.digits(q);
        List<Patient> found;
        if (MRN.matcher(q.toUpperCase()).matches()) found = patients.findByMrn(q.toUpperCase());
        else if (digits.length() == 10 && digits.length() == q.replaceAll("[\\s+-]", "").length()) found = patients.findByPhoneHash(crypto.blindIndex(digits));
        else if (digits.length() == 14) found = patients.findByIdentifierHash(crypto.blindIndex(digits));
        else if (q.length() >= 2) found = searchByName(q);
        else found = List.of();
        audit.record(null, "PATIENT_SEARCH", "Patient", null, "SUCCESS", Map.of("results", found.size()));
        return found.stream().map(this::summary).toList();
    }

    @Transactional
    PatientView get(UUID id) {
        return view(open(id, "PATIENT_VIEW"));
    }

    /** Loads a patient for the current user, enforcing restricted-record rules and auditing the access. */
    @Transactional
    Patient open(UUID id, String action) {
        Patient p = patients.findById(id).orElseThrow(() -> ApiException.notFound("Patient"));
        boolean restricted = p.restricted && !CurrentUser.permissions().contains("patient.read.restricted");
        boolean outsideCare = outsideCare(id);
        if (restricted || outsideCare) {
            UUID user = CurrentUser.id().orElseThrow();
            if (!breakGlass.existsByPatientIdAndUserIdAndExpiresAtAfter(id, user, Instant.now())) {
                audit.recordPatient(action, id, "DENIED", Map.of("reason", restricted ? "RESTRICTED" : "NOT_YOUR_PATIENT"));
                throw new ApiException(HttpStatus.FORBIDDEN, "BREAK_GLASS_REQUIRED", (restricted ? "Restricted record." : "Not a patient of your department.")
                        + " Use emergency access (break-glass) with a reason if you are treating this patient.");
            }
            audit.recordPatient(action, id, "SUCCESS", Map.of("breakGlass", true));
        } else {
            audit.recordPatient(action, id, "SUCCESS", null);
        }
        return p;
    }

    /** Time-boxed emergency access to a restricted record; always audited and flagged for review. */
    @Transactional
    void breakGlass(UUID id, BreakGlassRequest req) {
        if (!patients.existsById(id)) throw ApiException.notFound("Patient");
        BreakGlass bg = new BreakGlass();
        bg.patientId = id;
        bg.userId = CurrentUser.id().orElseThrow();
        bg.reasonCode = req.reasonCode();
        bg.reason = req.reason().trim();
        bg.expiresAt = Instant.now().plus(BREAK_GLASS_WINDOW);
        breakGlass.save(bg);
        audit.recordPatient("BREAK_GLASS", id, "SUCCESS", Map.of("reasonCode", req.reasonCode(), "expiresAt", bg.expiresAt.toString()));
    }

    /** For other modules: enforces restricted-record rules and writes the patient access audit row. */
    @Transactional
    public void assertAccess(UUID patientId, String action) {
        open(patientId, action);
    }

    /** Active drug allergies (substance names) for prescription safety checks. */
    @Transactional(readOnly = true)
    public List<String> activeDrugAllergies(UUID patientId) {
        return allergies.findByPatientIdOrderByActiveDescCreatedAtDesc(patientId).stream()
                .filter(a -> a.active && a.category == Allergy.Category.DRUG).map(a -> a.substance).toList();
    }

    /** Where a patient can be reached. For messages only; either may be null. */
    public record Contact(String phone, String email) {}

    @Transactional(readOnly = true)
    public Contact contact(UUID patientId) {
        Patient p = patients.findById(patientId).orElseThrow(() -> ApiException.notFound("Patient"));
        return new Contact(p.phone, p.email);
    }

    /** The newest answer the patient gave for this purpose, if it was yes and has not been withdrawn. */
    @Transactional(readOnly = true)
    public boolean hasConsent(UUID patientId, String purpose) {
        return consents.findByPatientIdOrderByCreatedAtDesc(patientId).stream()
                .filter(c -> c.purpose.name().equals(purpose)).findFirst()
                .map(c -> c.granted && c.withdrawnAt == null).orElse(false);
    }

    /** Active food allergies (substance names), shown to whoever serves meals. Callers check access first. */
    @Transactional(readOnly = true)
    public List<String> activeFoodAllergies(UUID patientId) {
        return allergies.findByPatientIdOrderByActiveDescCreatedAtDesc(patientId).stream()
                .filter(a -> a.active && a.category == Allergy.Category.FOOD).map(a -> a.substance).toList();
    }

    /**
     * A person with a registered death, or who left a stay or the emergency department as deceased, cannot be booked.
     * A death record still in draft does not count.
     */
    @Transactional(readOnly = true)
    public void requireAlive(UUID patientId) {
        if (isDeceased(patientId)) throw new ApiException(HttpStatus.CONFLICT, "PATIENT_DECEASED", "This patient is recorded as deceased");
    }

    @Transactional(readOnly = true)
    public boolean isDeceased(UUID patientId) {
        return jdbc.sql("""
                select exists (select 1 from registry.event where patient_id = :patient and kind = 'DEATH' and status = 'REGISTERED')
                    or exists (select 1 from inpatient.admission a join inpatient.discharge_summary s on s.admission_id = a.id
                               where a.patient_id = :patient and a.status = 'DISCHARGED' and s.outcome = 'DECEASED')
                    or exists (select 1 from emergency.visit where patient_id = :patient and outcome = 'DECEASED')""")
                .param("patient", patientId).query(Boolean.class).single();
    }

    /**
     * Of these patients, the restricted ones the current user may not open right now. Lists use it to withhold clinical
     * content without a denial per row; opening a record still goes through {@link #assertAccess}.
     */
    @Transactional(readOnly = true)
    public Set<UUID> hiddenFromCurrentUser(Collection<UUID> ids) {
        if (CurrentUser.permissions().contains("patient.read.restricted")) return Set.of();
        UUID user = CurrentUser.id().orElseThrow();
        return patients.findAllById(ids).stream()
                .filter(x -> (x.restricted || outsideCare(x.getId())) && !breakGlass.existsByPatientIdAndUserIdAndExpiresAtAfter(x.getId(), user, Instant.now()))
                .map(Patient::getId).collect(Collectors.toSet());
    }

    /** Names of the payers recorded on the patient. Callers check access first. */
    @Transactional(readOnly = true)
    public List<String> insurersOf(UUID patientId) {
        return patients.findById(patientId).orElseThrow(() -> ApiException.notFound("Patient"))
                .insurance.stream().map(Patient.InsurancePolicy::payerName).distinct().toList();
    }

    /**
     * With {@code restrict-doctors} on, a doctor may open only patients their department has to do with: seen, booked,
     * admitted or operated on by one of its doctors, or referred to it. A plain query across schemas, since every clinical
     * module can create that tie. A doctor login with no staff profile has no department, so only break-glass remains.
     */
    private boolean outsideCare(UUID patientId) {
        if (!restrictDoctors || CurrentUser.permissions().contains("patient.read.restricted")) return false;
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token)) return false;
        List<String> roles = token.getToken().getClaimAsStringList("roles");
        if (roles == null || !roles.contains("DOCTOR")) return false;
        return !jdbc.sql("""
                with me as (select id, department_id from hr.staff where user_id = :user and staff_type = 'DOCTOR' and deleted_at is null),
                team as (select s.id from hr.staff s join me on s.id = me.id or s.department_id = me.department_id)
                select exists (select 1 from clinical.encounter e where e.patient_id = :patient and e.doctor_id in (select id from team))
                    or exists (select 1 from sched.appointment a where a.patient_id = :patient and a.doctor_id in (select id from team))
                    or exists (select 1 from inpatient.admission i where i.patient_id = :patient and i.doctor_id in (select id from team))
                    or exists (select 1 from theatre.surgery t where t.patient_id = :patient and t.surgeon_id in (select id from team))
                    or exists (select 1 from clinical.referral r join me on r.to_department_id = me.department_id where r.patient_id = :patient)""")
                .param("user", UUID.fromString(token.getName())).param("patient", patientId).query(Boolean.class).single();
    }

    /** Batch lookup for other modules. Restricted patients are returned with their name hidden. */
    @Transactional(readOnly = true)
    public Map<UUID, PatientSummary> summaries(Collection<UUID> ids) {
        Map<UUID, PatientSummary> result = new HashMap<>();
        patients.findAllById(ids).forEach(p -> result.put(p.getId(), summary(p)));
        return result;
    }

    // ---- allergies and consent ---------------------------------------------------------------------

    @Transactional
    AllergyView addAllergy(UUID patientId, AllergyRequest req) {
        open(patientId, "ALLERGY_ADD");
        Allergy a = new Allergy();
        a.patientId = patientId;
        a.substance = req.substance().trim();
        a.category = req.category();
        a.severity = req.severity();
        a.reaction = blankToNull(req.reaction());
        return AllergyView.of(allergies.save(a));
    }

    @Transactional
    void inactivateAllergy(UUID patientId, UUID allergyId) {
        open(patientId, "ALLERGY_INACTIVATE");
        Allergy a = allergies.findById(allergyId).filter(x -> x.patientId.equals(patientId)).orElseThrow(() -> ApiException.notFound("Allergy"));
        a.active = false;
    }

    @Transactional
    ConsentView recordConsent(UUID patientId, ConsentRequest req) {
        open(patientId, "CONSENT_RECORD");
        Consent c = new Consent();
        c.patientId = patientId;
        c.purpose = req.purpose();
        c.granted = req.granted();
        c.noticeVersion = req.noticeVersion();
        c.evidence = req.evidence().trim();
        return ConsentView.of(consents.save(c));
    }

    @Transactional
    void withdrawConsent(UUID patientId, UUID consentId) {
        open(patientId, "CONSENT_WITHDRAW");
        Consent c = consents.findById(consentId).filter(x -> x.patientId.equals(patientId)).orElseThrow(() -> ApiException.notFound("Consent"));
        if (c.withdrawnAt == null) c.withdrawnAt = Instant.now();
    }

    // ---- mapping -----------------------------------------------------------------------------------

    private PatientView view(Patient p) {
        return new PatientView(p.getId(), p.mrn, p.givenName, p.familyName, p.sex, p.dateOfBirth, p.dobEstimated, age(p.dateOfBirth),
                p.phone, p.email, new Address(p.addressLine, p.city, p.state, p.pincode), p.facilityId, p.restricted, p.noticeVersion,
                p.getVersion(),
                p.identifiers.stream().map(i -> new IdentifierView(i.type(), FieldCrypto.mask(i.value()))).toList(),
                p.emergencyContacts.stream().map(c -> new ContactInput(c.name(), c.relationship(), c.phone())).toList(),
                p.insurance.stream().map(i -> new InsuranceView(i.scheme(), i.payerName(), FieldCrypto.mask(i.policyNumber()), i.validUntil())).toList(),
                allergies.findByPatientIdOrderByActiveDescCreatedAtDesc(p.getId()).stream().map(AllergyView::of).toList(),
                consents.findByPatientIdOrderByCreatedAtDesc(p.getId()).stream().map(ConsentView::of).toList());
    }

    private PatientSummary summary(Patient p) {
        return new PatientSummary(p.getId(), p.mrn, p.restricted ? "Restricted record" : p.fullName(), p.sex.name(),
                age(p.dateOfBirth), p.restricted ? null : FieldCrypto.mask(p.phone), p.restricted);
    }

    private static Integer age(LocalDate dob) {
        return dob == null ? null : Period.between(dob, LocalDate.now()).getYears();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** Dice coefficient on character bigrams: cheap, good enough to flag likely duplicates. */
    private static double similarity(String a, String b) {
        Set<String> x = bigrams(a), y = bigrams(b);
        if (x.isEmpty() || y.isEmpty()) return a.equals(b) ? 1 : 0;
        Set<String> common = new HashSet<>(x);
        common.retainAll(y);
        return 2.0 * common.size() / (x.size() + y.size());
    }

    private static Set<String> bigrams(String s) {
        Set<String> out = new HashSet<>();
        for (int i = 0; i + 1 < s.length(); i++) out.add(s.substring(i, i + 2));
        return out;
    }
}
