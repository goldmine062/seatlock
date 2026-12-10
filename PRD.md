# SeatLock — Product Requirements & System Design Document (PRD)

## 1. Product Overview

**SeatLock** is a full-stack event ticketing and concurrency-safe seat reservation platform built as a **Modular Monolith**. Users browse events, select seats on a live 2D seat map, place a temporary **5-minute hold**, and complete an **idempotent checkout** while every open browser tab reflects seat changes in real time.

### Primary Engineering Goals
- **Zero Double-Booking Under Contention:** When 50+ concurrent requests target the same seat at the exact same millisecond, exactly 1 succeeds (`201 Created`) and all others receive `409 Conflict`.
- **Deadlock-Free Multi-Seat Holds:** Holding multiple seats (e.g., `[A1, A2]`) is atomic (all-or-nothing) and immune to circular DB deadlocks.
- **Idempotent Checkout:** Retrying `POST /api/bookings` with the same `Idempotency-Key` returns the original booking rather than duplicating or failing—even when two identical retries race at the exact same millisecond.
- **Stateless Real-Time Sync:** Seat state transitions (`AVAILABLE`, `HELD`, `BOOKED`) publish through Redis Pub/Sub to Server-Sent Events (SSE) streams strictly `AFTER_COMMIT` so multiple backend instances stay synchronized.
- **Zero-Flake Reviewer Experience:** Runs locally with one `docker compose up` command and zero external paid API dependencies, with an in-app **50-Concurrent-Users Simulator** to prove backend correctness visually.

## 2. Tech Stack, Auth Posture & Configuration

| Layer | Technology | Rationale |
| :--- | :--- | :--- |
| **Backend** | Java 21, Spring Boot 3.4.2, Maven | First-class `@Transactional`, JPA locking, `@Scheduled`, `SseEmitter`, and `ExecutorService` concurrency tests. |
| **Primary DB** | PostgreSQL 16 + Flyway (`flyway-core` + `flyway-database-postgresql`) | True MVCC + row-level `SELECT ... FOR UPDATE` locks, `UNIQUE` constraints, partial indexes, deterministic schema migrations. |
| **Pub/Sub & Rate Limit** | Redis 7 (`spring-boot-starter-data-redis`) | Stateless SSE fan-out across backend replicas (`event:{id}:seats`) + atomic Lua per-user rate limiting on `/holds`. |
| **Real-Time Transport** | Server-Sent Events (SSE) | Ideal for one-way server-to-client seat updates; keeps mutations on standard REST with HTTP status codes and `Idempotency-Key`. |
| **Frontend** | React 19, TypeScript, Vite, Tailwind CSS | Reactive 2D seat grid, live countdown timers, stress-test dashboard (built after backend milestones M1–M4 pass). |
| **Testing** | JUnit 5, Spring Boot Test, Testcontainers (`postgresql`) | Real PostgreSQL concurrency tests (never H2). |
| **Local Infra** | Docker Compose | Single-command Postgres 16 + Redis 7 (and full stack in M6). |

### Hard Auth & CORS Contract (v1)
- **NO Spring Security / JWT in v1:** Do NOT add `spring-boot-starter-security`. `userId` is a non-blank client-supplied string (`1–100` chars; the React app generates and persists a stable ID like `user-a1b2c3` in `localStorage`).
- **CORS:** Allow `http://localhost:5173` by default (overridable via `CORS_ALLOWED_ORIGINS` env var), methods `GET, POST, DELETE, OPTIONS`, headers `Content-Type, Idempotency-Key, X-User-Id`.

### Configurable Properties (`application.yml`)
```yaml
spring:
  datasource:
    url: ${SPRING_DATASOURCE_URL:jdbc:postgresql://localhost:5432/seatlock}
    username: ${SPRING_DATASOURCE_USERNAME:seatlock}
    password: ${SPRING_DATASOURCE_PASSWORD:secret}
  data:
    redis:
      host: ${SPRING_DATA_REDIS_HOST:localhost}
      port: ${SPRING_DATA_REDIS_PORT:6379}
  jpa:
    hibernate:
      ddl-auto: validate
    open-in-view: false
  flyway:
    enabled: true

seatlock:
  cors:
    allowed-origins: ${CORS_ALLOWED_ORIGINS:http://localhost:5173}
  hold:
    ttl-seconds: 300
    max-seats: 6
  sweeper:
    interval-ms: 15000
  ratelimit:
    holds-per-window: 10
    window-seconds: 60
```

