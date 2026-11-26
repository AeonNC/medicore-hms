package com.medicore.hms.access;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

interface RoleRepository extends JpaRepository<Role, UUID> {

    List<Role> findByCodeIn(Collection<String> codes);

    @Query("select r from Role r where r.id in (select ur.roleId from UserRole ur where ur.userId = :userId)")
    List<Role> findAssignedTo(UUID userId);
}

interface UserRoleRepository extends JpaRepository<UserRole, UUID> {

    List<UserRole> findByUserId(UUID userId);
}
