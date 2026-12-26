package com.roomscanner.pp.search.query;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** The nights from check-in up to, but not including, the check-out day. */
public record Stay(LocalDate checkIn, LocalDate checkOut) {

    /** Longest stay PP answers (PP contract D25), the same as for a quote. */
    static final int MAX_NIGHTS = 30;

    private static final int LAST_YEAR = 9999; // PostgreSQL refuses dates far in the future

    /** @throws IllegalArgumentException if the dates are missing or wrong (maps to VALIDATION_ERROR) */
    public Stay {
        if (checkIn == null || checkOut == null || !checkOut.isAfter(checkIn)
                || ChronoUnit.DAYS.between(checkIn, checkOut) > MAX_NIGHTS
                || checkIn.getYear() < 1 || checkOut.getYear() > LAST_YEAR) {
            throw new IllegalArgumentException("checkOut must be 1 to " + MAX_NIGHTS + " nights after checkIn");
        }
    }

    LocalDate lastNight() {
        return checkOut.minusDays(1);
    }
}