### Modular Monolith Package Layout (`backend/src/main/java/com/seatlock/`)
- `event/` — Event catalog queries and live availability/revenue summaries.
- `seat/` — Seat entity, status enum, repository with canonical `FOR UPDATE` locking.
- `hold/` — Atomic multi-seat hold creation, manual release, and `@Scheduled` TTL expiry sweeper.
- `booking/` — Idempotent checkout (`Idempotency-Key`), booking lookup, and cancellation.
- `realtime/` — Redis Pub/Sub publisher/subscriber and `SseEmitter` registry per event.
- `ratelimit/` — Atomic Redis Lua fixed-window rate limiter for `POST /holds`.
- `simulation/` — Multi-threaded `CountDownLatch` concurrency stress-test endpoint.
- `common/` — RFC 7807 `ProblemDetail` global exception handler, audit event logger, CORS config.

## 3. Seat Lifecycle, Edge Cases & Non-Negotiable Invariants

### State Machine
- `AVAILABLE` -> `HELD` *(with `hold_id` and `hold_expires_at = now + ttlSeconds`)*
- `HELD` -> `BOOKED` *(permanent, linked to `booking_id`)*
- `HELD` -> `AVAILABLE` *(on manual release or TTL expiry)*
- `BOOKED` -> `AVAILABLE` *(only on explicit booking cancellation)*

### Hard Invariants & Edge-Case Rules
1. **Canonical Lock Ordering:** Deduplicate and sort `seatIds` ascending in Java and execute `SELECT ... FOR UPDATE ... ORDER BY s.id ASC`. Two requests for `[1, 2]` and `[2, 1]` lock in identical order, preventing deadlocks.
2. **Inline Lazy Expiry + Partial-Index Sweeper:**
   - `GET /api/events`, `GET /api/events/{eventId}/seats`, and `POST /api/events/{eventId}/holds` treat any `HELD` seat with `hold_expires_at <= now` as `AVAILABLE` immediately.
   - The `@Scheduled` sweeper queries only expired rows using `idx_seats_expired_holds`, resets `seats` (`status = 'AVAILABLE', hold_id = NULL, hold_expires_at = NULL`), updates matching `holds.status = 'EXPIRED'`, writes `audit_events` (`EXPIRED`), and publishes `seat_updated` (`reason: "EXPIRED"`) `AFTER_COMMIT`.
3. **Idempotent Checkout & Simultaneous Retry Race:**
   - `POST /api/bookings` requires a non-blank `Idempotency-Key` header (`1–128` chars; missing/blank -> `400`).
   - Short-circuit lookup: if a booking exists for `idempotency_key`:
     - Same `holdId` -> return `200 OK` with the existing booking DTO.
     - Different `holdId` -> return `409 Conflict` (`idempotency-conflict`).
   - Simultaneous race: if two identical requests bypass the initial read and the second throws `DataIntegrityViolationException` on `UNIQUE(idempotency_key)`, catch it **outside** the rolled-back transaction and query the committed booking in a fresh read transaction (`200 OK` if `holdId` matches, `409` if different). Never return `500` on an idempotency race.
4. **Hold Ownership & Status Checks:**
   - `DELETE /api/holds/{holdId}`: accepts `userId` via query param `userId` or header `X-User-Id` (missing/blank -> `400`). Hold not found -> `404`. Wrong `userId` -> `403 Forbidden`. Hold `CONFIRMED` -> `409 Conflict`. Hold `ACTIVE` -> release seats, mark hold `RELEASED`, write `audit_events`, return `204 No Content`. Hold already `RELEASED` or `EXPIRED` -> idempotent `204 No Content`.
   - `POST /api/bookings`: hold not found -> `404`. Wrong `userId` -> `403 Forbidden`. Hold `EXPIRED`, `RELEASED`, or `expires_at <= now` -> `409 Conflict` (`hold-expired`). Hold already `CONFIRMED` with a *different* `Idempotency-Key` -> `409 Conflict` (`hold-already-confirmed`).
   - `POST /api/bookings/{bookingId}/cancel`: booking not found -> `404`. Booking already `CANCELLED` -> `409 Conflict` (`booking-already-cancelled`). Otherwise set `bookings.status = 'CANCELLED'`, reset linked seats to `AVAILABLE` (`hold_id = NULL, hold_expires_at = NULL`), write `audit_events` (`CANCELLED`), and publish `seat_updated` (`reason: "CANCELLED"`) `AFTER_COMMIT`.
