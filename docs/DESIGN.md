# Fund Load Velocity Engine — Technical Design

Status: agreed implementation baseline, 2026-12-13. SPEC.md controls behavior. The verification notes below record only the build and tests actually run so far; they are not a claim of overall completion.

## 1. Architecture and scope

Single-process, single-module Spring Boot CLI. Use package-based layering and dependency inversion only where useful. A future REST or event adapter can reuse the application service but must establish its own ordering and concurrency guarantees. Do not implement those adapters now.

```mermaid
flowchart TD
  C[Picocli / JSONL adapter] --> P[Bounded processing pipeline]
  P --> E[Customer-keyed FIFO executors]
  E --> S[Transactional fund load service]
  S --> V[Velocity policy / rules]
  S --> R[Repository contract]
  R -. implemented by .-> J[Spring JDBC]
  J --> H[(H2)]
  E --> F[Ordered futures]
  F --> W[JSONL writer]
```

## 2. ADR-001/002/003: Database, persistence, aggregation

Use embedded H2 in-memory, Spring JDBC JdbcClient and Flyway. No ORM. H2 meets the assignment preference without external services. Spring handles JDBC connections, parameter binding, exceptions and transaction demarcation. Keep SQL explicit and confined to repository implementation. A future PostgreSQL migration needs database-specific SQL, locking, isolation and integration verification; do not claim drop-in equivalence.

Single transaction history table, query-time aggregation rather than materialized daily/weekly counters. For the default rules a customer has at most three accepted loads per day and 21 per week. A suitable index limits the matching accepted-row range irrespective of total historical row count. Index traversal, cache and I/O still depend on database size. This is a theoretical workload argument, not measured performance. Revisit if limits, workload, retention or latency goals change. A single source of truth reduces write amplification and reconciliation complexity.

### Schema baseline

```sql
CREATE TABLE fund_loads (
    customer_id VARCHAR NOT NULL,
    load_id VARCHAR NOT NULL,
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    load_time TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    accepted BOOLEAN NOT NULL,
    processed_at TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (customer_id, load_id)
);
CREATE INDEX idx_fund_loads_velocity
    ON fund_loads (customer_id, accepted, load_time);
```

Use Flyway migration V1; verify actual H2 DDL and timestamp mapping. Choose documented identifier bounds only if justified; do not truncate IDs. Preserve full normalized positive request fields and decision, not necessarily raw JSON bytes. Zero and duplicate requests have no row. Decline reasons are available for metrics; separate persisted reasons are deferred. Database lifetime spans the entire run; do not accidentally recreate it between connections. H2 process termination loses state.

Implementation verification: Flyway V1 has been applied successfully on Boot-managed H2 2.5.252. The database-backed tests verify the table, velocity index, timestamp window queries, exact aggregate conversion, uniqueness and transaction rollback. Flyway still emits a non-fatal warning that H2 2.5.252 is newer than its verified H2 2.3.232. Keep Boot-managed versions unless later migration tests expose an incompatibility; this warning is not itself evidence of a failure.

### Aggregate snapshot

Compute UTC day start, next day start, week start, next week start using Java time. Query accepted records in current week, with conditional aggregation for day totals and count:

```sql
SELECT COALESCE(SUM(amount_cents), 0) AS weekly_total,
       COALESCE(SUM(CASE WHEN load_time >= :dayStart
                         AND load_time < :dayEnd
                        THEN amount_cents ELSE 0 END), 0) AS daily_total,
       COUNT(CASE WHEN load_time >= :dayStart
                   AND load_time < :dayEnd THEN 1 END) AS daily_count
FROM fund_loads
WHERE customer_id = :customerId AND accepted = TRUE
  AND load_time >= :weekStart AND load_time < :weekEnd;
```

Use exact conversion of SQL aggregates into long, not unchecked narrowing. Use UTC OffsetDateTime or another verified JDBC mapping that preserves timestamp precision. Check EXPLAIN and integration tests; don't assert index usage without evidence. No need for a materialized aggregate table or cache.

## 3. ADR-004/012/013: Concurrency, ordering and backpressure

