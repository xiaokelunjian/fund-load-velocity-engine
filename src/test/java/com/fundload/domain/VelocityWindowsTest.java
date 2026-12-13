package com.fundload.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityWindowsTest {

    @Test
    void resolvesOffsetTimestampToUtcCalendarDay() {
        VelocityWindows windows = VelocityWindows.forTimestamp(Instant.parse("2024-01-01T00:30:00+02:00"));

        assertEquals(Instant.parse("2023-12-31T00:00:00Z"), windows.day().startInclusive());
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), windows.day().endExclusive());
        assertTrue(windows.day().contains(Instant.parse("2023-12-31T23:59:59.999999999Z")));
        assertFalse(windows.day().contains(Instant.parse("2024-01-01T00:00:00Z")));
    }

    @Test
    void weeksStartOnMondayAndIncludeSundayButNotFollowingMonday() {
        VelocityWindows windows = VelocityWindows.forTimestamp(Instant.parse("2024-03-31T23:59:59Z"));

        assertEquals(Instant.parse("2024-03-25T00:00:00Z"), windows.week().startInclusive());
        assertEquals(Instant.parse("2024-04-01T00:00:00Z"), windows.week().endExclusive());
        assertTrue(windows.week().contains(Instant.parse("2024-03-31T23:59:59.999999999Z")));
        assertFalse(windows.week().contains(Instant.parse("2024-04-01T00:00:00Z")));
    }

    @Test
    void handlesLeapDayAndYearBoundary() {
        VelocityWindows leapDay = VelocityWindows.forTimestamp(Instant.parse("2024-02-29T12:00:00Z"));
        assertEquals(Instant.parse("2024-02-29T00:00:00Z"), leapDay.day().startInclusive());
        assertEquals(Instant.parse("2024-03-01T00:00:00Z"), leapDay.day().endExclusive());

        VelocityWindows newYear = VelocityWindows.forTimestamp(Instant.parse("2021-01-01T00:00:00Z"));
        assertEquals(Instant.parse("2020-12-28T00:00:00Z"), newYear.week().startInclusive());
        assertEquals(Instant.parse("2021-01-04T00:00:00Z"), newYear.week().endExclusive());
    }

    @Test
    void mondayAtUtcMidnightBeginsANewWeek() {
        VelocityWindows windows = VelocityWindows.forTimestamp(Instant.parse("2024-04-01T00:00:00Z"));
        assertEquals(Instant.parse("2024-04-01T00:00:00Z"), windows.week().startInclusive());
        assertEquals(Instant.parse("2024-04-08T00:00:00Z"), windows.week().endExclusive());
    }
}
