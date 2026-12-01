package com.medicore.hms.payroll;

import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.workforce.StaffDirectory;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
class PayrollRules {

    private final StaffDirectory staff;

    PayrollRules(StaffDirectory staff) {
        this.staff = staff;
    }

    /** The staff record of the signed-in user. */
    Optional<UUID> own() {
        return CurrentUser.id().flatMap(staff::forUser).map(StaffDirectory.StaffSummary::id);
    }

    boolean isOwn(UUID staffId) {
        return own().map(staffId::equals).orElse(false);
    }
}
