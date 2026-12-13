package com.fundload.domain;

import java.util.Objects;

public record VelocityLimits(Money dailyAmount, Money weeklyAmount, long dailyCount) {

    public VelocityLimits {
        Objects.requireNonNull(dailyAmount, "dailyAmount");
        Objects.requireNonNull(weeklyAmount, "weeklyAmount");
        if (dailyAmount.isNegative() || weeklyAmount.isNegative()) {
            throw new IllegalArgumentException("Amount limits must not be negative");
        }
        if (dailyCount <= 0) {
            throw new IllegalArgumentException("dailyCount limit must be positive");
        }
    }

    public static VelocityLimits defaults() {
        return new VelocityLimits(Money.ofCents(500_000), Money.ofCents(2_000_000), 3);
    }
}
