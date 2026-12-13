package com.fundload.application;

import com.fundload.domain.LoadDecision;
import com.fundload.domain.LoadRequest;
import com.fundload.domain.VelocityEvaluation;
import com.fundload.domain.VelocitySnapshot;
import com.fundload.domain.VelocityWindows;
import com.fundload.domain.rule.VelocityPolicy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Objects;

@Service
public class TransactionalFundLoadProcessor {

    private final FundLoadRepository repository;
    private final VelocityPolicy policy;
    private final Clock clock;

    public TransactionalFundLoadProcessor(FundLoadRepository repository, VelocityPolicy policy, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Transactional
    public ProcessingResult processPositive(LoadRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.isZeroAmount()) {
            throw new IllegalArgumentException("Zero-value requests must bypass persistence processing");
        }

        if (repository.exists(request.customerId(), request.id())) {
            return ProcessingResult.duplicate();
        }

        VelocityWindows windows = VelocityWindows.forTimestamp(request.time());
        VelocitySnapshot snapshot = repository.snapshot(request.customerId(), windows.day(), windows.week());
        VelocityEvaluation evaluation = policy.evaluate(request, snapshot);
        LoadDecision decision = new LoadDecision(request.id(), request.customerId(), evaluation.accepted());
        repository.insert(request, decision, clock.instant());
        return ProcessingResult.decision(decision, evaluation.violations());
    }
}
