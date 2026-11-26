package com.medicore.hms.identity;

import com.medicore.hms.platform.Uuid7;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(schema = "iam", name = "refresh_token")
class RefreshToken {

    @Id
    private UUID id = Uuid7.next();
    private UUID userId;
    private UUID familyId;
    private String tokenHash;
    private Instant expiresAt;
    private Instant usedAt;
    private Instant revokedAt;
    private Instant createdAt = Instant.now();

    @Version // two concurrent refreshes with one token: the second fails instead of forking the session
    private Long version;

    protected RefreshToken() {}

    RefreshToken(UUID userId, UUID familyId, String tokenHash, Instant expiresAt) {
        this.userId = userId;
        this.familyId = familyId;
        this.tokenHash = tokenHash;
        this.expiresAt = expiresAt;
    }

    boolean isSpent() { return usedAt != null || revokedAt != null; }
    boolean isExpired(Instant now) { return !expiresAt.isAfter(now); }
    void markUsed(Instant now) { usedAt = now; }

    UUID getUserId() { return userId; }
    UUID getFamilyId() { return familyId; }
}
