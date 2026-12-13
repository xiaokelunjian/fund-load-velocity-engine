package com.fundload.application;

import com.fundload.domain.LoadDecision;
import com.fundload.domain.RuleViolation;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record ProcessingResult(Outcome outcome, Optional<LoadDecision> decision,
                               List<RuleViolation> violations) {

    public enum Outcome {
        ACCEPTED,
        DECLINED,
        DUPLICATE,
        IGNORED_ZERO
    }

    public ProcessingResult {
        Objects.requireNonNull(outcome, "outcome");
        decision = Objects.requireNonNull(decision, "decision");
        violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        boolean hasDecision = decision.isPresent();
        if ((outcome == Outcome.ACCEPTED || outcome == Outcome.DECLINED) != hasDecision) {
            throw new IllegalArgumentException("Only completed positive requests have a decision");
        }
        if (outcome == Outcome.ACCEPTED && !violations.isEmpty()) {
            throw new IllegalArgumentException("Accepted requests cannot have rule violations");
        }
        if (outcome == Outcome.DECLINED && violations.isEmpty()) {
            throw new IllegalArgumentException("Declined requests require at least one rule violation");
        }
        if ((outcome == Outcome.DUPLICATE || outcome == Outcome.IGNORED_ZERO) && !violations.isEmpty()) {
            throw new IllegalArgumentException("Skipped requests cannot have rule violations");
        }
    }

    public static ProcessingResult decision(LoadDecision decision, List<RuleViolation> violations) {
        Objects.requireNonNull(decision, "decision");
        return new ProcessingResult(decision.accepted() ? Outcome.ACCEPTED : Outcome.DECLINED,
                Optional.of(decision), violations);
    }

    public static ProcessingResult duplicate() {
        return new ProcessingResult(Outcome.DUPLICATE, Optional.empty(), List.of());
    }

    public static ProcessingResult ignoredZero() {
        return new ProcessingResult(Outcome.IGNORED_ZERO, Optional.empty(), List.of());
    }
}
