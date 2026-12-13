# Fund Load Velocity Engine

A lightweight financial decision engine that evaluates customer fund-loading requests against configurable velocity limits. It processes chronological JSON Lines streams, records transaction decisions in a relational database, and produces deterministic, ordered results.

The engine separates financial policy from persistence, concurrency, and I/O. It evaluates requests rather than moving money or managing account balances.

## Quick start

### Prerequisites

- JDK 21
- Network access for the initial Maven dependency download
- No external database or application server required

The Maven Wrapper pins the build tool version. On Windows, use `mvnw.cmd` instead of `./mvnw`.

```bash
./mvnw clean verify
```

Build and run from the repository root:

```bash
./mvnw package
java -jar target/fund-load-velocity-engine-0.1.0-SNAPSHOT.jar \
  --input src/test/resources/fixtures/input.txt \
  --output decisions.jsonl
```

The output path must not already exist. To stream decisions to standard output, omit `--output`.

```bash
java -jar target/fund-load-velocity-engine-0.1.0-SNAPSHOT.jar \
  --input src/test/resources/fixtures/input.txt --workers 4 --max-in-flight 256
```

Standard input is also supported:

```bash
cat src/test/resources/fixtures/input.txt | \
  java -jar target/fund-load-velocity-engine-0.1.0-SNAPSHOT.jar --input -
```

## CLI reference

| Option | Default | Description |
| --- | --- | --- |
| `-i`, `--input <path>` | Required | UTF-8 JSON Lines file; `-` reads stdin |
| `-o`, `--output <path>` | stdout | Write decisions to a new file |
| `--workers <n>` | 1 | Number of customer-keyed worker partitions |
| `--max-in-flight <n>` | 256 | Maximum admitted requests awaiting ordered handling |
| `-h`, `--help` | | Print usage |
| `-V`, `--version` | | Print version |

Worker count and in-flight capacity must be positive integers. Existing output files are never overwritten; the output directory must already exist. Input and output must not refer to the same file.

## Input and output contract

Each input line must contain one JSON object with four required string fields:

```json
{"id":"load-001","customer_id":"customer-001","load_amount":"$3000.00","time":"2026-01-05T09:00:00Z"}
{"id":"load-002","customer_id":"customer-001","load_amount":"$3000.00","time":"2026-01-05T10:00:00Z"}
{"id":"load-001","customer_id":"customer-001","load_amount":"$10.00","time":"2026-01-05T11:00:00Z"}
```

The corresponding output is:

```json
{"id":"load-001","customer_id":"customer-001","accepted":true}
{"id":"load-002","customer_id":"customer-001","accepted":false}
```

The third request is a duplicate and produces no response.

| Field | Contract |
| --- | --- |
| `id` | Nonblank load identifier |
| `customer_id` | Nonblank customer identifier |
| `load_amount` | Nonnegative dollar-prefixed decimal with zero, one, or two fractional digits; representable as signed 64-bit cents |
| `time` | ISO-8601 timestamp with an explicit UTC offset |

Input timestamps must be nondecreasing; equal timestamps retain input order. All business windows are computed in UTC from the transaction timestamp, not the processing clock. Output records preserve input order after ignored requests are removed.

Blank lines, malformed JSON, duplicate JSON keys, trailing JSON tokens, invalid required fields, negative amounts, excessive monetary precision, and out-of-order timestamps are invalid inputs.

## Velocity policy

Default limits apply independently to each customer:

| Rule | Limit | Window |
| --- | ---: | --- |
| Daily amount | $5,000 | UTC calendar day |
| Weekly amount | $20,000 | UTC calendar week, starting Monday |
| Daily count | 3 successful loads | UTC calendar day |

A positive load is accepted only if all three rules pass. Equality with a limit is permitted. Windows are half-open intervals; midnight UTC begins a new day, and Monday midnight UTC begins a new week. These are calendar windows, not rolling windows.

Only accepted loads consume monetary or count limits. Declined loads are retained for deduplication and inspection.

### Deduplication and zero amounts

