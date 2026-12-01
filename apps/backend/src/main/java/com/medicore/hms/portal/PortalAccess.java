package com.medicore.hms.portal;

import com.medicore.hms.integration.Notifications;
import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.Uuid7;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/** Who may use the portal, and the ways in: a code from the desk, a code by SMS, then a password. */
@Service
class PortalAccess {

    record Eligibility(boolean ok, String reason) {}

    record SignedIn(String accessToken, long expiresIn, String name) {}

    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"; // no 0/O, 1/I/L
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TRIES = 5;

    private final JdbcClient jdbc;
    private final PatientService patients;
    private final Notifications notifications;
    private final PasswordEncoder encoder;
    private final PortalTokens tokens;
    private final AuditSink audit;
    private final boolean smsSignIn;

    PortalAccess(JdbcClient jdbc, PatientService patients, Notifications notifications, PasswordEncoder encoder, PortalTokens tokens,
                 AuditSink audit, @Value("${medicore.portal.sms-sign-in:false}") boolean smsSignIn) {
        this.jdbc = jdbc;
        this.patients = patients;
        this.notifications = notifications;
        this.encoder = encoder;
        this.tokens = tokens;
        this.audit = audit;
        this.smsSignIn = smsSignIn;
    }

    // ---- who may -------------------------------------------------------------------------------------

    /** Checked at every sign-in and every request, so access stops the moment a record stops qualifying. */
    Eligibility eligibility(UUID patientId) {
        var row = jdbc.sql("select restricted, date_of_birth, notice_version from patient.patient where id = ? and deleted_at is null")
                .param(patientId).query((rs, i) -> new Object[]{rs.getBoolean(1), rs.getObject(2, LocalDate.class), rs.getString(3)}).optional();
        if (row.isEmpty()) return new Eligibility(false, "No such patient");
        if ((boolean) row.get()[0]) return new Eligibility(false, "A restricted record has no portal access");
        if ("UNIDENTIFIED".equals(row.get()[2])) return new Eligibility(false, "An unidentified patient cannot have portal access");
        LocalDate born = (LocalDate) row.get()[1];
        if (born == null || Period.between(born, LocalDate.now()).getYears() < 18) {
            return new Eligibility(false, "The portal is for patients aged 18 or over; guardian access is not available");
        }
        if (patients.isDeceased(patientId)) return new Eligibility(false, "The patient is recorded as deceased");
        return new Eligibility(true, null);
    }

