package com.medicore.hms.pharmacy;

import com.medicore.hms.clinical.PrescriptionDirectory;
import com.medicore.hms.patient.PatientService.PatientSummary;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request/response shapes of the pharmacy API. */
final class PharmacyApi {

    private PharmacyApi() {}

    record WitnessInput(@NotBlank @Size(max = 100) String username, @NotBlank @Size(max = 200) String password) {}

    record DispenseLineInput(@Min(0) int prescriptionLine, @NotNull UUID itemId, @Min(1) @Max(10000) int quantity,
                             @Size(max = 200) String substitutionReason) {}

    record DispenseRequest(@NotNull UUID prescriptionId, @NotNull UUID storeId, @NotEmpty @Size(max = 20) List<@Valid DispenseLineInput> lines,
                           @Valid WitnessInput witness) {}

    record ReturnRequest(@Min(1) @Max(10000) int quantity, @NotBlank @Size(max = 200) String reason, @Valid WitnessInput witness) {}

    record PendingView(UUID id, PatientSummary patient, String prescriberName, String status, Instant createdAt, int lines) {}

    record DispensedLine(int lineNo, int prescriptionLine, String itemName, String batchNo, LocalDate expiryDate, int quantity, int returned,
                         BigDecimal unitMrp, String substitutionReason) {}

    record DispenseView(UUID id, String dispenseNumber, UUID billId, String pharmacistName, String witnessName, Instant createdAt,
                        List<DispensedLine> lines) {}

    record PrescriptionForDispense(PrescriptionDirectory.Info prescription, PatientSummary patient, Map<Integer, Integer> dispensedSoFar,
                            List<DispenseView> dispenses) {}

    record RegisterEntry(Instant occurredAt, String itemName, String batchNo, String movement, int quantity, int balanceAfter,
                         String referenceType, String reason, String actorName, String witnessName) {}
}

@RestController
@RequestMapping("/api/v1/pharmacy")
@Tag(name = "Pharmacy")
class PharmacyController {

    private final PharmacyService pharmacy;

    PharmacyController(PharmacyService pharmacy) {
        this.pharmacy = pharmacy;
    }

    @GetMapping("/prescriptions")
    @PreAuthorize("hasAuthority('pharmacy.dispense')")
    List<PharmacyApi.PendingView> pending(@RequestParam UUID facilityId) {
        return pharmacy.pending(facilityId);
    }

    @GetMapping("/prescriptions/{id}")
    @PreAuthorize("hasAuthority('pharmacy.dispense')")
    PharmacyApi.PrescriptionForDispense prescription(@PathVariable UUID id) {
        return pharmacy.prescription(id);
    }

    @PostMapping("/dispenses")
    @PreAuthorize("hasAuthority('pharmacy.dispense')")
    @ResponseStatus(HttpStatus.CREATED)
    PharmacyApi.DispenseView dispense(@Valid @RequestBody PharmacyApi.DispenseRequest req) {
        return pharmacy.dispense(req);
    }

    @PostMapping("/dispenses/{id}/lines/{lineNo}/return")
    @PreAuthorize("hasAuthority('pharmacy.return')")
    PharmacyApi.DispenseView returnLine(@PathVariable UUID id, @PathVariable int lineNo, @Valid @RequestBody PharmacyApi.ReturnRequest req) {
        return pharmacy.returnLine(id, lineNo, req);
    }

    @GetMapping("/stores/{storeId}/controlled-register")
    @PreAuthorize("hasAuthority('controlled.read')")
    List<PharmacyApi.RegisterEntry> controlledRegister(@PathVariable UUID storeId) {
        return pharmacy.controlledRegister(storeId);
    }
}
