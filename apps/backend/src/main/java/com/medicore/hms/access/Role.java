package com.medicore.hms.access;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

import java.util.Set;
import java.util.UUID;

/** Reference configuration seeded by migrations; changed only through new migrations. */
@Entity
@Immutable
@Table(schema = "access", name = "role")
class Role {

    @Id
    private UUID id;
    private String code;
    private String name;
    private String description;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(schema = "access", name = "role_permission", joinColumns = @JoinColumn(name = "role_id"))
    @Column(name = "permission_code")
    private Set<String> permissions;

    protected Role() {}

    UUID getId() { return id; }
    String getCode() { return code; }
    String getName() { return name; }
    String getDescription() { return description; }
    Set<String> getPermissions() { return permissions; }
}
