package com.fundload.persistence;

import com.fundload.application.FundLoadRepository;
import com.fundload.domain.LoadDecision;
import com.fundload.domain.LoadRequest;
import com.fundload.domain.Money;
import com.fundload.domain.VelocitySnapshot;
import com.fundload.domain.VelocityWindow;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

@Repository("jdbcFundLoadRepository")
public class JdbcFundLoadRepository implements FundLoadRepository {

    private static final String EXISTS_SQL = """
            SELECT COUNT(*)
            FROM fund_loads
            WHERE customer_id = :customerId AND load_id = :loadId
            """;

    private static final String SNAPSHOT_SQL = """
            SELECT COALESCE(SUM(amount_cents), 0) AS weekly_amount_cents,
                   COALESCE(SUM(CASE WHEN load_time >= :dayStart AND load_time < :dayEnd
                                     THEN amount_cents ELSE 0 END), 0) AS daily_amount_cents,
                   COALESCE(SUM(CASE WHEN load_time >= :dayStart AND load_time < :dayEnd
                                     THEN 1 ELSE 0 END), 0) AS daily_count
            FROM fund_loads
            WHERE customer_id = :customerId AND accepted = TRUE
              AND load_time >= :weekStart AND load_time < :weekEnd
            """;

    private static final String INSERT_SQL = """
            INSERT INTO fund_loads
                (customer_id, load_id, amount_cents, load_time, accepted, processed_at)
            VALUES
                (:customerId, :loadId, :amountCents, :loadTime, :accepted, :processedAt)
            """;

    private final JdbcClient jdbcClient;

    public JdbcFundLoadRepository(JdbcClient jdbcClient) {
        this.jdbcClient = Objects.requireNonNull(jdbcClient, "jdbcClient");
    }

    @Override
    public boolean exists(String customerId, String loadId) {
        Long count = jdbcClient.sql(EXISTS_SQL)
                .param("customerId", customerId)
                .param("loadId", loadId)
                .query(Long.class)
                .single();
        return count > 0;
    }

    @Override
    public VelocitySnapshot snapshot(String customerId, VelocityWindow day, VelocityWindow week) {
        return jdbcClient.sql(SNAPSHOT_SQL)
                .param("customerId", customerId)
                .param("dayStart", asUtcOffsetDateTime(day.startInclusive()))
                .param("dayEnd", asUtcOffsetDateTime(day.endExclusive()))
                .param("weekStart", asUtcOffsetDateTime(week.startInclusive()))
                .param("weekEnd", asUtcOffsetDateTime(week.endExclusive()))
                .query((rs, rowNum) -> new VelocitySnapshot(
                        Money.ofCents(exactLong(rs.getBigDecimal("daily_amount_cents"))),
                        Money.ofCents(exactLong(rs.getBigDecimal("weekly_amount_cents"))),
                        rs.getLong("daily_count")))
                .single();
    }

    @Override
    public void insert(LoadRequest request, LoadDecision decision, Instant processedAt) {
        int rows = jdbcClient.sql(INSERT_SQL)
                .param("customerId", request.customerId())
                .param("loadId", request.id())
                .param("amountCents", request.amount().cents())
                .param("loadTime", asUtcOffsetDateTime(request.time()))
                .param("accepted", decision.accepted())
                .param("processedAt", asUtcOffsetDateTime(processedAt))
                .update();
        if (rows != 1) {
            throw new IllegalStateException("Expected one fund load row to be inserted, got " + rows);
        }
    }

    private static long exactLong(BigDecimal value) {
        return Objects.requireNonNull(value, "aggregate result").longValueExact();
    }

    private static OffsetDateTime asUtcOffsetDateTime(Instant instant) {
        return Objects.requireNonNull(instant, "instant").atOffset(ZoneOffset.UTC);
    }
}
