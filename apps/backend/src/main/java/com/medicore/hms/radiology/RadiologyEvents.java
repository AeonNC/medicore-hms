package com.medicore.hms.radiology;

import java.util.UUID;

/** Published inside radiology's transaction. */
public final class RadiologyEvents {

    private RadiologyEvents() {}

    public record ReportSigned(UUID orderId, UUID patientId) {}
}
