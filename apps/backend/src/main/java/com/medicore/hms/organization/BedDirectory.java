package com.medicore.hms.organization;

import com.medicore.hms.platform.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/** What the admission workflow may do with beds. It alone sets and releases OCCUPIED. */
@Service
public class BedDirectory {

    public record BedPlace(UUID bedId, String bedCode, String wardName, UUID facilityId) {}

    /** What a night in the bed's ward costs; dailyRate is null while the ward is not priced. */
    public record NightRate(UUID wardId, String wardName, BigDecimal dailyRate, BigDecimal gstRate) {}

    @Transactional(readOnly = true)
    public NightRate nightRate(UUID bedId) {
        Ward ward = wards.findById(bed(bedId).wardId).orElseThrow(() -> ApiException.notFound("Ward"));
        return new NightRate(ward.getId(), ward.name, ward.dailyRate, ward.gstRate);
    }

    private final BedRepository beds;
    private final WardRepository wards;

    BedDirectory(BedRepository beds, WardRepository wards) {
        this.beds = beds;
        this.wards = wards;
    }

    @Transactional(readOnly = true)
    public BedPlace place(UUID bedId) {
        Bed bed = bed(bedId);
        Ward ward = wards.findById(bed.wardId).orElseThrow(() -> ApiException.notFound("Ward"));
        return new BedPlace(bed.getId(), bed.code, ward.name, ward.facilityId);
    }

    /** Joins the caller's transaction; the version column makes two admissions into one bed fail safely. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void occupy(UUID bedId) {
        Bed bed = bed(bedId);
        if (bed.status != Bed.Status.AVAILABLE && bed.status != Bed.Status.RESERVED) {
            throw new ApiException(HttpStatus.CONFLICT, "BED_UNAVAILABLE", "Bed " + bed.code + " is " + bed.status.name().toLowerCase());
        }
        bed.status = Bed.Status.OCCUPIED;
        beds.saveAndFlush(bed);
    }

    /** A vacated bed goes to housekeeping before it can be used again. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(UUID bedId) {
        bed(bedId).status = Bed.Status.CLEANING;
    }

    /** Housekeeping finished: a bed still waiting for cleaning can be used again. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cleaned(UUID bedId) {
        Bed bed = bed(bedId);
        if (bed.status == Bed.Status.CLEANING) {
            bed.status = Bed.Status.AVAILABLE;
            beds.saveAndFlush(bed);
        }
    }

    private Bed bed(UUID id) {
        return beds.findById(id).orElseThrow(() -> ApiException.notFound("Bed"));
    }
}