5. **Rate Limiting & Simulator Separation:**
   - Redis key `ratelimit:holds:{userId}` executes an atomic Lua script (`INCR` + `EXPIRE` when count == 1). Exceeding `holds-per-window` returns `429 Too Many Requests` with `Retry-After` header (seconds remaining).
   - `POST /api/events/{eventId}/simulate` uses `ExecutorService` + `CountDownLatch` to invoke `HoldService.createHold(eventId, "sim-user-" + i, List.of(seatId))` with distinct synthetic user IDs (`sim-user-1` .. `sim-user-N`), exercising real PostgreSQL `SELECT ... FOR UPDATE` locks without tripping one user's rate limit.
6. **SSE Connection Lifecycle:** `GET /api/events/{eventId}/stream` validates `eventId` exists (`404` if missing), registers an `SseEmitter` (`timeout = 1800000L`), removes it on `onCompletion` / `onTimeout` / `onError`, and sends a lightweight `: keepalive` comment (or `ping` event) every 25 seconds.
7. **Integer Currency:** All money values are integer `pricePaise` / `totalPaise` (never `float` or `double`).
8. **Transactional Audit Trail:** Every transition (`HELD`, `RELEASED`, `EXPIRED`, `BOOKED`, `CANCELLED`) inserts a row into `audit_events` inside the same DB transaction.

## 4. Database Schema & Constraints (Flyway Migrations)

### `V1__init.sql`
- **`events`**: `id BIGSERIAL PRIMARY KEY`, `name VARCHAR(120) NOT NULL`, `venue VARCHAR(120) NOT NULL`, `starts_at TIMESTAMPTZ NOT NULL`
- **`holds`**: `id UUID PRIMARY KEY`, `event_id BIGINT NOT NULL REFERENCES events(id)`, `user_id VARCHAR(100) NOT NULL`, `status VARCHAR(20) NOT NULL CHECK (status IN ('ACTIVE','CONFIRMED','RELEASED','EXPIRED'))`, `expires_at TIMESTAMPTZ NOT NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
- **`seats`**: `id BIGSERIAL PRIMARY KEY`, `event_id BIGINT NOT NULL REFERENCES events(id)`, `row_label VARCHAR(5) NOT NULL`, `seat_number INT NOT NULL`, `tier VARCHAR(20) NOT NULL`, `price_paise INT NOT NULL CHECK (price_paise > 0)`, `status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE','HELD','BOOKED'))`, `hold_id UUID REFERENCES holds(id)`, `hold_expires_at TIMESTAMPTZ`, `UNIQUE (event_id, row_label, seat_number)`
- **Indexes:**
  - `CREATE INDEX idx_seats_event_status ON seats (event_id, status);`
  - `CREATE INDEX idx_seats_expired_holds ON seats (hold_expires_at) WHERE status = 'HELD';`
  - `CREATE INDEX idx_seats_hold_id ON seats (hold_id) WHERE hold_id IS NOT NULL;`
- **Deterministic Seed Data:**
  - Event `1`: `'Emergent Systems Summit'`, `'Main Auditorium'`, `NOW() + INTERVAL '7 days'` (seats `1–40`)
  - Event `2`: `'Live Acoustic Night'`, `'Open Air Amphitheater'`, `NOW() + INTERVAL '14 days'` (seats `41–80`)
  - Each event has 40 seats: Row `A` (`1–10`) = `VIP` (`150000` paise), Rows `B–C` (`1–10`) = `REGULAR` (`80000` paise), Row `D` (`1–10`) = `BALCONY` (`50000` paise).

### `V2__bookings_and_audit.sql`
- **`bookings`**: `id UUID PRIMARY KEY`, `event_id BIGINT NOT NULL REFERENCES events(id)`, `hold_id UUID NOT NULL UNIQUE REFERENCES holds(id)`, `user_id VARCHAR(100) NOT NULL`, `user_email VARCHAR(160) NOT NULL`, `status VARCHAR(20) NOT NULL CHECK (status IN ('CONFIRMED','CANCELLED'))`, `total_paise INT NOT NULL CHECK (total_paise > 0)`, `idempotency_key VARCHAR(128) NOT NULL UNIQUE`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
- **`booking_seats`**: `booking_id UUID NOT NULL REFERENCES bookings(id)`, `seat_id BIGINT NOT NULL REFERENCES seats(id)`, `price_paise INT NOT NULL CHECK (price_paise > 0)`, `PRIMARY KEY (booking_id, seat_id)`
- **`audit_events`**: `id BIGSERIAL PRIMARY KEY`, `event_id BIGINT NOT NULL`, `entity_type VARCHAR(30) NOT NULL CHECK (entity_type IN ('HOLD','BOOKING','SEAT'))`, `entity_id VARCHAR(64) NOT NULL`, `action VARCHAR(30) NOT NULL CHECK (action IN ('HELD','RELEASED','EXPIRED','BOOKED','CANCELLED'))`, `actor VARCHAR(100) NOT NULL`, `payload JSONB NOT NULL DEFAULT '{}'::jsonb`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
- **Indexes:**
  - `CREATE INDEX idx_bookings_hold_id ON bookings (hold_id);`
  - `CREATE INDEX idx_audit_events_event_created ON audit_events (event_id, created_at DESC);`

