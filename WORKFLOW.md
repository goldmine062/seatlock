# WORKFLOW.md — Dual-Agent Build Playbook (Codex + Gemini 4 Neon)

This playbook pairs **Gemini 4 Neon** (on Gemini Web with read-only GitHub MCP) as your **Architect & Reviewer** with **Codex (GPT-6.2 Sol)** as your **Repo Executor**, stretching your ChatGPT Plus 5-hour Codex limit while keeping code quality high.

## 1. Model & Quota Strategy

| Role | Tool & Model | Setting | Quota Rule |
| :--- | :--- | :--- | :--- |
| **Architect & Code Reviewer** | Gemini Web — **Gemini 4 Neon** (`@GitHub` read-only MCP) | **High** (use **Extra High** for concurrency/lock reviews) | Uses **0%** of your ChatGPT Plus Codex limit. |
| **Primary Builder & Subagents** | Codex — **GPT-6.2 Sol** | **Medium** for CRUD/DTOs/UI; **High** for locking, checkout, and concurrency tests | Start a **brand-new Codex thread per milestone** to avoid context bloat. |
| **Deep Stuck-Bug Escalation** | Gemini Web — **Gemini 4 Neon** (or **GPT-6.2 Astra** if needed) | **High / Extra High** | If Codex fails the same test twice, stop immediately, push to `dev`, and let Neon diagnose via GitHub MCP. |

## 2. One-Time Repo Setup (5 Minutes)

1. Create a new GitHub repository named `seatlock` (private or public).
2. Clone it locally and place `PRD.md`, `AGENTS.md`, and `WORKFLOW.md` in the repo root.
3. Commit and push to `main`, then create a working branch `dev`:
   ```bash
   git add PRD.md AGENTS.md WORKFLOW.md
   git commit -m "docs: add PRD, AGENTS rules, and dual-agent workflow"
   git push -u origin main
   git checkout -b dev
   git push -u origin dev
   ```
4. In Gemini Web, confirm your read-only GitHub MCP connector (`https://api.githubcopilot.com/mcp/x/repos/readonly` or `https://api.githubcopilot.com/mcp/readonly`) is active.

## 3. The Per-Milestone Agentic Loop

Repeat this exact 4-step loop for every milestone (**M1 → M6**):

1. **Execute (Fresh Codex Thread):** Open a **new** Codex thread, paste the milestone prompt below, let Codex write the code and run `mvn test`.
2. **Checkpoint Push:** Once tests pass locally, push your branch:
   ```bash
   git add -A && git commit -m "feat(m1): <short summary>" && git push origin dev
   ```
3. **Audit (Gemini Web — Neon + `@GitHub`):** Ask Neon to inspect the latest commit directly on GitHub (zero copy-pasting) and flag bugs, race conditions, or PRD drift.
4. **Patch or Advance:** If Neon finds issues, paste its short fix list back into Codex, re-test, push, and move to the next milestone.

## 4. Copy-Paste Prompts by Milestone

### Milestone 1: Core Inventory & Deadlock-Safe Holds

**Codex Prompt (GPT-6.2 Sol — High):**
> Follow `AGENTS.md`. Implement Milestone M1 from `PRD.md`:
> - Create `docker-compose.yml` (PostgreSQL 16 + Redis 7), `backend/pom.xml`, `backend/src/main/resources/application.yml`, and `V1__init.sql` (seed 2 events with 40 seats each, exact IDs/tiers/indexes as specified in `PRD.md` Section 4).
> - Implement `event`, `seat`, `hold`, and `common` (CORS + initial `ProblemDetail` handler) packages with `GET /api/events`, `GET /api/events/{eventId}/seats`, and `POST /api/events/{eventId}/holds` using sorted `SELECT ... FOR UPDATE` locks (`1–6` seats) and inline lazy expiry.
> - Add a Testcontainers PostgreSQL JUnit test verifying `201` on hold, `409` on contention, and `404` on missing event/seat.
> - Run `cd backend && mvn test` and report using the 5-bullet format in `AGENTS.md`.

**Neon Review Prompt (Gemini Web + `@GitHub`):**
> `@GitHub` Inspect the latest commit on branch `dev` in my `seatlock` repository. Check `V1__init.sql`, `SeatRepository`, and `HoldService` against `PRD.md` and `AGENTS.md`. Flag any deadlock risks, lazy-expiry bugs, DTO mismatches, or transaction boundary issues in a concise bullet list.

### Milestone 2: Idempotent Checkout, Release, Sweeper & Errors

**Codex Prompt (GPT-6.2 Sol — High, NEW thread):**
> Follow `AGENTS.md`. Implement Milestone M2 from `PRD.md`:
> - Add `V2__bookings_and_audit.sql` (`bookings`, `booking_seats`, `audit_events` with exact `CHECK` constraints, `UNIQUE(idempotency_key)`, and indexes from `PRD.md` Section 4).
> - Implement `POST /api/bookings` (idempotent via `Idempotency-Key`, including `DataIntegrityViolationException` race handling outside the rolled-back transaction), `GET /api/bookings/{bookingId}`, `POST /api/bookings/{bookingId}/cancel`, and `DELETE /api/holds/{holdId}`.
> - Add `@Scheduled` expired-hold sweeper (using `seatlock.sweeper.interval-ms: 15000`) and complete RFC 7807 `ProblemDetail` global exception handler in `common/`.
> - Write Testcontainers integration tests covering idempotent retry, hold expiry reclamation (`seatlock.hold.ttl-seconds=2`), ownership `403`, cancellation, and `audit_events` rows.
> - Run `cd backend && mvn test`.

