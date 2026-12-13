# Engineering instructions for Codex

## 1. Authority and integrity

Read SPEC.md and DESIGN.md completely before modifying code. SPEC defines behavioral requirements and explicit project assumptions; DESIGN defines approved architecture and implementation defaults. This file governs workflow. The original assignment and fixtures are the source for assignment requirements. Report conflicts or ambiguity; never silently choose a contradictory behavior.

Before implementation, confirm the candidate has authorization to use AI assistance under the hiring process rules. Do not assume permission from silence in the PDF. Do not copy, adapt or retrieve other candidates' submissions; implement independently from the supplied requirements and approved design. Do not upload private assignment material or fixtures to external services or publish the repository without explicit authorization. Use ordinary official dependency documentation where permitted.

## 2. Work incrementally

The main architecture has already been discussed. Do not restart architecture selection or generate a different architecture without approval. First inspect the repository and fixtures, list any missing inputs or conflicts, and present a short implementation plan. Ask only about material unresolved choices; do not block on minor naming details. Obtain approval before the first implementation phase or material design changes. Once authorized, proceed in small testable increments:

1. Bootstrap single-module Maven Wrapper project, pin approved stable dependencies, verify build and fixture presence.
2. Implement Money, request/decision model, UTC windows, pure VelocityRule implementations and unit tests.
3. Implement Flyway schema, JDBC repository, aggregate snapshot, transaction service and real H2 integration tests.
4. Implement partitioned FIFO workers, ordered futures and global in-flight limit; add deterministic concurrency and cancellation tests.
5. Implement Picocli, streaming JSON Lines I/O, validation, exit codes, stderr logging and statistics; add CLI tests.
6. Run supplied fixture E2E tests with multiple worker configurations; add independent edge cases and seeded differential tests.
7. Run final clean verification, smoke test executable JAR, update README and report results and limitations.

At each phase, inspect relevant code, make a focused change, add tests, run appropriate commands and summarize actual results. Preserve unrelated user changes. Do not automatically commit, push or deploy unless requested.

## 3. Non-negotiable implementation decisions

- Java 21, Spring Boot 4.2.0, Maven 3.10.3 Wrapper; verify resolution before coding. Use Boot-managed dependency versions, GA releases only. Propose changes if incompatible.
- Embedded in-memory H2, Spring JDBC/JdbcClient, Flyway, one fund_loads table, composite primary key and indexed query-time aggregation. No ORM or materialized counter tables.
- Money wraps exact long cents. No floating point, silent rounding or overflow. All three velocity rules implement a pure VelocityRule interface and share a snapshot; evaluate all rules.
- Validate globally chronological input; same customer FIFO, different partitions may run concurrently. Default worker count 1. Ordered futures, global max-in-flight 256 default, release after ordered write/skip. Coordinate failure cancellation across all stages.
- Valid zero amount: no-op before deduplication, no row, no output, no ID reservation. Positive unique requests including declines are fully persisted; repeats emit nothing. No IGNORED database status.
- Transaction service called through correct Spring transaction boundary on worker thread; output only after commit. Infrastructure failures are not declines.
- CLI first, Picocli, stdout JSON Lines only during processing, diagnostics to stderr, no file overwrite. Follow SPEC exit codes.
- No REST, Kafka, CDC, outbox, distributed locks, multi-module structure or extra infrastructure in v1. Document future extensions only.

## 4. Code quality

Favor clear names, cohesive classes, small methods and explicit invariants. Keep domain independent of framework and I/O. SQL lives in repository implementation; application layer owns repository contract and transaction orchestration. CLI owns external DTOs and resource management; processing layer owns scheduling/order. Use abstraction only for a concrete purpose. No generic base classes, unnecessary factories, mapping frameworks or speculative features.

Use parameterized SQL and validated configuration. Treat input as untrusted. Avoid sensitive payload logs; include actionable context without exposing unnecessary financial data. Ensure resource ownership, bounded queues/in-flight work and cancellation are clear. No unbounded retained transient work. Do not claim database retention is bounded. Document assumptions instead of inventing requirements.

## 5. Testing and verification

Implement SPEC acceptance matrix T01–T27 and additional cases when discovered. Unit tests do not need Spring. Integration tests use real H2 with migrations and actual transaction behavior. Concurrency tests use latches/barriers, bounded waits and cleanup; do not rely on Thread.sleep. Verify different partitions overlap and same customer remains ordered; exercise failure paths and backpressure with very small bounds.

Keep original input and output fixtures byte-for-byte unchanged; never regenerate expected output to match implementation. Compare JSON records in order. Verify independent weekly-only and count-only rejection, exact equality, UTC boundaries, dedup of declined transactions, zero then positive same ID and overflow. Test CLI stdout, stderr, exit codes and file safety.

Run `./mvnw test` for units, `./mvnw verify` for full suite, and `./mvnw clean verify` before delivery. Configure Surefire/Failsafe appropriately. Run actual executable JAR smoke tests. Never claim a command succeeded unless executed successfully. Do not remove, disable or weaken failing tests to obtain a green build. Report failed/skipped tests, missing fixtures, environmental constraints and unresolved assumptions.

## 6. Documentation and review

README is for a future engineer, not merely an assignment submission. Describe the real business purpose, quick start, configuration, contracts, operation and limitations. Keep DESIGN.md aligned with actual implementation and record significant ADR changes only after approval. Clearly distinguish verified guarantees, theoretical reasoning and future production evolution. Do not claim performance, concurrency safety, durability or production readiness without evidence. Include exact test commands and concise actual outcomes in final review.

## 7. First response expected from Codex

Inspect SPEC.md, DESIGN.md, AGENTS.md and existing repository. Report fixture availability, toolchain/dependency compatibility checks that can actually be performed, material conflicts or assumptions, proposed implementation milestones and the first focused change. Do not write implementation code until AI usage authorization and initial plan approval are established. If already authorized in the current interaction, do not ask again. Then implement the agreed baseline incrementally.