## 5. Exact REST, SSE & Error Contracts

All JSON keys use `camelCase`. All timestamps are ISO-8601 UTC strings (`Instant`).

### `GET /api/events` -> `200 OK`
`revenuePaise` is the sum of `total_paise` across `CONFIRMED` bookings for the event (`0` if none). Counts reflect inline lazy expiry.
```json
[
  {
    "id": 1,
    "name": "Emergent Systems Summit",
    "venue": "Main Auditorium",
    "startsAt": "2026-12-17T10:00:00Z",
    "availableCount": 36,
    "heldCount": 2,
    "bookedCount": 2,
    "revenuePaise": 300000
  }
]
```

### `GET /api/events/{eventId}/seats` -> `200 OK` (`404` if event missing)
```json
[
  {
    "id": 1,
    "rowLabel": "A",
    "seatNumber": 1,
    "tier": "VIP",
    "pricePaise": 150000,
    "status": "AVAILABLE",
    "holdId": null,
    "holdExpiresAt": null
  }
]
```

### `POST /api/events/{eventId}/holds` -> `201 Created`
- Request: `{ "userId": "user-123", "seatIds": [1, 2] }` (`userId`: non-blank `1..100` chars; `seatIds`: `1..6` distinct/valid IDs for `eventId`)
- Response:
```json
{
  "holdId": "550e8400-e29b-41d4-a716-446655440000",
  "eventId": 1,
  "userId": "user-123",
  "seatIds": [1, 2],
  "totalPaise": 300000,
  "expiresAt": "2026-12-10T12:05:00Z"
}
```
- Errors: `400` invalid input, `404` event or any seat not in event, `409` seat held/booked, `429` rate limit exceeded.

### `DELETE /api/holds/{holdId}?userId=user-123` -> `204 No Content`
Also accepts `X-User-Id` header if `userId` query param is omitted. Errors: `400` missing `userId`, `403` wrong owner, `404` hold not found, `409` hold already `CONFIRMED`.

### `POST /api/bookings` -> `201 Created` *(or `200 OK` on idempotent retry)*
- Required Header: `Idempotency-Key` (`1..128` non-blank chars)
- Request: `{ "holdId": "550e8400-e29b-41d4-a716-446655440000", "userId": "user-123", "userEmail": "alice@example.com" }`
- Response:
```json
{
  "bookingId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "holdId": "550e8400-e29b-41d4-a716-446655440000",
  "eventId": 1,
  "userId": "user-123",
  "userEmail": "alice@example.com",
  "status": "CONFIRMED",
  "totalPaise": 300000,
  "seats": [
    { "seatId": 1, "rowLabel": "A", "seatNumber": 1, "tier": "VIP", "pricePaise": 150000 }
  ],
  "createdAt": "2026-12-10T12:01:30Z"
}
```

### `GET /api/bookings/{bookingId}` & `POST /api/bookings/{bookingId}/cancel` -> `200 OK`
Returns the exact Booking DTO above (`status: "CANCELLED"` after cancel; `409` if already cancelled).

### `POST /api/events/{eventId}/simulate` -> `200 OK`
- Request: `{ "seatId": 1, "concurrency": 50 }` (`concurrency`: `2..100`)
- Response (`winnerUserId` is `null` if `succeeded == 0`):
```json
{
  "seatId": 1,
  "totalRequests": 50,
  "succeeded": 1,
  "conflicts": 49,
  "rateLimited": 0,
  "winnerUserId": "sim-user-17",
  "p50Ms": 14,
  "p95Ms": 38,
  "maxMs": 52
}
```
- Errors: `400` invalid concurrency, `404` event or seat not found in event.