**Neon Review Prompt (Gemini Web + `@GitHub`):**
> `@GitHub` Review the latest commit on `dev` in my `seatlock` repository. Verify idempotency race safety on `POST /api/bookings` (including simultaneous identical `Idempotency-Key` requests), hold-to-booking atomic state transitions, and `ProblemDetail` status codes against `PRD.md`.

### Milestone 3: 50-Thread Concurrency Proof & Simulator

**Codex Prompt (GPT-6.2 Sol — High, NEW thread):**
> Follow `AGENTS.md`. Implement Milestone M3 from `PRD.md`:
> - Implement `POST /api/events/{eventId}/simulate` in `simulation/` using `ExecutorService` + `CountDownLatch` calling `HoldService.createHold` with `sim-user-1..N`, returning exact DTO `{ seatId, totalRequests, succeeded, conflicts, rateLimited, winnerUserId, p50Ms, p95Ms, maxMs }`.
> - Add Testcontainers PostgreSQL integration tests in `BookingConcurrencyTest`:
>   1. 50 concurrent threads holding the same seat -> `succeeded == 1` and `conflicts == 49`.
>   2. Opposing multi-seat holds (`[1, 2]` vs `[2, 1]`) -> zero deadlocks.
>   3. 10 concurrent identical `Idempotency-Key` checkouts -> exactly 1 booking row created, all 10 receive 2xx with same `bookingId`.
> - Run `cd backend && mvn test`.

**Neon Review Prompt (Gemini Web + `@GitHub`):**
> `@GitHub` Review `BookingConcurrencyTest` and `simulation/` on `dev` in my `seatlock` repository. Confirm tests exercise real PostgreSQL row locking via Testcontainers and that `CountDownLatch` releases threads simultaneously.

### Milestone 4: Real-Time SSE + Redis Pub/Sub & Rate Limiting

**Codex Prompt (GPT-6.2 Sol — High, NEW thread):**
> Follow `AGENTS.md`. Implement Milestone M4 from `PRD.md`:
> - Add `spring-boot-starter-data-redis` to `backend/pom.xml`.
> - Implement `realtime/` using Redis Pub/Sub channel `event:{eventId}:seats` and `GET /api/events/{eventId}/stream` (`SseEmitter` with 25s keepalive and cleanup on disconnect/timeout). Publish `seat_updated` events strictly `AFTER_COMMIT` on hold, release, expire, book, and cancel.
> - Implement `ratelimit/` using an atomic Redis Lua script (`INCR` + `EXPIRE` on first hit) limiting `POST /api/events/{eventId}/holds` per `userId` (`10` req / `60s`, returning `429` with `ProblemDetail` and `Retry-After` header). `POST /simulate` uses `sim-user-1..N` via `HoldService.createHold`.
> - Run `cd backend && mvn test`.

**Neon Review Prompt (Gemini Web + `@GitHub`):**
> `@GitHub` Audit `realtime/` and `ratelimit/` on `dev` in my `seatlock` repository. Verify events are never published before DB commit, dead `SseEmitter` connections are cleaned up without memory leaks, and Redis rate limiting is atomic.

### Milestone 5: React + TypeScript Frontend

**Codex Prompt (GPT-6.2 Sol — Medium, NEW thread):**
> Follow `AGENTS.md` and `PRD.md` Section 5 & 6. Scaffold `/frontend` with Vite + React 19 + TypeScript + Tailwind CSS:
> - Event switcher + live counters, color-coded 2D seat map, live SSE (`EventSource`) updates on `seat_updated`.
> - Hold & checkout drawer with live `MM:SS` countdown, release button, checkout with UUID `Idempotency-Key`, and a "Test Duplicate Retry" button.
> - Concurrency Simulator panel calling `POST /api/events/{eventId}/simulate` and displaying `succeeded`, `conflicts`, `winnerUserId`, and `p50Ms / p95Ms / maxMs`.
> - Run `cd frontend && npm run build` to verify TypeScript and bundle compile cleanly.

### Milestone 6: Final Packaging & Interview Readiness

**Codex Prompt (GPT-6.2 Sol — Medium, NEW thread):**
> Add Dockerfiles for `backend` and `frontend`, update `docker-compose.yml` so `docker compose up --build` runs Postgres, Redis, backend, and frontend together, add Swagger/OpenAPI (`springdoc-openapi-starter-webmvc-ui`), and write a crisp `README.md` with quickstart, architecture diagram, concurrency guarantees, and a "How to Scale Horizontally" section.

## 5. Your 4-Day Mastery Checklist (Before the Walkthrough)

After building, use your 4 days to make sure you can explain these from memory without looking at notes:

1. Why PostgreSQL `SELECT ... FOR UPDATE` + `ORDER BY s.id ASC` prevents both double-booking and circular deadlocks.
2. Why we combine **inline lazy expiry** with a **`@Scheduled` sweeper** backed by a partial index (`WHERE status = 'HELD'`).
3. How `Idempotency-Key` + `UNIQUE` constraint + catching `DataIntegrityViolationException` outside the failed transaction protects against network retries and simultaneous double-clicks.
4. Why SSE + Redis Pub/Sub beats raw WebSockets for one-way seat broadcasts and enables horizontal scaling across multiple backend instances.
5. Why events are published `AFTER_COMMIT` (and what breaks if you publish inside the transaction before commit).