- Transaction identity is `(customer_id, id)`, independent of daily or weekly windows.
- The first valid positive-amount attempt reserves that identity, whether accepted or declined.
- Later positive attempts with the same identity are ignored, even if their payload changes.
- Zero-amount requests are treated as no-ops: no output, no persistence, no velocity consumption, and no reservation of the identifier. A subsequent positive request with that identifier can therefore be processed.

Zero-amount handling is an explicit business assumption. All records still undergo input validation and chronological ordering checks.

## Architecture

```mermaid
flowchart TD
    A[JSON Lines input] --> B[CLI reader and validation]
    B --> C[Bounded admission and customer partitioning]
    C --> W1[FIFO worker 0]
    C --> W2[FIFO worker N-1]
    W1 --> S[FundLoadService]
    W2 --> S
    S --> T[TransactionalFundLoadProcessor]
    T --> P[VelocityPolicy]
    P --> R[Stateless VelocityRule implementations]
    T --> J[JdbcFundLoadRepository]
    J --> H[(H2)]
    W1 --> F[Input-ordered futures]
    W2 --> F
    F --> O[Ordered result writer]
    O --> D[JSON Lines output]
    O -. Release admission permit .-> C
```

The application is a single Maven module with package-level responsibility boundaries:

| Package | Responsibility |
| --- | --- |
| `cli` | Argument parsing, validation, JSON Lines I/O, exit codes |
| `processing` | Partitioned execution, admission control, ordered delivery |
| `application` | Transaction orchestration and repository contract |
| `domain` / `domain.rule` | Money, time windows, velocity snapshots and policies |
| `persistence` | Explicit JDBC queries and transaction records |
| `config` | Spring wiring and velocity-limit configuration |
| `observability` | Processing counters and run summaries |

Domain policy is independent of the CLI and database. Each `VelocityRule` evaluates the same velocity snapshot; rules do not perform database queries. The policy collects violations from all applicable rules. New rules can reuse the existing snapshot or extend it when additional state is required.

## Persistence and financial correctness

The default runtime uses an embedded in-memory H2 database, with schema initialization managed by Flyway. Spring JDBC (`JdbcClient`) provides explicit SQL access without an ORM.

The `fund_loads` table stores:

| Column | Type / role |
| --- | --- |
| `customer_id`, `load_id` | Composite primary key |
| `amount_cents` | `BIGINT`, strictly positive |
| `load_time` | `TIMESTAMP(9) WITH TIME ZONE`, business timestamp |
| `accepted` | Boolean decision |
| `processed_at` | `TIMESTAMP(9) WITH TIME ZONE`, processing timestamp |

The velocity index is `(customer_id, accepted, load_time)`. One conditional aggregation query calculates the weekly accepted amount, daily accepted amount and daily accepted count. Declined rows are excluded from the aggregation.

With the default daily count limit, at most 21 accepted records per customer match a calendar-week aggregation. This makes query-time aggregation attractive without maintaining redundant daily and weekly counter tables. Index size, execution plans, cache behavior and workload skew still affect performance; this is a design bound, not a benchmark result.

Money is represented by an immutable `Money` value object backed by `long` cents. Parsing does not round values, and arithmetic checks for overflow.

### Transaction boundary

For each positive request, the transactional processor checks the composite identity, reads the velocity snapshot, evaluates the policy and inserts the decision. The transaction completes before the result is delivered to the writer. Zero amounts bypass this transaction entirely.

The primary key enforces uniqueness, while customer-keyed serialization prevents competing evaluations of the same customer's velocity state within one pipeline. The transaction annotation alone is not a multi-instance concurrency guarantee.

## Concurrency and resource bounds

The default configuration uses one worker. Increasing `--workers` enables concurrency across customer partitions without changing domain logic.

- Partition selection uses `Math.floorMod(customerId.hashCode(), workerCount)`.
- Each partition has a single-threaded executor and a bounded FIFO task queue.
- A global semaphore limits admitted requests, including queued work, executing work and completed results awaiting ordered delivery.
- The result writer consumes futures in input order. A permit is released after its result has been handled, including duplicate and zero-amount skips.

Customers mapped to the same partition share a worker. A slow earlier request can delay later output (head-of-line blocking), even when other partitions have completed their work.

