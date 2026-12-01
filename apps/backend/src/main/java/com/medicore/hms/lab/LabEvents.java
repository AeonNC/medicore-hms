package com.medicore.hms.lab;

import java.util.UUID;

/** Published inside the laboratory's transaction. */
public final class LabEvents {

    private LabEvents() {}

    public record ResultsValidated(UUID orderId, UUID patientId) {}
}
