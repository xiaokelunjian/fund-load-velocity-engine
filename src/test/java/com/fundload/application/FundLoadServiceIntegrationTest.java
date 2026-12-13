package com.fundload.application;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.Money;
import com.fundload.domain.RuleViolation;
import com.fundload.domain.VelocityLimits;
import com.fundload.domain.VelocitySnapshot;
import com.fundload.domain.VelocityWindow;
import com.fundload.processing.OrderedProcessingPipeline;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.beans.factory.annotation.Qualifier;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@Import(FundLoadServiceIntegrationTest.FailureInjectionConfiguration.class)
class FundLoadServiceIntegrationTest {

    @Autowired
    private FundLoadService service;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private VelocityLimits limits;

    @Autowired
    private FailureInjectingRepository failureInjectingRepository;

    @BeforeEach
    void clearRows() {
        jdbcClient.sql("DELETE FROM fund_loads").update();
        failureInjectingRepository.disableFailure();
    }

    @Test
    void usesConfiguredDefaultsAndMigratesTheIndexedSchema() {
        assertEquals(VelocityLimits.defaults(), limits);
        assertEquals(1L, scalarLong("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES
                WHERE INDEX_NAME = 'IDX_FUND_LOADS_VELOCITY'
                """));
        assertEquals(1L, scalarLong("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                WHERE TABLE_NAME = 'FUND_LOADS'
                """));
    }

    @Test
    void persistsAcceptedAndDeclinedDecisionsButOnlyAcceptedRowsAffectSnapshots() {
        ProcessingResult accepted = process("c1", "accepted", "$4999.99", "2024-05-08T10:00:00Z");
        ProcessingResult declined = process("c1", "too-large", "$2000.00", "2024-05-08T11:00:00Z");

        assertEquals(ProcessingResult.Outcome.ACCEPTED, accepted.outcome());
        assertEquals(ProcessingResult.Outcome.DECLINED, declined.outcome());
        assertEquals(2L, scalarLong("SELECT COUNT(*) FROM fund_loads WHERE customer_id = 'c1'"));
        assertEquals(1L, scalarLong("SELECT COUNT(*) FROM fund_loads WHERE customer_id = 'c1' AND accepted = TRUE"));

        VelocityWindow day = window("2024-05-08T00:00:00Z", "2024-05-09T00:00:00Z");
        VelocityWindow week = window("2024-05-06T00:00:00Z", "2024-05-13T00:00:00Z");
        VelocitySnapshot snapshot = new com.fundload.persistence.JdbcFundLoadRepository(jdbcClient)
                .snapshot("c1", day, week);
        assertEquals(Money.parseDollars("$4999.99"), snapshot.dailyAmount());
        assertEquals(Money.parseDollars("$4999.99"), snapshot.weeklyAmount());
        assertEquals(1L, snapshot.dailyCount());
    }

