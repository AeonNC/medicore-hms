package com.medicore.hms.identity;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.SQLRestriction;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(schema = "iam", name = "user_account")
@SQLRestriction("deleted_at is null")
class UserAccount extends BaseEntity {

    private String username;
    private String displayName;
    private String passwordHash;
    private UUID facilityId;
    private boolean active = true;
    private int failedAttempts;
    private Instant lockedUntil;
    private Instant lastLoginAt;
    private boolean mustChangePassword;
    private String totpSecretEnc;
    private boolean totpEnabled;
    private Long totpLastStep;

    protected UserAccount() {}

    UserAccount(String username, String displayName, String passwordHash, UUID facilityId) {
        this.username = username;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.facilityId = facilityId;
    }

    boolean isLocked(Instant now) { return lockedUntil != null && lockedUntil.isAfter(now); }

    void loginFailed(int maxAttempts, Duration lockout, Instant now) {
        if (++failedAttempts >= maxAttempts) {
            lockedUntil = now.plus(lockout);
            failedAttempts = 0;
        }
    }

    void loginSucceeded(Instant now) {
        failedAttempts = 0;
        lockedUntil = null;
        lastLoginAt = now;
    }

    void setPassword(String hash, boolean temporary) {
        passwordHash = hash;
        mustChangePassword = temporary;
        if (!totpEnabled) clearTotp(); // a set-up started under the old password cannot be finished
    }

    void unlock() {
        failedAttempts = 0;
        lockedUntil = null;
    }

    void startTotp(String encryptedSecret) {
        totpSecretEnc = encryptedSecret;
        totpLastStep = null;
    }

    void enableTotp() { totpEnabled = true; }
    void totpStepUsed(long step) { totpLastStep = step; }

    void clearTotp() {
        totpEnabled = false;
        totpSecretEnc = null;
        totpLastStep = null;
    }

    boolean isMustChangePassword() { return mustChangePassword; }
    boolean isTotpEnabled() { return totpEnabled; }
    String getTotpSecretEnc() { return totpSecretEnc; }
    Long getTotpLastStep() { return totpLastStep; }

    String getUsername() { return username; }
    String getDisplayName() { return displayName; }
    String getPasswordHash() { return passwordHash; }
    UUID getFacilityId() { return facilityId; }
    boolean isActive() { return active; }
    Instant getLastLoginAt() { return lastLoginAt; }
}
