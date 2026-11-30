package com.medicore.hms.identity;

import com.medicore.hms.access.AccessService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.AuditSink;
import com.medicore.hms.platform.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Second-person check for controlled-drug movements: the witness types their own username and password on the
 * dispensing screen. Failed attempts count towards the witness's lockout like a normal sign-in.
 */
@Service
public class WitnessVerifier {

    public record Verified(UUID userId, String name) {}

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final AccessService access;
    private final AuditSink audit;
    private final AuthProperties props;

    WitnessVerifier(UserRepository users, PasswordEncoder encoder, AccessService access, AuditSink audit, AuthProperties props) {
        this.users = users;
        this.encoder = encoder;
        this.access = access;
        this.audit = audit;
        this.props = props;
    }

    /** Own transaction: a failed attempt is audited and counted even though the caller's transaction rolls back. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = ApiException.class)
    public Verified verify(String username, String password, UUID facilityId) {
        Instant now = Instant.now();
        UserAccount w = users.findByUsernameIgnoreCase(username == null ? "" : username.trim()).orElse(null);
        boolean ok = w != null && w.isActive() && !w.isLocked(now) && !w.isMustChangePassword() && encoder.matches(password == null ? "" : password, w.getPasswordHash());
        // A temporary password is known to the administrator who issued it, so it never signs for anyone.
        if (w != null && !ok && w.isActive() && !w.isLocked(now) && !w.isMustChangePassword()) w.loginFailed(props.maxFailedLogins(), props.lockout(), now);
        if (!ok) {
            audit.record(null, "WITNESS_FAILED", "UserAccount", w == null ? null : w.getId(), "DENIED", null);
            throw new ApiException(HttpStatus.FORBIDDEN, "WITNESS_INVALID", "Witness username or password is incorrect");
        }
        if (CurrentUser.id().map(w.getId()::equals).orElse(false)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "WITNESS_INVALID", "The witness must be a different person");
        }
        if (!access.grantsFor(w.getId()).allows("controlled.witness", facilityId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "WITNESS_INVALID", "This user may not witness controlled drugs");
        }
        audit.record(null, "WITNESS_VERIFIED", "UserAccount", w.getId(), "SUCCESS", null);
        return new Verified(w.getId(), w.getDisplayName());
    }
}
