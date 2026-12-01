package com.medicore.hms.bloodbank;

import java.time.Duration;
import java.util.Set;

/**
 * Blood groups, components and which unit may go to which patient. These are working rules: a blood bank medical officer
 * must confirm them before real use.
 */
final class Blood {

    enum Abo { A, B, AB, O }

    enum Rh { POSITIVE, NEGATIVE }

    enum Component {
        WHOLE_BLOOD(35), PRBC(42), FFP(365), PLATELETS(5), CRYO(365);

        final Duration shelfLife;

        Component(int days) {
            this.shelfLife = Duration.ofDays(days);
        }
    }

    private Blood() {}

    static boolean compatible(Component component, Abo donor, Rh donorRh, Abo patient, Rh patientRh) {
        boolean rhSafe = patientRh == Rh.POSITIVE || donorRh == Rh.NEGATIVE;
        return switch (component) {
            case PRBC -> rhSafe && redCellDonors(patient).contains(donor);
            case WHOLE_BLOOD, PLATELETS -> rhSafe && donor == patient;
            case FFP, CRYO -> plasmaDonors(patient).contains(donor); // plasma carries antibodies, not Rh antigen
        };
    }

    private static Set<Abo> redCellDonors(Abo patient) {
        return switch (patient) {
            case O -> Set.of(Abo.O);
            case A -> Set.of(Abo.A, Abo.O);
            case B -> Set.of(Abo.B, Abo.O);
            case AB -> Set.of(Abo.A, Abo.B, Abo.AB, Abo.O);
        };
    }

    private static Set<Abo> plasmaDonors(Abo patient) {
        return switch (patient) {
            case O -> Set.of(Abo.O, Abo.A, Abo.B, Abo.AB);
            case A -> Set.of(Abo.A, Abo.AB);
            case B -> Set.of(Abo.B, Abo.AB);
            case AB -> Set.of(Abo.AB);
        };
    }

    static String label(String abo, String rh) {
        return abo == null ? null : abo + (rh.equals("POSITIVE") ? "+" : "-");
    }
}