Default `worker-count: 1`; configurable fixed N >= 1. Partition by `Math.floorMod(customerId.hashCode(), N)`. Each partition has one FIFO single-thread executor. One reader validates and submits in original input order. All requests for a customer go through the same executor for the entire run. Distinct customers in different partitions may run concurrently; hash collisions serialize unrelated customers. No per-customer lock map, no extra row locks required for this single-instance routing guarantee. Do not expose an alternate service entry path that bypasses serialization.

Use an ordered FIFO of `Future<ProcessingResult>` in submission order; a separate writer waits on its head and writes or skips. No TreeMap or manual sorting necessary. Each admitted request has exactly one terminal completion on success, including duplicate and zero skips. Use input line/sequence for diagnostics. Never emit a result before its transaction commits.

Use a global Semaphore with max-in-flight default 256, acquire before admitting/submitting a request, release only after ordered output or skip is handled. This bounds queued + running + completed-but-not-written requests (plus at most one reader-local record if parsing precedes admission). Queue capacity can be bounded at the same limit; the writer must run independently of the reader and workers. Do not acquire permits on the writer path. Ordered waiting causes inherent head-of-line blocking; partition skew may limit parallelism. Memory for H2 history is not bounded by semaphore.

### Lifecycle and failure protocol

- Reader performs sequential parsing and chronological validation. Publish futures in input order; signal end-of-input separately after last publication.
- Writer drains futures in order; completion of skipped entries advances the queue and releases permits. Check actual write/flush errors, including stdout errors if using PrintStream.
- A shared first-failure signal coordinates all stages. Any fatal reader, worker or writer failure stops admission and wakes/interrupts blocked components. Do not wait solely for a failed later future to reach the head to notice the failure. Cancel queued/outstanding futures, shut down executors, close owned resources, and join with bounded waits. Preserve primary failure classification and interrupt status. Avoid poison-pill insertion into a full queue during cancellation. Handle submit/enqueue failures and acquired permits without leaks.
- On success drain and flush output, close owned resources, shut down executors and Spring context. On failure already committed decisions or partial output may remain; no whole-file atomicity. Never advertise completion before flush succeeds.
- Configure connection pool sufficient for tested parallelism; a smaller pool may throttle but must not deadlock. Keep transactions on the actual worker thread. No runtime repartitioning.

Use Java standard concurrency primitives, not Reactor or Spring Batch. Use deterministic latch/barrier-based concurrency tests, not sleep-based timing assertions.

Implementation verification: `OrderedProcessingPipeline` uses one producer, fixed-size customer-keyed single-thread executors, an ordered result thread and a semaphore held through result handling. Tests prove cross-partition overlap, same-customer FIFO, ordered delivery when later work completes first, admission backpressure while the head result is blocked, skip advancement, and reader/worker/writer failure cleanup. A real H2 integration test submits same-customer requests through four configured workers and confirms the daily count limit is not exceeded.

## 4. ADR-005: CLI adapter

Picocli integrated with Spring Boot, non-web application. CLI argument contract and exit codes are in SPEC.md. Use `--input`, `--output`, `--workers`, `--max-in-flight`, help and version; support stdin via `--input -`. Defaults: stdout, 1 worker, 256 in-flight. Help/version should not open files or initialize database processing. Validate paths before processing; create output with `CREATE_NEW` to avoid accidental overwrite. Disable Spring banner and route all logs/summaries to stderr. Resource ownership: do not close stdin/stdout. No interactive shell, resume, overwrite, REST or administrative command in v1.

Implementation verification: the CLI streams UTF-8 JSON Lines, validates required field types, money and offset timestamp syntax, duplicate JSON-key rejection and global timestamp ordering. It emits only accepted/declined decisions in input order, writes diagnostics and summary to stderr, preserves standard stream ownership, and implements exit codes 0–3. Help/version return before Spring startup. CLI tests cover invalid arguments and paths, stdout/file output, malformed data, timestamp regression, duplicate/zero accounting and output failure classification. The executable JAR smoke test emitted one JSON decision on stdout and startup logs plus summary on stderr. Worker and in-flight counts currently use Picocli defaults (1 and 256) with CLI overrides; they are not separate Spring properties.