The admission bound controls transient request counts, not total heap bytes or retained database history. Worker failures trigger cancellation and interruption of pipeline stages; this is not a guarantee of interruption of arbitrary blocking external I/O.

## Configuration

Business limits are configured through Spring Boot. Defaults in `src/main/resources/application.yml`:

```yaml
velocity:
  daily-amount-limit-cents: 500000
  weekly-amount-limit-cents: 2000000
  daily-count-limit: 3
```

Amounts are configured in cents. For example, a JVM system property can override the daily amount limit at startup:

```bash
java -Dvelocity.daily-amount-limit-cents=750000 \
  -jar target/fund-load-velocity-engine-0.1.0-SNAPSHOT.jar \
  --input src/test/resources/fixtures/input.txt
```

Processing options (`--workers` and `--max-in-flight`) are CLI parameters. Dynamic policy changes during a run are not supported.

## Error handling and observability

| Exit code | Meaning |
| ---: | --- |
| 0 | Successful execution, including normal declines and ignored requests |
| 1 | Runtime, infrastructure or processing I/O failure |
| 2 | Invalid CLI arguments, paths or failure to open input/output |
| 3 | Invalid input record |

Business declines are normal decisions, not exceptions. Invalid input stops processing and reports its line number. Runtime failures are not translated into financial declines. Failed runs can leave partial output; callers must check the exit code before consuming it as a complete result.

During processing, stdout is reserved for decisions when no output file is specified. Application logs and run summaries go to stderr; help and version commands print their normal text to stdout.

The `SUMMARY` line reports received, accepted, declined, duplicate, ignored-zero and invalid counts; processing and output failures; elapsed time and throughput; pending-result queue high-water mark; maximum observed in-flight requests; and violations by rule. Multiple rules may reject one request, so violation counts need not sum to the decline count. During a failed run, result counters describe handled results and need not account for every received record.

## Testing

```bash
./mvnw test          # Run the automated test suite
./mvnw clean verify  # Clean build and verification
```

The repository includes:

| Test area | Coverage |
| --- | --- |
| Domain | Money parsing and precision, request validation, UTC windows, rule evaluation |
| Integration | H2-backed service processing, deduplication and transaction behavior |
| CLI | Parsing, command behavior, paths and error handling |
| Concurrency | Ordered processing and bounded admission |
| End-to-end | Ordered comparison against the reference JSON Lines fixture |

The fixture regression test asserts 999 output records from 1,000 input records (762 accepted, 237 declined, one duplicate). It exercises worker counts of 1, 2 and 4 with in-flight bounds of 1 and 2. A seeded 400-record differential test compares serial and parallel output with different admission bounds.

The reference fixtures are under `src/test/resources/fixtures/`. Comparisons use parsed JSON records rather than requiring identical whitespace or key formatting. The fixture is complemented by independent rule and boundary tests; matching a fixture alone is not proof of correctness.

## Design trade-offs and production evolution

The current implementation deliberately minimizes deployment dependencies and maintains a single source of truth. It is a local decision engine, not a durable, distributed financial service.

| Current constraint | Possible evolution |
| --- | --- |
| In-memory state is lost when the process exits | Durable PostgreSQL storage and database-specific integration tests |
| One pipeline owns per-customer ordering | Customer-keyed messaging and coordinated partition ownership across instances |
| Database commits and JSON delivery are separate | CDC or transactional outbox, with recoverable offsets and idempotent consumers |
| Global ordered output can limit throughput | Per-customer ordered delivery where downstream contracts permit |
| Retained transaction history grows with input | Explicit retention and deduplication policies, capacity planning |
| Run-level logs and statistics | Centralized logs, metrics and tracing |

A durable deployment would need to define replay, recovery, ordering and delivery semantics before exposing the engine as a service. CDC, distributed messaging, multi-instance safety and actual fund movement are not implemented here. No production throughput or availability SLA is claimed.

For detailed architecture decisions, see [DESIGN.md](docs/DESIGN.md). For the functional contract and acceptance criteria, see [SPEC.md](docs/SPEC.md).

## License

[MIT](LICENSE).
