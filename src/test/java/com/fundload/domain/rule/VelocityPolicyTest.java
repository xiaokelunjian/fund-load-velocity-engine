package com.fundload.domain.rule;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.Money;
import com.fundload.domain.RuleViolation;
import com.fundload.domain.VelocityEvaluation;
import com.fundload.domain.VelocityLimits;
import com.fundload.domain.VelocitySnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityPolicyTest {

    private static final VelocityLimits DEFAULTS = VelocityLimits.defaults();
    private static final VelocityPolicy POLICY = VelocityPolicy.forLimits(DEFAULTS);
    private static final Instant TIME = Instant.parse("2024-05-08T12:00:00Z");

    @Test
    void acceptsBelowAndExactlyAtDailyAndWeeklyAmountLimits() {
        assertAccepted(request("$4999.99"), VelocitySnapshot.empty());
        assertAccepted(request("$5000.00"), VelocitySnapshot.empty());

        VelocitySnapshot weeklyAlmostAtLimit = snapshot("$0.00", "$15000.00", 1);
        assertAccepted(request("$5000.00"), weeklyAlmostAtLimit);
    }

    @Test
    void rejectsDailyAmountOverflow() {
        VelocityEvaluation result = POLICY.evaluate(request("$0.02"), snapshot("$4999.99", "$4999.99", 0));

        assertEquals(List.of(RuleViolation.DAILY_AMOUNT), result.violations());
    }

    @Test
    void rejectsWeeklyAmountIndependentlyOfDailyAmount() {
        VelocityEvaluation result = POLICY.evaluate(request("$0.01"), snapshot("$0.00", "$20000.00", 0));

        assertEquals(List.of(RuleViolation.WEEKLY_AMOUNT), result.violations());
    }

    @Test
    void rejectsTheFourthDailyLoadAndAllowsTheThird() {
        assertAccepted(request("$100.00"), snapshot("$200.00", "$200.00", 2));

        VelocityEvaluation result = POLICY.evaluate(request("$100.00"), snapshot("$300.00", "$300.00", 3));
        assertEquals(List.of(RuleViolation.DAILY_COUNT), result.violations());
    }

    @Test
    void evaluatesEveryRuleAndReturnsViolationsInStableOrder() {
        VelocityEvaluation result = POLICY.evaluate(
                request("$5000.01"), snapshot("$5000.00", "$20000.00", 3));

        assertEquals(List.of(
                RuleViolation.DAILY_AMOUNT,
                RuleViolation.WEEKLY_AMOUNT,
                RuleViolation.DAILY_COUNT), result.violations());
    }

    @Test
    void handlesLargestRepresentableRequestWithoutOverflowingComparisons() {
        VelocityEvaluation result = POLICY.evaluate(
                new LoadRequest("load", "customer", Money.ofCents(Long.MAX_VALUE), TIME),
                VelocitySnapshot.empty());

        assertEquals(List.of(RuleViolation.DAILY_AMOUNT, RuleViolation.WEEKLY_AMOUNT), result.violations());
    }

    @Test
    void zeroAmountDoesNotViolateAmountOrCountRules() {
        VelocityEvaluation result = POLICY.evaluate(
                new LoadRequest("load", "customer", Money.zero(), TIME),
                snapshot("$5000.00", "$20000.00", 3));

        assertTrue(result.accepted());
    }

    @Test
    void allowsCustomNonNegativeThresholdsAndRejectsInvalidCountLimit() {
        VelocityLimits custom = new VelocityLimits(Money.ofCents(0), Money.ofCents(0), 1);
        assertFalse(VelocityPolicy.forLimits(custom).evaluate(request("$0.01"), VelocitySnapshot.empty()).accepted());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new VelocityLimits(Money.zero(), Money.zero(), 0));
    }

    private static LoadRequest request(String amount) {
        return new LoadRequest("load", "customer", Money.parseDollars(amount), TIME);
    }

    private static VelocitySnapshot snapshot(String daily, String weekly, long count) {
        return new VelocitySnapshot(Money.parseDollars(daily), Money.parseDollars(weekly), count);
    }

    private static void assertAccepted(LoadRequest request, VelocitySnapshot snapshot) {
        assertTrue(POLICY.evaluate(request, snapshot).accepted());
    }
}
