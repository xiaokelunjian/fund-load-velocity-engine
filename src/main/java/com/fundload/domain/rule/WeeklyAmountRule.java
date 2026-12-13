package com.fundload.domain.rule;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.Money;
import com.fundload.domain.RuleViolation;
import com.fundload.domain.VelocitySnapshot;

import java.util.Objects;
import java.util.Optional;

public final class WeeklyAmountRule implements VelocityRule {

    private final Money limit;

    public WeeklyAmountRule(Money limit) {
        this.limit = Objects.requireNonNull(limit, "limit");
        if (limit.isNegative()) {
            throw new IllegalArgumentException("limit must not be negative");
        }
    }

    @Override
    public Optional<RuleViolation> evaluate(LoadRequest request, VelocitySnapshot snapshot) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(snapshot, "snapshot");
        if (request.isZeroAmount()) {
            return Optional.empty();
        }
        Money current = snapshot.weeklyAmount();
        if (current.compareTo(limit) > 0 || request.amount().compareTo(limit.minus(current)) > 0) {
            return Optional.of(RuleViolation.WEEKLY_AMOUNT);
        }
        return Optional.empty();
    }
}