Fixture verification: an end-to-end CLI test runs the supplied fixture with (workers, max-in-flight) values (1,1), (1,2), (2,1), (2,2), (4,1), and (4,2). Each run produced the 999 expected JSON decisions in exact order and reconciled 1,000 inputs as 762 accepted, 237 declined and one duplicate. A seeded 400-record chronological input also matched exactly between one worker and four workers at in-flight limits 2 and 16. The original assignment-named fixture files are absent from the repository root, so the copied fixture files could not be independently hash-compared against those originals; no fixture file was modified.

## 5. ADR-006: Money and domain objects

Immutable `Money(long cents)` value object, Comparable, exact parse/format and arithmetic. Use BigDecimal or exact digit parsing only for converting input to cents, never double/float. Use addExact/subtractExact where appropriate; evaluate limits by comparing requested amount to remaining allowance to avoid overflow on huge valid inputs. Do not silently round. Money itself can represent signed amounts; request validation rejects negatives. Zero is a no-op before deduplication, with no persistence and no ID reservation. Single currency, no exchange rates.

Suggested domain records: LoadRequest (id, customerId, Money, Instant), LoadDecision (id, customerId, accepted), VelocitySnapshot (dailyTotal, weeklyTotal, dailyCount), RuleViolation (stable rule code). Use a ProcessingResult type to distinguish accepted, declined, duplicate, ignored; errors are exceptions/failure outcomes, not declines. Keep JSON DTOs in CLI adapter.

## 6. ADR-007/011: Transaction and audit

For each valid positive request, the worker calls a Spring-managed transactional application service:

1. Check composite identity `(customer_id, load_id)`.
2. If already recorded, return duplicate without a new insert.
3. Fetch one consistent velocity snapshot for the UTC windows.
4. Evaluate every rule; accept iff no violations.
5. Insert complete normalized request and decision (accepted or declined).
6. Commit, then make decision available to writer.

Zero requests bypass database operations. Use `@Transactional` on a public proxied service method or explicit TransactionTemplate, not self-invocation; ensure rollback on persistence failures and verify with real H2. Default isolation is acceptable only with the stated keyed single-instance serialization. Primary key is a final uniqueness safeguard, not a replacement for ordering or velocity concurrency control. Unexpected constraint failures are infrastructure errors under this routing contract; do not silently turn them into declines. Emit success metrics only once outcome is known, after commit where relevant. Database state is source of truth for decisions, output is separate delivery.

## 7. ADR-008: Velocity rule extensibility

Use stateless, pure `VelocityRule` implementations with a shared snapshot; no rule may query the database or mutate transaction state.

```java
public interface VelocityRule {
    Optional<RuleViolation> evaluate(LoadRequest request, VelocitySnapshot snapshot);
}
```

Implement DailyAmountRule, WeeklyAmountRule, DailyCountRule. Inject validated thresholds through construction; VelocityPolicy composes a list and evaluates all rules in deterministic order. Record all violations for metrics; public output remains boolean. Domain must not import Spring, JDBC, Jackson or Picocli. New rules needing new state may require extending the snapshot/repository; do not build a dynamic rule engine.

## 8. ADR-009/010: Validation, configuration and observability

Follow SPEC.md, including validation before dispatch, zero before deduplication, and fail-fast for malformed input or out-of-order timestamps. Invalid data is distinct from normal decline. Use Spring configuration properties for velocity and processing parameters with startup validation. No config refresh during a run.

Use SLF4J/Logback to stderr and thread-safe application counters (standard Java primitives are sufficient). Report received, accepted, declined, duplicate, ignored, invalid, elapsed time, throughput, queue depth/high-water mark and violations per rule. Define received as lines read; accepted/declined as committed decisions; on success received equals accepted + declined + duplicate + ignored (invalid is zero). On failure admitted/cancelled/not-yet-processed requests may make totals differ; identify incomplete run. Track processing and output failures separately; log line number and safe context rather than raw payload. No customer IDs as metric labels. No Prometheus/Grafana deployment required.

## 9. ADR-014: Production evolution (not current scope)

If a durable distributed service is required, consider PostgreSQL, customer-keyed messaging/partition ownership, and consistent per-customer ordering across instances. Re-evaluate concurrency control, late events, dedup retention, security, backups and load testing. A database transaction alone does not make external output atomic.

