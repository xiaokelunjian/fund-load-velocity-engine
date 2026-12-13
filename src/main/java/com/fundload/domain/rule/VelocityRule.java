package com.fundload.domain.rule;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.RuleViolation;
import com.fundload.domain.VelocitySnapshot;

import java.util.Optional;

@FunctionalInterface
public interface VelocityRule {
    Optional<RuleViolation> evaluate(LoadRequest request, VelocitySnapshot snapshot);
}