    @Test
    void declinedAttemptDoesNotConsumeAmountCapacity() {
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "first", "$4999.99", "2024-05-08T10:00:00Z").outcome());
        assertEquals(ProcessingResult.Outcome.DECLINED,
                process("c1", "declined", "$2000.00", "2024-05-08T11:00:00Z").outcome());
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "fits-after-decline", "$0.01", "2024-05-08T12:00:00Z").outcome());
    }

    @Test
    void acceptedAndDeclinedDuplicatesAreNoOpsEvenWithChangedPayloads() {
        process("c1", "accepted", "$100.00", "2024-05-08T10:00:00Z");
        ProcessingResult acceptedDuplicate = process("c1", "accepted", "$4900.00", "2024-05-09T10:00:00Z");
        assertEquals(ProcessingResult.Outcome.DUPLICATE, acceptedDuplicate.outcome());

        process("c1", "declined", "$6000.00", "2024-05-08T11:00:00Z");
        ProcessingResult declinedDuplicate = process("c1", "declined", "$1.00", "2024-05-09T11:00:00Z");
        assertEquals(ProcessingResult.Outcome.DUPLICATE, declinedDuplicate.outcome());

        assertEquals(2L, scalarLong("SELECT COUNT(*) FROM fund_loads WHERE customer_id = 'c1'"));
        assertEquals(10_000L, scalarLong("SELECT amount_cents FROM fund_loads WHERE customer_id = 'c1' AND load_id = 'accepted'"));
        assertFalse(scalarBoolean("SELECT accepted FROM fund_loads WHERE customer_id = 'c1' AND load_id = 'declined'"));
    }

    @Test
    void sameLoadIdBelongsToDifferentCustomerIdentities() {
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("customer-a", "same-id", "$1.00", "2024-05-08T10:00:00Z").outcome());
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("customer-b", "same-id", "$1.00", "2024-05-08T10:00:00Z").outcome());
        assertEquals(2L, scalarLong("SELECT COUNT(*) FROM fund_loads WHERE load_id = 'same-id'"));
    }

    @Test
    void zeroAmountsDoNotPersistOrReserveAnId() {
        assertEquals(ProcessingResult.Outcome.IGNORED_ZERO,
                process("c1", "zero-then-positive", "$0.00", "2024-05-08T10:00:00Z").outcome());
        assertEquals(0L, scalarLong("SELECT COUNT(*) FROM fund_loads"));
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "zero-then-positive", "$1.00", "2024-05-08T10:01:00Z").outcome());
        assertEquals(ProcessingResult.Outcome.IGNORED_ZERO,
                process("c1", "zero-then-positive", "$0.00", "2024-05-08T10:02:00Z").outcome());
        assertEquals(1L, scalarLong("SELECT COUNT(*) FROM fund_loads"));
    }

    @Test
    void utcDayAndMondayWeekBoundariesDetermineAggregateWindows() {
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "sunday", "$5000.00", "2024-03-31T23:59:59.999999999Z").outcome());
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "monday", "$5000.00", "2024-04-01T00:00:00Z").outcome());

        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c2", "before-midnight", "$5000.00", "2024-04-02T23:59:59.999999999Z").outcome());
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c2", "at-midnight", "$5000.00", "2024-04-03T00:00:00Z").outcome());
        assertEquals(2L, scalarLong("SELECT COUNT(*) FROM fund_loads WHERE customer_id = 'c2' AND accepted = TRUE"));
    }

    @Test
    void weeklySnapshotIncludesEarlierDaysAndCanRejectOnWeeklyLimitAlone() {
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "monday", "$5000.00", "2024-04-01T12:00:00Z").outcome());
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "tuesday", "$5000.00", "2024-04-02T12:00:00Z").outcome());
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "wednesday", "$5000.00", "2024-04-03T12:00:00Z").outcome());
        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "thursday", "$5000.00", "2024-04-04T12:00:00Z").outcome());

        ProcessingResult friday = process("c1", "friday", "$0.01", "2024-04-05T12:00:00Z");
        assertEquals(ProcessingResult.Outcome.DECLINED, friday.outcome());
        assertEquals(List.of(RuleViolation.WEEKLY_AMOUNT), friday.violations());
    }

    @Test
    void primaryKeyEnforcesCompositeCustomerAndLoadIdentity() {
        process("c1", "id", "$1.00", "2024-05-08T10:00:00Z");
        assertThrows(DataAccessException.class, () -> jdbcClient.sql("""
                INSERT INTO fund_loads
                    (customer_id, load_id, amount_cents, load_time, accepted, processed_at)
                VALUES ('c1', 'id', 100, TIMESTAMP WITH TIME ZONE '2024-05-08 10:00:00+00:00', TRUE,
                        TIMESTAMP WITH TIME ZONE '2024-05-08 10:00:00+00:00')
                """).update());
    }

    @Test
    void partitionedConcurrentSubmissionCannotExceedSameCustomerLimits() {
        List<ProcessingResult> results = new CopyOnWriteArrayList<>();
        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                service, 4, 8, (sequence, result) -> results.add(result))) {
            for (int i = 0; i < 10; i++) {
                pipeline.submit(i + 1L, new LoadRequest("load-" + i, "same-customer",
                        Money.parseDollars("$100.00"), Instant.parse("2024-05-08T10:00:00Z").plusSeconds(i)));
            }
            pipeline.finish();
        }

        assertEquals(3, results.stream().filter(result -> result.outcome() == ProcessingResult.Outcome.ACCEPTED).count());
        assertEquals(7, results.stream().filter(result -> result.outcome() == ProcessingResult.Outcome.DECLINED).count());
        assertEquals(3L, scalarLong("SELECT COUNT(*) FROM fund_loads WHERE customer_id = 'same-customer' AND accepted = TRUE"));
    }

    @Test
    void persistenceFailureAfterInsertRollsBackTheDecisionAndIdentity() {
        failureInjectingRepository.failOnceAfterInsert();

        assertThrows(IllegalStateException.class,
                () -> process("c1", "retryable", "$100.00", "2024-05-08T10:00:00Z"));
        assertEquals(0L, scalarLong("SELECT COUNT(*) FROM fund_loads WHERE customer_id = 'c1'"));

        assertEquals(ProcessingResult.Outcome.ACCEPTED,
                process("c1", "retryable", "$100.00", "2024-05-08T10:00:00Z").outcome());
    }

    private ProcessingResult process(String customerId, String id, String amount, String time) {
        return service.process(new LoadRequest(id, customerId, Money.parseDollars(amount), Instant.parse(time)));
    }

    private long scalarLong(String sql) {
        return jdbcClient.sql(sql).query(Long.class).single();
    }

    private boolean scalarBoolean(String sql) {
        return jdbcClient.sql(sql).query(Boolean.class).single();
    }

    private static VelocityWindow window(String start, String end) {
        return new VelocityWindow(Instant.parse(start), Instant.parse(end));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FailureInjectionConfiguration {
        @Bean
        @Primary
        FailureInjectingRepository failureInjectingRepository(
                @Qualifier("jdbcFundLoadRepository") FundLoadRepository delegate) {
            return new FailureInjectingRepository(delegate);
        }
    }

    static class FailureInjectingRepository implements FundLoadRepository {
        private final FundLoadRepository delegate;
        private final AtomicBoolean failAfterInsert = new AtomicBoolean();

        FailureInjectingRepository(FundLoadRepository delegate) {
            this.delegate = delegate;
        }

        void failOnceAfterInsert() {
            failAfterInsert.set(true);
        }

        void disableFailure() {
            failAfterInsert.set(false);
        }

        @Override
        public boolean exists(String customerId, String loadId) {
            return delegate.exists(customerId, loadId);
        }

        @Override
        public VelocitySnapshot snapshot(String customerId, VelocityWindow day, VelocityWindow week) {
            return delegate.snapshot(customerId, day, week);
        }

        @Override
        public void insert(com.fundload.domain.LoadRequest request,
                           com.fundload.domain.LoadDecision decision, Instant processedAt) {
            delegate.insert(request, decision, processedAt);
            if (failAfterInsert.compareAndSet(true, false)) {
                throw new IllegalStateException("Injected failure after insert");
            }
        }
    }
}
