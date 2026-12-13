package com.fundload.domain.rule;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.RuleViolation;
import com.fundload.domain.VelocitySnapshot;

import java.util.Objects;
import java.util.Optional;

public final class DailyCountRule implements VelocityRule {

    private final long limit;

    public DailyCountRule(long limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        this.limit = limit;
    }

    @Override
    public Optional<RuleViolation> evaluate(LoadRequest request, VelocitySnapshot snapshot) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(snapshot, "snapshot");
        if (request.isZeroAmount()) {
            return Optional.empty();
        }
        return snapshot.dailyCount() >= limit
                ? Optional.of(RuleViolation.DAILY_COUNT)
                : Optional.empty();
    }
}
