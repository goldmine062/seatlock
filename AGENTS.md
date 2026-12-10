# AGENTS.md — SeatLock Coding & Subagent Rules

This file governs all AI coding agents (Codex orchestrator and subagents) working in this repository. Follow every rule strictly to minimize token waste, prevent hallucinations, and keep concurrency behavior rock-solid.

## 1. Tech Stack & Hard Boundaries
- **Backend:** Java 21, Spring Boot 3.4.2, Maven, Spring Data JPA, Flyway (`flyway-core` + `flyway-database-postgresql`), PostgreSQL 16, Redis 7 (`spring-boot-starter-data-redis`).
- **Frontend:** React 19, TypeScript, Vite, Tailwind CSS (in `/frontend`; do NOT start `/frontend` until backend milestones M1–M4 pass).
- **Architecture:** Modular Monolith under `backend/src/main/java/com/seatlock/` with packages: `event`, `seat`, `hold`, `booking`, `realtime`, `ratelimit`, `simulation`, `common`.
- **Auth & CORS:** Do **NOT** add `spring-boot-starter-security` or JWT in v1. `userId` is a non-blank client-supplied string (`1–100` chars). Configure CORS for `http://localhost:5173` (overridable via `CORS_ALLOWED_ORIGINS`) allowing `Content-Type`, `Idempotency-Key`, and `X-User-Id`.
- **Forbidden additions (do NOT introduce unless explicitly requested):**
  - No microservices, Kafka, RabbitMQ, or external paid APIs.
  - No H2 in-memory DB for concurrency tests (use real PostgreSQL via Testcontainers).
  - No Lombok (use Java 21 `record`s for DTOs and explicit getters/methods for JPA entities).
  - No `ddl-auto: update` or `create-drop` (`ddl-auto` MUST stay `validate`).

## 2. Non-Negotiable Engineering Invariants
1. **Schema & Migrations:** Every table, `CHECK` constraint, or index change MUST go in a versioned Flyway file (`V1__init.sql`, `V2__bookings_and_audit.sql`). Include all `CHECK` constraints and indexes defined in `PRD.md` Section 4, including `idx_seats_expired_holds ON seats (hold_expires_at) WHERE status = 'HELD'`. Never edit an already-committed migration.
2. **Exact DTO Contract:** Every REST and SSE JSON payload MUST match `PRD.md` Section 5 field-for-field (`camelCase`, ISO-8601 UTC `Instant` timestamps, integer `pricePaise` / `totalPaise`). Never use `float` or `double` for money.
3. **Deadlock-Free Locking:** Any multi-seat mutation MUST deduplicate and sort `seatIds` ascending in Java AND lock rows via `SELECT ... FOR UPDATE ... ORDER BY s.id ASC`. Cap hold size at `seatlock.hold.max-seats` (`6`). Reject requests containing seats from another event or missing seat IDs with `404`.
4. **Atomic Holds & Inline Lazy Expiry:** Multi-seat holds are all-or-nothing inside `@Transactional`. Always treat `HELD` seats with `hold_expires_at <= now` as `AVAILABLE` inline in `GET /events`, `GET /seats`, and `POST /holds`. Keep TTL configurable via `seatlock.hold.ttl-seconds` (`300` default; `2` in expiry tests).
5. **Idempotent Checkout & Race Safety:**
   - `POST /api/bookings` MUST require `Idempotency-Key` header (`400` if missing/blank).
   - If `idempotency_key` already exists: return `200 OK` with existing booking if `holdId` matches, or `409 Conflict` (`idempotency-conflict`) if `holdId` differs.
   - If two simultaneous identical requests race and hit `DataIntegrityViolationException` on `UNIQUE(idempotency_key)`, catch it **outside** the rolled-back transaction and fetch the committed booking in a fresh read transaction (`200 OK` if `holdId` matches, `409` if different). Never return `500`.
6. **Ownership & State Errors:** Enforce exact HTTP codes via a single RFC 7807 `ProblemDetail` `@RestControllerAdvice` (`400` validation, `403` wrong `userId` on hold/booking, `404` missing event/seat/hold/booking, `409` seat/hold/idempotency/already-cancelled conflict, `429` rate limit with `Retry-After`).
7. **Redis Pub/Sub & Rate Limiting:**
   - Publish `seat_updated` events to Redis channel `event:{eventId}:seats` strictly **`AFTER_COMMIT`** (`@TransactionalEventListener(phase = AFTER_COMMIT)` or `TransactionSynchronization`). Never broadcast uncommitted DB state.
   - Clean up disconnected/timed-out `SseEmitter` instances and send a 25s keepalive heartbeat.
   - Rate-limit `POST /api/events/{eventId}/holds` per `userId` (`10` req / `60s` default) using an atomic Redis Lua script (`INCR` + `EXPIRE` on first hit).
   - `POST /api/events/{eventId}/simulate` MUST use distinct synthetic user IDs (`sim-user-1..N`) calling `HoldService.createHold` so it tests PostgreSQL lock contention rather than tripping one user's rate limit.

## 3. Subagent Execution Protocol (Low-Token, Anti-Hallucination)
- **Strict File Whitelist:** Read ONLY `AGENTS.md`, the relevant section of `PRD.md`, Flyway SQL files, and the exact files listed in the task prompt. Do NOT run broad recursive repo scans.
- **Strict Edit Scope:** Modify ONLY files explicitly assigned to the current milestone. Do not refactor unrelated packages or reformat untouched files.
- **Zero Guessing Rule:** Never invent columns, enum values, endpoints, or JSON keys not defined in `PRD.md` Section 4–5 or `V*__*.sql`. If a requirement is ambiguous or conflicts with existing code, **STOP** and report the ambiguity in 2–3 lines.
- **Mandatory Verification:** Run the targeted Maven test first (`cd backend && mvn test -Dtest=<TestClass>`), then full `cd backend && mvn test` before reporting done.
- **Compact Output Format:** End every task with **5 bullets**:
  1. Files created/modified
  2. Exact test/build command executed
  3. Pass/fail result (exact counts)
  4. Any new Flyway migration or config keys added
  5. Blockers or ambiguities (or `None`)
  Do NOT paste full file contents in chat.

## 4. Subagent Task Prompt Template (For Orchestrator)
```text
Milestone: [M<number> - <short title>]
Read ONLY: AGENTS.md, PRD.md (Sections 3, 4, 5), V1__init.sql, [exact file paths]
Create/Edit ONLY: [exact file paths]
Requirements:
- [Concrete requirement 1]
- [Concrete requirement 2]
Verification:
- Run: cd backend && mvn test -Dtest=[TestClassName]
- Expected: All tests pass against PostgreSQL.
Stop and report if any schema/API contract is ambiguous.
```
