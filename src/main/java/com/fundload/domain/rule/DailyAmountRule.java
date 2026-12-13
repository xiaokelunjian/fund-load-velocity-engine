package com.fundload.domain.rule;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.Money;
import com.fundload.domain.RuleViolation;
import com.fundload.domain.VelocitySnapshot;

import java.util.Objects;
import java.util.Optional;

public final class DailyAmountRule implements VelocityRule {

    private final Money limit;

    public DailyAmountRule(Money limit) {
        this.limit = requireNonNegative(limit, "limit");
    }

    @Override
    public Optional<RuleViolation> evaluate(LoadRequest request, VelocitySnapshot snapshot) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(snapshot, "snapshot");
        if (request.isZeroAmount()) {
            return Optional.empty();
        }
        Money current = snapshot.dailyAmount();
        if (current.compareTo(limit) > 0 || request.amount().compareTo(limit.minus(current)) > 0) {
            return Optional.of(RuleViolation.DAILY_AMOUNT);
        }
        return Optional.empty();
    }

    private static Money requireNonNegative(Money value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isNegative()) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
        return value;
    }
}
