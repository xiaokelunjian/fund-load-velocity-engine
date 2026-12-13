# Fund Load Velocity Engine — Specification

Status: implementation baseline, 2026-12-13.

## 1. Purpose and authority

Evaluate fund-loading attempts against per-customer financial velocity limits and produce deterministic decisions. This is a decision engine, not a payment execution or account balance system.

The original Venn Back-End Hometask PDF is the authority for assignment requirements. This document translates those requirements into testable contracts and explicitly identifies additional project assumptions. DESIGN.md specifies implementation decisions; AGENTS.md specifies development workflow. If any conflict is found, report it rather than silently changing behavior.

## 2. Assignment requirements

- Java Spring Boot application; relational database, preferably in-memory.
- Process chronological single-line JSON requests from an input file; emit JSON Lines to stdout or a file.
- Per customer: maximum $5,000 per UTC calendar day, $20,000 per UTC calendar week, and three successful loads per day.
- Ignore repeated load IDs for the same customer after their first occurrence; emit no duplicate response.
- Days end at UTC midnight; weeks begin Monday UTC.
- Provide tests, appropriate logging and error handling, and simple maintainable design suitable for troubleshooting.

## 3. Input contract

UTF-8 JSON Lines, one object per line. Example:

```json
{"id":"1234","customer_id":"1234","load_amount":"$123.45","time":"2018-01-01T00:00:00Z"}
```

| Field | Type | Meaning |
|---|---|---|
| id | string | Load identifier |
| customer_id | string | Customer identifier |
| load_amount | string | Dollar-denominated monetary amount |
| time | string | ISO-8601 timestamp with UTC offset |

Preserve identifiers as strings; do not convert to numbers or normalize them. Input is globally nondecreasing by event timestamp; equal timestamps are ordered by input position. Use event time rather than processing time.

### Project validation policy (additional assumptions)

- Require all four fields with correct types, nonblank identifiers, valid timestamp and valid dollar amount. Accept an explicit offset and normalize to UTC. Do not silently coerce types, trim identifiers, round money or accept floating-point monetary values.
- Amount format: dollar prefix, digits and optional decimal fraction of one or two digits; no grouping separators, exponent or surrounding whitespace. Reject negative values, excess precision and values outside signed 64-bit cents range. Zero is a valid no-op as specified below.
- Reject malformed JSON, blank records, missing/invalid fields and timestamp regressions. Validate even requests later classified as duplicates or zero amounts. Extra JSON fields may be ignored; duplicate JSON keys are invalid. These parsing choices are project defaults, not assignment requirements.
- Empty file succeeds. A trailing newline is not a blank record.

## 4. Output contract

```json
{"id":"1234","customer_id":"1234","accepted":true}
```

Emit exactly one record for every valid, positive, first-occurrence load, including declines. Preserve IDs and global input order; accepted is a JSON boolean. No extra output fields. Duplicate and zero-amount requests emit no record. Output only machine-readable JSON Lines during processing; logs go to stderr. Compare parsed records in order, not whitespace or object field order.

## 5. Business rules

| ID | Rule |
|---|---|
| BR-001 | Daily accepted amount plus requested amount must not exceed $5,000 (500,000 cents). |
| BR-002 | Weekly accepted amount plus requested amount must not exceed $20,000 (2,000,000 cents). |
| BR-003 | Daily successful load count plus one must not exceed three. |
| BR-004 | Accept only if all rules pass. Equality with a limit is allowed. |
| BR-005 | Evaluate each customer independently. |
| BR-006 | Deduplicate positive valid loads by (customer_id, id), across all time windows within a run. First decision wins, even if declined or a later payload differs. |
| BR-007 | Declines consume neither money nor successful load count; persist them for deduplication and audit. |
| BR-008 | Zero amount is a no-op: no output, no persistence, no ID reservation, no money or count consumption. A later positive load with the same key is eligible if no prior positive load reserved it. |

BR-008 is an explicitly approved project assumption, NOT stated by Venn. It is a deliberate exception to literal first-observed ID semantics. Classify valid zero amounts before deduplication, including when their ID already exists; count them as ignored. Negative or otherwise invalid amounts are errors, not business declines.

## 6. Time and arithmetic

Daily interval: [UTC midnight, next UTC midnight). Weekly interval: [Monday UTC midnight, following Monday UTC midnight). These are calendar windows, not rolling intervals. Handle month/year transitions and leap days. Use exact signed 64-bit integer cents wrapped in Money. No floating point or implicit rounding. Avoid overflow in both parsing and comparisons; very large representable positive requests should be declined, not overflow into acceptance.

## 7. Persistence and processing guarantees

- Persist full normalized transaction data and the acceptance decision for every valid positive unique request, including declines.
- Enforce uniqueness in the relational database. No rows for zero amounts or repeats. Accepted rows alone contribute to velocity calculations.
- Deduplication, snapshot read, rule evaluation and decision persistence form one atomic processing transaction. Emit output only after successful commit.
- Preserve per-customer input order; distinct partitions may process concurrently. Global output order remains input order. Default one worker; multi-worker mode must be verified.
- Bound transient in-flight requests, including completed results waiting for output. Retained database history is not bounded by this control.
- Guarantees are scoped to one application instance and one run. In-memory state is not durable across restarts. Restart from the beginning with a fresh database after fatal failure; no resume or exactly-once external delivery guarantee.

