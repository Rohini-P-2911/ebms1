package com.ebms;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure billing rules (no Spring, no database) so they are easy to read and test.
 *
 *  - Free units (default 200) are not charged. Only the EXTRA units are charged:
 *        electricity = (units - freeUnits) x extraRate          e.g. 250 units -> 50 x rate
 *  - After the due date an unpaid bill gets a late fine (fixed amount or % of the bill).
 *  - GST is calculated on (electricity + fine):
 *        gst = (electricity + fine) x gst% / 100                e.g. (250 + 50) x 18% = 54
 *  - total payable = electricity + fine + GST                    e.g. 250 + 50 + 54 = 354
 */
public final class Billing {
    private Billing() {}

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** Default admin settings (used the first time the app starts). */
    public static final Map<String, String> DEFAULT_SETTINGS = new LinkedHashMap<>();
    static {
        DEFAULT_SETTINGS.put("free_units", "200");     // free units per month
        DEFAULT_SETTINGS.put("extra_rate", "5.00");    // Rs. per extra unit
        DEFAULT_SETTINGS.put("gst_percent", "18");     // demo GST %
        DEFAULT_SETTINGS.put("billing_day", "1");      // bill date = this day of the billing month
        DEFAULT_SETTINGS.put("due_days", "14");        // last date = bill date + this many days (Dec 1 -> Dec 15)
        DEFAULT_SETTINGS.put("fine_type", "FIXED");    // FIXED amount or PERCENT of the bill
        DEFAULT_SETTINGS.put("fine_value", "50");      // Rs. 50 fixed (or % when PERCENT)
    }

    public record Amounts(BigDecimal electricity, BigDecimal fine, BigDecimal gst, BigDecimal total,
                          boolean overdue, long daysOverdue) {}

    static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }

    public static int extraUnits(int units, int freeUnits) {
        return Math.max(0, units - Math.max(0, freeUnits));
    }

    public static BigDecimal electricity(int units, int freeUnits, BigDecimal ratePerUnit) {
        return money(ratePerUnit.multiply(BigDecimal.valueOf(extraUnits(units, freeUnits))));
    }

    /** Fine + GST + total for a bill, as on {@code today}. A free bill (Rs.0) never gets a fine. */
    public static Amounts amounts(BigDecimal electricity, BigDecimal gstPercent, LocalDate due,
                                  LocalDate today, String fineType, BigDecimal fineValue) {
        BigDecimal elec = money(electricity);
        boolean overdue = elec.signum() > 0 && due != null && today.isAfter(due);   // fine starts the day AFTER the due date
        long days = overdue ? ChronoUnit.DAYS.between(due, today) : 0;
        BigDecimal fine = BigDecimal.ZERO;
        if (overdue) {
            fine = "PERCENT".equalsIgnoreCase(fineType)
                    ? elec.multiply(fineValue).divide(HUNDRED, 4, RoundingMode.HALF_UP)
                    : fineValue;
        }
        fine = money(fine);
        BigDecimal gst = money(elec.add(fine).multiply(gstPercent).divide(HUNDRED, 4, RoundingMode.HALF_UP));
        return new Amounts(elec, fine, gst, money(elec.add(fine).add(gst)), overdue, days);
    }
}
