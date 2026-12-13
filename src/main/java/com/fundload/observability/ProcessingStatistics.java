package com.fundload.observability;

import com.fundload.application.ProcessingResult;
import com.fundload.domain.RuleViolation;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

public final class ProcessingStatistics {

    private final long startedAtNanos = System.nanoTime();
    private final LongAdder received = new LongAdder();
    private final LongAdder accepted = new LongAdder();
    private final LongAdder declined = new LongAdder();
    private final LongAdder duplicates = new LongAdder();
    private final LongAdder ignoredZero = new LongAdder();
    private final LongAdder invalid = new LongAdder();
    private final LongAdder processingFailures = new LongAdder();
    private final LongAdder outputFailures = new LongAdder();
    private final Map<RuleViolation, LongAdder> violations = new EnumMap<>(RuleViolation.class);

    public ProcessingStatistics() {
        for (RuleViolation violation : RuleViolation.values()) {
            violations.put(violation, new LongAdder());
        }
    }

    public void recordReceived() {
        received.increment();
    }

    public void recordInvalid() {
        invalid.increment();
    }

    public void recordProcessingFailure() {
        processingFailures.increment();
    }

    public void recordOutputFailure() {
        outputFailures.increment();
    }

    public void recordResult(ProcessingResult result) {
        switch (result.outcome()) {
            case ACCEPTED -> accepted.increment();
            case DECLINED -> declined.increment();
            case DUPLICATE -> duplicates.increment();
            case IGNORED_ZERO -> ignoredZero.increment();
        }
        for (RuleViolation violation : result.violations()) {
            violations.get(violation).increment();
        }
    }

    public String summary(String status, int queueDepthHighWater, int maximumInFlight) {
        long elapsedNanos = Math.max(1, System.nanoTime() - startedAtNanos);
        double seconds = elapsedNanos / 1_000_000_000.0;
        double throughput = received.sum() / seconds;
        return String.format(Locale.ROOT,
                "SUMMARY status=%s received=%d accepted=%d declined=%d duplicates=%d ignored_zero=%d invalid=%d "
                        + "processing_failures=%d output_failures=%d duration_ms=%d "
                        + "throughput_records_per_second=%.2f queue_depth_high_water=%d max_in_flight_observed=%d "
                        + "violations_daily_amount=%d violations_weekly_amount=%d violations_daily_count=%d",
                status,
                received.sum(), accepted.sum(), declined.sum(), duplicates.sum(), ignoredZero.sum(), invalid.sum(),
                processingFailures.sum(), outputFailures.sum(), elapsedNanos / 1_000_000, throughput,
                queueDepthHighWater, maximumInFlight,
                violations.get(RuleViolation.DAILY_AMOUNT).sum(),
                violations.get(RuleViolation.WEEKLY_AMOUNT).sum(),
                violations.get(RuleViolation.DAILY_COUNT).sum());
    }
}
