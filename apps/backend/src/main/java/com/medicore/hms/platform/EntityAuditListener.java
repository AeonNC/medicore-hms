package com.medicore.hms.platform;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.ObjectProvider;

/** Writes an audit row for every insert, update and delete of a {@link BaseEntity}, in the same transaction. */
public class EntityAuditListener {

    private final ObjectProvider<AuditSink> audit;

    public EntityAuditListener(ObjectProvider<AuditSink> audit) {
        this.audit = audit;
    }

    @PostPersist
    void created(BaseEntity e) { write("CREATE", e); }

    @PostUpdate
    void updated(BaseEntity e) { write(e.isDeleted() ? "DELETE" : "UPDATE", e); }

    @PostRemove
    void removed(BaseEntity e) { write("DELETE", e); }

    private void write(String action, BaseEntity e) {
        audit.getObject().record(action, Hibernate.getClass(e).getSimpleName(), e.getId());
    }
}
