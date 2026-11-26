package com.medicore.hms.platform;

import java.util.Map;
import java.util.UUID;

/** Port to the immutable audit trail; implemented by the audit module. */
public interface AuditSink {

    /** @param actorId null = the authenticated user; detail must never hold names, phone numbers or other identifiers. */
    void record(UUID actorId, String action, String resourceType, UUID resourceId, String outcome, Map<String, ?> detail);

    /** Access to or change of one patient's record; feeds the patient's own access history. */
    void recordPatient(String action, UUID patientId, String outcome, Map<String, ?> detail);

    default void record(String action, String resourceType, UUID resourceId) {
        record(null, action, resourceType, resourceId, "SUCCESS", null);
    }
}
