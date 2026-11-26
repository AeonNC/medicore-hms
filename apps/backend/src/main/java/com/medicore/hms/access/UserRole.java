package com.medicore.hms.access;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.SQLRestriction;

import java.util.UUID;

@Entity
@Table(schema = "access", name = "user_role")
@SQLRestriction("deleted_at is null")
class UserRole extends BaseEntity {

    private UUID userId;
    private UUID roleId;
    private UUID facilityId;

    protected UserRole() {}

    UserRole(UUID userId, UUID roleId, UUID facilityId) {
        this.userId = userId;
        this.roleId = roleId;
        this.facilityId = facilityId;
    }

    UUID getRoleId() { return roleId; }
    UUID getFacilityId() { return facilityId; }
}
