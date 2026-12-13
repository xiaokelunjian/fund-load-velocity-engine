package com.fundload.domain;

import java.util.Objects;

/** Accepted activity already recorded in the request's UTC day and week. */
public record VelocitySnapshot(Money dailyAmount, Money weeklyAmount, long dailyCount) {

    public VelocitySnapshot {
        Objects.requireNonNull(dailyAmount, "dailyAmount");
        Objects.requireNonNull(weeklyAmount, "weeklyAmount");
        if (dailyAmount.isNegative() || weeklyAmount.isNegative()) {
            throw new IllegalArgumentException("Velocity totals must not be negative");
        }
        if (dailyCount < 0) {
            throw new IllegalArgumentException("dailyCount must not be negative");
        }
    }

    public static VelocitySnapshot empty() {
        return new VelocitySnapshot(Money.zero(), Money.zero(), 0);
    }
}
