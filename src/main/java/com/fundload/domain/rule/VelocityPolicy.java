package com.fundload.domain.rule;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.RuleViolation;
import com.fundload.domain.VelocityEvaluation;
import com.fundload.domain.VelocityLimits;
import com.fundload.domain.VelocitySnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class VelocityPolicy {

    private final List<VelocityRule> rules;

    public VelocityPolicy(List<VelocityRule> rules) {
        this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
    }

    public static VelocityPolicy forLimits(VelocityLimits limits) {
        Objects.requireNonNull(limits, "limits");
        return new VelocityPolicy(List.of(
                new DailyAmountRule(limits.dailyAmount()),
                new WeeklyAmountRule(limits.weeklyAmount()),
                new DailyCountRule(limits.dailyCount())));
    }

    public VelocityEvaluation evaluate(LoadRequest request, VelocitySnapshot snapshot) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(snapshot, "snapshot");
        List<RuleViolation> violations = new ArrayList<>();
        for (VelocityRule rule : rules) {
            Optional<RuleViolation> violation = Objects.requireNonNull(rule.evaluate(request, snapshot),
                    "rule result");
            violation.ifPresent(violations::add);
        }
        return new VelocityEvaluation(violations);
    }
}
