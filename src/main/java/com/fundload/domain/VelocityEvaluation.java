package com.fundload.domain;

import java.util.List;
import java.util.Objects;

public record VelocityEvaluation(List<RuleViolation> violations) {

    public VelocityEvaluation {
        violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
    }

    public boolean accepted() {
        return violations.isEmpty();
    }
}