### `GET /api/events/{eventId}/stream` (`text/event-stream`)
- Event name: `seat_updated`
- Payload JSON (`reason`: `HELD`, `RELEASED`, `EXPIRED`, `BOOKED`, `CANCELLED`):
```json
{
  "eventId": 1,
  "reason": "HELD",
  "seats": [
    { "id": 1, "status": "HELD", "holdId": "550e8400-e29b-41d4-a716-446655440000", "holdExpiresAt": "2026-12-10T12:05:00Z" }
  ],
  "timestamp": "2026-12-10T12:00:00Z"
}
```

### RFC 7807 Error Contract (`ProblemDetail`)
Every non-2xx error returns `application/problem+json` with `type`, `title`, `status`, `detail`, `timestamp`:
- `400` — `https://seatlock.dev/errors/validation-error`
- `403` — `https://seatlock.dev/errors/forbidden`
- `404` — `https://seatlock.dev/errors/not-found`
- `409` — `https://seatlock.dev/errors/seat-conflict`, `hold-expired`, `hold-already-confirmed`, `idempotency-conflict`, `booking-already-cancelled`
- `429` — `https://seatlock.dev/errors/rate-limit-exceeded` *(includes `Retry-After` header)*

## 6. Frontend Specification (Phase 2 — After Backend Is Green)

1. **Event Switcher & Live Stats Bar:** Switch between seeded events; display live `availableCount`, `heldCount`, `bookedCount`, and `revenuePaise` (formatted as `₹`).
2. **Interactive 2D Seat Map:** Color-coded grid (`AVAILABLE`, `HELD`, `BOOKED`, `SELECTED`). Hover tooltip displays `tier`, formatted price, and remaining hold seconds.
3. **Hold & Checkout Drawer:**
   - Displays selected seats (capped at `6`) + subtotal + **Hold Selected Seats** button.
   - Once held: live ticking `MM:SS` countdown, **Release Hold** button, email input, **Confirm Booking** button (auto-generates UUID `Idempotency-Key`), and a **"Test Duplicate Checkout Retry"** button that submits the same `Idempotency-Key` twice and displays both HTTP responses.
4. **Live Multi-Tab Sync:** Subscribes to `GET /api/events/{eventId}/stream` via `EventSource` and patches matching `seat.id` entries in place on `seat_updated`.
5. **Concurrency Stress-Test Panel:** Seat selector + concurrency slider (`10 / 25 / 50`) + **Run Simulation** button rendering `succeeded`, `conflicts`, `winnerUserId`, and `p50Ms / p95Ms / maxMs`.

## 7. Backend-First Milestone Plan

| Milestone | Scope | Verification Gate |
| :--- | :--- | :--- |
| **M1: Core Inventory & Locking** | `docker-compose.yml` (Postgres + Redis), Spring Boot skeleton, `V1__init.sql`, `GET /events`, `GET /seats`, deadlock-safe `POST /holds`, CORS config. | `mvn test` passes; `curl` confirms `201` on first hold and `409` on contention. |
| **M2: Checkout, Idempotency & Expiry** | `V2__bookings_and_audit.sql`, `POST /bookings` (with `Idempotency-Key` race handling), `DELETE /holds/{id}`, `POST /bookings/{id}/cancel`, `@Scheduled` sweeper, `ProblemDetail` handler. | Integration tests prove idempotent retry, hold expiry reclamation (`ttl=2s`), ownership `403`, and audit rows. |
| **M3: Concurrency Proof & Simulator** | `POST /simulate` (`ExecutorService` + `CountDownLatch`) + Testcontainers PostgreSQL JUnit suite (50 threads on 1 seat + opposing-order deadlock test + 10 concurrent identical `Idempotency-Key` checkouts). | 50-thread test asserts `succeeded == 1 && conflicts == 49` consistently across repeated runs. |
| **M4: Real-Time SSE + Redis** | Redis Pub/Sub broadcaster (`AFTER_COMMIT`), `GET /stream` (`SseEmitter` + 25s heartbeat), atomic Redis Lua rate limiter on `POST /holds` (`429` + `Retry-After`). | Two `curl -N` SSE clients receive `seat_updated` live; burst test triggers `429`. |
| **M5: React + TypeScript Frontend** | Vite + Tailwind UI consuming exact Section 5 DTOs: seat map, SSE sync, countdown checkout drawer, retry tester, and 50-user simulator panel. | End-to-end two-tab demo works cleanly with zero console errors; `npm run build` succeeds. |
| **M6: Polish & Reviewer Packaging** | Full-stack `docker-compose.yml`, OpenAPI/Swagger UI, crisp `README.md` with architecture diagram & horizontal scaling notes. | Fresh `docker compose up --build` works cleanly from scratch. |
