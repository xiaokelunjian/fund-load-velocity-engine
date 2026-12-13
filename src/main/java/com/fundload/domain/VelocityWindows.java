package com.fundload.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;

public record VelocityWindows(VelocityWindow day, VelocityWindow week) {

    public VelocityWindows {
        Objects.requireNonNull(day, "day");
        Objects.requireNonNull(week, "week");
    }

    public static VelocityWindows forTimestamp(Instant timestamp) {
        Objects.requireNonNull(timestamp, "timestamp");
        LocalDate utcDate = timestamp.atOffset(ZoneOffset.UTC).toLocalDate();
        LocalDate dayStartDate = utcDate;
        LocalDate weekStartDate = utcDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));

        Instant dayStart = dayStartDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant dayEnd = dayStartDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant weekStart = weekStartDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant weekEnd = weekStartDate.plusWeeks(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return new VelocityWindows(
                new VelocityWindow(dayStart, dayEnd),
                new VelocityWindow(weekStart, weekEnd));
    }
}
