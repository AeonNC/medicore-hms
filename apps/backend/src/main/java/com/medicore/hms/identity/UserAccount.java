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

    String getUsername() { return username; }
    String getDisplayName() { return displayName; }
    String getPasswordHash() { return passwordHash; }
    UUID getFacilityId() { return facilityId; }
    boolean isActive() { return active; }
    Instant getLastLoginAt() { return lastLoginAt; }
}
