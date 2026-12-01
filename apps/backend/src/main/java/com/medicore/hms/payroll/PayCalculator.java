package com.medicore.hms.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** The pay arithmetic: two decimals, half up, on each line. */
final class PayCalculator {

    /** One part of a salary structure. @param kind EARNING or DEDUCTION; @param calc FIXED or PERCENT of basic */
    record SalaryPart(String name, String kind, String calc, BigDecimal value) {}

    record PayLine(String name, String kind, BigDecimal amount) {}

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private PayCalculator() {}

    /**
     * Basic and fixed earnings are for a full month and are reduced to the paid days. Percentages are of the reduced basic.
     * Fixed deductions are not reduced.
     */
    static List<PayLine> lines(BigDecimal basic, List<SalaryPart> parts, BigDecimal paidDays, int calendarDays) {
        BigDecimal days = BigDecimal.valueOf(calendarDays);
        BigDecimal earnedBasic = reduce(basic, paidDays, days);
        List<PayLine> out = new ArrayList<>();
        out.add(new PayLine("Basic", "EARNING", earnedBasic));
        for (SalaryPart part : parts) {
            BigDecimal amount = part.calc().equals("PERCENT")
                    ? earnedBasic.multiply(part.value()).divide(HUNDRED, 2, RoundingMode.HALF_UP)
                    : part.kind().equals("EARNING") ? reduce(part.value(), paidDays, days) : part.value().setScale(2, RoundingMode.HALF_UP);
            out.add(new PayLine(part.name(), part.kind(), amount));
        }
        return out;
    }

    private static BigDecimal reduce(BigDecimal full, BigDecimal paidDays, BigDecimal calendarDays) {
        return full.multiply(paidDays).divide(calendarDays, 2, RoundingMode.HALF_UP);
    }
}
