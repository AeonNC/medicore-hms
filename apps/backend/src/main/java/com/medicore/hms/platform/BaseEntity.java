package com.medicore.hms.platform;

import jakarta.persistence.*;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;
import java.util.UUID;

/**
 * Standard columns for every mutable entity. The id is assigned on construction (UUIDv7) so that
 * offline clients can create records with their final id; a null version marks the entity as new.
 */
@MappedSuperclass
@EntityListeners({AuditingEntityListener.class, EntityAuditListener.class})
public abstract class BaseEntity {

    @Id
    private UUID id = Uuid7.next();

    @CreatedDate
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @CreatedBy
    @Column(updatable = false)
    private UUID createdBy;

    @LastModifiedDate
    @Column(nullable = false)
    private Instant updatedAt;

    @LastModifiedBy
    private UUID updatedBy;

    @Version
    private Long version;

    private Instant deletedAt;

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public boolean isDeleted() { return deletedAt != null; }

    public void softDelete() { deletedAt = Instant.now(); }
}