    /** The signed-in patient, or an error if they may no longer use the portal. */
    UUID current(String subject) {
        UUID id = UUID.fromString(subject);
        boolean active = jdbc.sql("select active from portal.account where patient_id = ?").param(id).query(Boolean.class).optional().orElse(false);
        if (!active || !eligibility(id).ok()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "PORTAL_ACCESS_ENDED", "Portal access has ended. Please ask at reception");
        }
        return id;
    }

    // ---- staff side ----------------------------------------------------------------------------------

    record Invite(String code, Instant expiresAt) {}

    /** A new desk code. The caller has verified the person's identity and checked their own access. */
    @Transactional
    Invite invite(UUID patientId) {
        Eligibility eligible = eligibility(patientId);
        if (!eligible.ok()) throw new ApiException(HttpStatus.CONFLICT, "PORTAL_NOT_ALLOWED", eligible.reason());
        jdbc.sql("""
                insert into portal.account (patient_id) values (?)
                on conflict (patient_id) do update set active = true, failed = 0, locked_until = null""").param(patientId).update();
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 10; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        Instant expires = Instant.now().plusSeconds(48 * 3600);
        store(patientId, "INVITE", code.toString(), expires);
        return new Invite(code.substring(0, 5) + "-" + code.substring(5), expires);
    }

    @Transactional
    void disable(UUID patientId) {
        jdbc.sql("update portal.account set active = false where patient_id = ?").param(patientId).update();
    }

    Optional<Object[]> status(UUID patientId) {
        return jdbc.sql("select active, password_hash is not null, last_login_at from portal.account where patient_id = ?").param(patientId)
                .query((rs, i) -> new Object[]{rs.getBoolean(1), rs.getBoolean(2), rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()})
                .optional();
    }

    // ---- patient side --------------------------------------------------------------------------------

    @Transactional(noRollbackFor = ApiException.class)
    SignedIn activate(String mrn, String code, String password) {
        UUID id = known(mrn);
        require(id, id != null && usable(id) && consume(id, "INVITE", normalise(code)));
        return signedIn(id, password);
    }

    @Transactional(noRollbackFor = ApiException.class)
    SignedIn signIn(String mrn, String password) {
        UUID id = known(mrn);
        String hash = id == null ? null : jdbc.sql("select password_hash from portal.account where patient_id = ?").param(id)
                .query(String.class).optional().orElse(null);
        // Hashing a stand-in when there is nothing to check keeps unknown numbers as slow as known ones.
        boolean right = hash != null ? encoder.matches(password, hash) : encoder.matches(password, DUMMY);
        require(id, id != null && hash != null && right && usable(id));
        return signedIn(id, null);
    }

    /** Always answers the same, so a stranger cannot learn who is a patient or what their phone number is. */
    @Transactional
    void sendSmsCode(String mrn, String phone) {
        if (!smsSignIn) throw new ApiException(HttpStatus.CONFLICT, "SMS_SIGN_IN_OFF", "Sign-in by SMS is not available");
        UUID id = known(mrn);
        if (id == null || !eligibility(id).ok()) return;
        String onFile = patients.contact(id).phone();
        if (onFile == null || !digits(onFile).equals(digits(phone))) return;
        boolean disabled = jdbc.sql("select exists (select 1 from portal.account where patient_id = ? and not active)").param(id)
                .query(Boolean.class).single();
        long recent = jdbc.sql("select count(*) from portal.code where patient_id = ? and kind = 'SMS' and created_at > now() - interval '1 hour'")
                .param(id).query(Long.class).single();
        if (disabled || recent >= 3) return;
        jdbc.sql("insert into portal.account (patient_id) values (?) on conflict do nothing").param(id).update();
        String code = "%06d".formatted(RANDOM.nextInt(1_000_000));
        store(id, "SMS", code, Instant.now().plusSeconds(300));
        notifications.signInCode(id, onFile, code);
    }

    @Transactional(noRollbackFor = ApiException.class)
    SignedIn smsSignIn(String mrn, String code, String password) {
        if (!smsSignIn) throw new ApiException(HttpStatus.CONFLICT, "SMS_SIGN_IN_OFF", "Sign-in by SMS is not available");
        UUID id = known(mrn);
        require(id, id != null && usable(id) && consume(id, "SMS", digits(code)));
        return signedIn(id, password);
    }

    // ---- inside --------------------------------------------------------------------------------------

    private static final String DUMMY = "{noop}unused"; // never matches a real password

    private UUID known(String mrn) {
        return jdbc.sql("select id from patient.patient where mrn = ? and deleted_at is null").param(mrn.trim().toUpperCase())
                .query(UUID.class).optional().orElse(null);
    }

    /** Eligible, switched on and not locked. */
    private boolean usable(UUID id) {
        boolean open = jdbc.sql("""
                select exists (select 1 from portal.account where patient_id = ? and active
                               and (locked_until is null or locked_until < now()))""").param(id).query(Boolean.class).single();
        return open && eligibility(id).ok();
    }

    /** One failure message for everything, and a lock after too many. */
    private void require(UUID id, boolean ok) {
        if (ok) return;
        if (id != null) {
            jdbc.sql("""
                    update portal.account set failed = case when failed + 1 >= ? then 0 else failed + 1 end,
                        locked_until = case when failed + 1 >= ? then now() + interval '15 minutes' else locked_until end
                    where patient_id = ?""").params(TRIES, TRIES, id).update();
            audit.record(null, "PORTAL_SIGN_IN_FAILED", "Patient", id, "FAILURE", null);
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGN_IN", "Those details did not work. Check them and try again");
    }

    /** Uses the newest unused, unexpired code of this kind if it matches; a wrong guess burns the code at the limit. */
    private boolean consume(UUID id, String kind, String given) {
        var latest = jdbc.sql("""
                select id, code_hash from portal.code where patient_id = ? and kind = ? and used_at is null and expires_at > now()
                order by created_at desc limit 1 for update""").params(id, kind)
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}).optional();
        if (latest.isEmpty()) return false;
        boolean same = MessageDigest.isEqual(hash(given).getBytes(StandardCharsets.US_ASCII), ((String) latest.get()[1]).getBytes(StandardCharsets.US_ASCII));
        if (same) jdbc.sql("update portal.code set used_at = now() where id = ?").param(latest.get()[0]).update();
        return same;
    }

    private SignedIn signedIn(UUID id, String newPassword) {
        if (newPassword != null) {
            jdbc.sql("update portal.account set password_hash = ? where patient_id = ?").params(encoder.encode(newPassword), id).update();
        }
        jdbc.sql("update portal.account set failed = 0, locked_until = null, last_login_at = ? where patient_id = ?")
                .params(Timestamp.from(Instant.now()), id).update();
        audit.record(id, "PORTAL_SIGN_IN", "Patient", id, "SUCCESS", null);
        String name = patients.summaries(java.util.List.of(id)).get(id).name();
        return new SignedIn(tokens.issue(id, name), PortalTokens.LIFETIME.toSeconds(), name);
    }

    private void store(UUID patientId, String kind, String code, Instant expires) {
        // A new code replaces any earlier one of its kind.
        jdbc.sql("update portal.code set used_at = now() where patient_id = ? and kind = ? and used_at is null").params(patientId, kind).update();
        jdbc.sql("insert into portal.code (id, patient_id, kind, code_hash, expires_at) values (?, ?, ?, ?, ?)")
                .params(Uuid7.next(), patientId, kind, hash(code), Timestamp.from(expires)).update();
    }

    private static String normalise(String code) {
        return code.replaceAll("[\\s-]", "").toUpperCase();
    }

    private static String digits(String value) {
        return value.replaceAll("\\D", "");
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