Separate decision persistence and delivery. CDC (e.g., Debezium reading committed PostgreSQL changes) can publish decision events from append-only fund_loads or an explicit transactional outbox if a separate event contract is needed. Consumers generate downstream JSON asynchronously, handle retries, offset recovery, at-least-once delivery and idempotency keyed by customer/load ID. CDC does not remove the commit-to-delivery gap or guarantee global input ordering; ordering and event schema must be designed explicitly. No CDC infrastructure in the current implementation.

## 10. ADR-015: Build and project organization

Java 21 LTS; Spring Boot 4.2.0; Maven 3.10.3 with pinned Maven Wrapper. Use GA releases only and Spring Boot dependency management wherever available. The wrapper distribution and managed Spring Boot dependencies have resolved; `verify` passed all 60 tests, including CLI and fixture end-to-end coverage. Use Picocli 4.7.7; pin its resolved version. Do not silently substitute versions if dependencies fail. Official references: https://docs.spring.io/spring-boot/system-requirements.html and https://maven.apache.org/download.cgi.

Single executable JAR, standard Maven layout. Dependencies: `spring-boot-starter-jdbc`, `spring-boot-starter-json`, `spring-boot-starter-flyway`, H2, Picocli 4.7.7, and `spring-boot-starter-test` with versions managed by Spring Boot where available. No Hibernate/JPA, web server, Spring Batch, Lombok, MapStruct or Reactor.

```text
fund-load-engine/
  .mvn/wrapper/  mvnw  mvnw.cmd  pom.xml  .gitignore
  SPEC.md  DESIGN.md  AGENTS.md  README.md
  src/main/java/com/fundload/
    FundLoadApplication.java
    cli/             # command, JSON DTOs, external I/O
    processing/      # pipeline, partition executor, ordered delivery
    application/     # service and repository contract
    domain/          # Money, request, decision, snapshot
      rule/          # rule interface, implementations, policy
    persistence/     # JDBC repository
    config/          # validated properties and wiring
    observability/   # counters and summary
  src/main/resources/
    application.yml
    logback-spring.xml
    db/migration/V1__create_fund_loads.sql
  src/test/java/com/fundload/  # mirror production packages
  src/test/resources/fixtures/input.txt
  src/test/resources/fixtures/output.txt
```

Package names/class split are implementation defaults, not a mandate to create empty packages. Dependencies point from adapters to application/domain; persistence implements application repository contract and depends on domain, not vice versa. No generic base repository, abstract framework or multi-module split.

## 11. Testing strategy

Use SPEC.md T01–T27 as baseline; add cases discovered during development. Unit tests use pure domain classes without Spring context. Integration tests use real H2, Flyway and transactional service; test constraints, aggregate windows, declined dedup, zero no-op and rollback. CLI/E2E tests exercise actual pipeline and command contracts, including exit codes, stdout/stderr and file errors. Use Maven Surefire for `*Test` and Failsafe for `*IT` (configure explicit inclusion/exclusion as needed). `./mvnw test` unit; `./mvnw verify` all; `./mvnw clean verify` final.

Concurrency tests: choose keys mapping to distinct partitions, use CountDownLatch/CyclicBarrier and bounded waits to prove overlap, block early work to test FIFO output and in-flight bounds, inject failures in reader/worker/writer and verify shutdown. Never use Thread.sleep as proof of ordering or overlap. Always release latches/cancel test executors in cleanup. Test worker counts 1, 2, 4, in-flight 1 and 2, skip outcomes, and a seeded randomized comparison with single-worker output. Use independent rule assertions as differential comparison is not proof of rule correctness.

Original fixtures are immutable. Compare parsed JSON arrays/streams in exact record order; fail on missing or additional records. Independent reference check matched 999/999, but supplied fixtures do not independently exercise weekly or daily-count rejection. Test both independently. No arbitrary line-coverage target; prioritize business and failure-path coverage. Document actual executed commands and results.

## 12. Delivery and limitations

README should describe an independent Fund Load Velocity Engine: problem, quick start, configuration, input/output, exit codes, tests, architecture, operating limitations and troubleshooting. Include copyable build/run commands and verified examples. No claim of durable or distributed production readiness. Docker/CI are optional future work, not v1 requirements. No benchmark claims without measurements. Keep SPEC/DESIGN/AGENTS consistent with implemented behavior; change approved decisions only with explicit review.