## 8. CLI and failure contract (project decisions)

| Option | Contract |
|---|---|
| --input <path> | Required; `-` means stdin |
| --output <path> | Optional; stdout by default |
| --workers <n> | Optional positive integer; default 1 |
| --max-in-flight <n> | Optional positive integer; default 256 |
| -h / --help | Print usage without processing |
| -V / --version | Print version without processing |

Processing is noninteractive. Validate options and paths before processing. Reject missing/unreadable input, nonexistent output parent, existing output file, and input/output aliasing. Do not overwrite. Use streaming reads and buffered output. Leave standard streams open; close owned file handles. On fatal error, stop dispatch, cancel outstanding work, release resources and exit; partial output and already committed decisions may remain. No atomic file publication guarantee.

Exit codes: 0 success (including empty input and all declines); 1 runtime/I/O/database failure; 2 invalid command-line arguments or path configuration; 3 invalid input data. Help/version succeed. Interrupted execution must terminate nonzero. Never turn infrastructure or validation errors into business declines.

## 9. Configuration and observability

Defaults are the assignment limits above; externalize them using validated Spring configuration. No dynamic changes during a run. CLI overrides worker and in-flight settings. Keep configured thresholds nonnegative for amounts and positive for daily count (default three); any changed count changes the aggregation cardinality bound.

Send diagnostics and final summary to stderr; disable stdout startup banner/logging. Track received, accepted, declined, duplicate, ignored zero, invalid, processing duration, throughput, queue depth and violations by rule. Count a decline once overall but count each violated rule independently. Explain partial statistics on failed runs. Do not log raw financial payloads or unnecessary customer identifiers. Report actionable errors with input line number where available.

## 10. Fixture evidence

Original files: `Venn - Back-End - Input.txt` and `Venn - Back-End - Output .txt`; copy unchanged to `src/test/resources/fixtures/input.txt` and `output.txt` respectively. Independent Python reference evaluation on 2026-12-13 matched all 999 expected records in order from 1,000 inputs (762 accepted, 237 declined, one duplicate). All 237 declines violate daily amount; two also violate weekly amount; none violate daily count. Minimum amount is $1.75; zero is untested by the supplied fixtures. The fixtures do not independently establish weekly or daily count enforcement. This is reference-model evidence, not a passing Java build or test report.

## 11. Acceptance test matrix

Implement at least the following, organized by test level in DESIGN.md.

| ID | Scenario / expected result |
|---|---|
| T01 | Below all limits accepts |
| T02 | Exactly $5,000 daily accepts; $5,000.01 total declines |
| T03 | Exactly $20,000 weekly accepts; Friday $0.01 after four $5,000 days declines solely on weekly limit |
| T04 | Three $100 loads accept; fourth declines solely on daily count |
| T05 | Declines do not consume amount or count; subsequent eligible request accepts |
| T06 | UTC midnight resets daily but not weekly totals unless Monday |
| T07 | Monday UTC midnight resets weekly totals; Sunday boundary, month/year and leap day |
| T08 | Exact money parsing, arithmetic, overflow and large positive decline |
| T09 | Accepted duplicate emits no response and changes no state |
| T10 | Declined duplicate emits no response, including across weeks and changed payload |
| T11 | Same load ID for distinct customers is independent |
| T12 | Zero amount emits nothing, persists nothing, consumes no allowance |
| T13 | Positive request after zero with same ID remains eligible; zero after positive changes nothing |
| T14 | Negative amount, excess precision, malformed JSON, missing/wrong fields, invalid time fail validation |
| T15 | Equal timestamp accepted in input order; timestamp regression fails |
| T16 | Database schema uniqueness and indexed aggregate boundaries |
| T17 | Injected persistence failure rolls back the decision |
| T18 | Same-customer serialization and concurrent limit enforcement |
| T19 | Different partitions demonstrably execute concurrently |
| T20 | Later completion cannot overtake earlier output; skips cannot stall writer |
| T21 | In-flight bound holds under a blocked early request |
| T22 | Worker/read/write failure propagates, unblocks and cancels without hanging |
| T23 | Clean shutdown and resource release on success and failure |
| T24 | Original fixtures match in order with 1, 2, 4 workers and small in-flight bounds (1, 2) |
| T25 | Seeded differential test: single-worker vs multi-worker results agree |
| T26 | CLI help/version, invalid options, file guards, stdin/stdout, stderr separation, empty input and exit codes |
| T27 | Metrics reconcile on success; multiple violations counted correctly |

## 12. Non-goals

Actual movement of funds, account balances, multiple currencies, authentication, REST endpoints, distributed deployment, CDC implementation, outbox, durable resume, rolling windows, generic rule-management platform, message broker, Kubernetes or external monitoring stack. Production evolution is documented, not implemented or advertised as a guarantee.

## 13. Definition of done

A single executable JAR; reproducible Maven Wrapper build; original fixture regression and additional acceptance tests pass; `./mvnw clean verify` succeeds; CLI smoke tests confirm contract; README documents actual usage, operations and limitations; DESIGN records architecture and trade-offs; no claims of unsupported production readiness. No implementation may change expected fixtures or hide failures to pass acceptance.
