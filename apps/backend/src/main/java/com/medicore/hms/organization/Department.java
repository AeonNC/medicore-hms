package com.medicore.hms.organization;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.SQLRestriction;

import java.util.UUID;

@Entity
@Table(schema = "org", name = "department")
@SQLRestriction("deleted_at is null")
class Department extends BaseEntity {

    enum Type { CLINICAL, DIAGNOSTIC, SUPPORT, ADMINISTRATIVE }

    private UUID facilityId;
    private String code;
    private String name;

    @Enumerated(EnumType.STRING)
    private Type type;

    protected Department() {}

    Department(UUID facilityId, String code, String name, Type type) {
        this.facilityId = facilityId;
        this.code = code;
        this.name = name;
        this.type = type;
    }

    UUID getFacilityId() { return facilityId; }
    String getCode() { return code; }
    String getName() { return name; }
    Type getType() { return type; }
}
