package com.medicore.hms.organization;

import com.medicore.hms.platform.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.SQLRestriction;

import java.util.UUID;

@Entity
@Table(schema = "org", name = "facility")
@SQLRestriction("deleted_at is null")
class Facility extends BaseEntity {

    private UUID hospitalId;
    private String code;
    private String name;
    private String timezone;

    protected Facility() {}

    UUID getHospitalId() { return hospitalId; }
    String getCode() { return code; }
    String getName() { return name; }
    String getTimezone() { return timezone; }
}
