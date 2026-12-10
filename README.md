# SeatLock

SeatLock demonstrates event ticketing under contention. Pick seats on a live map, hold them for checkout, and run a simulation that sends competing hold requests against the same seat.

## Quickstart

With Docker and the Compose plugin running, start the stack from the repository root.

```sh
docker compose up --build
```

| Where | What you can do |
| --- | --- |
| [SeatLock frontend](http://localhost:5173/) | Select seats, place or release a hold, check out, or run the simulator. |
| [Swagger UI](http://localhost:8080/swagger-ui.html) | Browse endpoints and try API requests. |
| [OpenAPI JSON](http://localhost:8080/v3/api-docs) | Read the generated API specification. |

Compose starts PostgreSQL 16 and Redis 7, waits for their health checks, then starts the API and the frontend. Flyway applies the schema and seeds two events with 40 seats each on a fresh PostgreSQL volume. To stop the stack, run `docker compose down`. The named PostgreSQL volume keeps bookings across restarts.

### Try the demo

1. Open SeatLock in two tabs on the same event. Select up to six seats in the first tab and place a hold. The second tab shows the held seats as soon as the API commits the change.
2. Enter an email and try **Test duplicate checkout retry** on a fresh hold. The two requests use the same `Idempotency-Key` and return `201` and `200` with the same booking ID. Both tabs show the seats as booked.
3. Pick an available seat in the simulator and run 50 concurrent requests. Expect one successful hold and 49 conflicts, with the winning user and latency percentiles shown in the panel.

## Architecture

```mermaid
flowchart LR
    Browser[React frontend] -->|HTTP and SSE| Nginx[Nginx]
    Nginx -->|API and event stream| API[Spring Boot modular monolith]
    API -->|Transactions and row locks| Postgres[(PostgreSQL 16)]
    API -->|Lua hold quota and post-commit events| Redis[(Redis 7)]
    Redis -->|Seat updates to each replica| API
```

Nginx serves the built React app and proxies `/api` on the same origin. It streams SSE responses as they arrive. The backend uses client-supplied user IDs for hold and booking ownership in this local demo.

## Concurrency guarantees

- Holds are atomic. The backend deduplicates and sorts seat IDs, then locks PostgreSQL rows in ascending order with `SELECT FOR UPDATE`. Competing requests for an unavailable seat receive `409`.
- Expired holds become available to inventory reads and new holds immediately. The sweeper uses a partial index to reclaim expired seats, and audit rows commit with the state change.
- Checkout uses a unique `Idempotency-Key`. A retry for the same hold returns the same booking. If two inserts race, the losing transaction rolls back before the API reads the committed booking in a fresh transaction.
- Redis publishes seat updates after PostgreSQL commits. A Lua script enforces the per-user quota of 10 hold requests per 60 seconds, and the API returns `429` with `Retry-After` when the quota is exceeded.

## How to Scale Horizontally

Place multiple backend replicas behind a load balancer and point them at the same PostgreSQL and Redis instances. Keep database connection pools within PostgreSQL’s connection budget. Row locks and unique constraints enforce correctness across replicas, while the shared Redis counter enforces each user’s quota across requests that land on different replicas.

Each replica subscribes to Redis and sends seat updates to its own SSE clients. Configure the load balancer to stream responses and keep connections open through the 25-second heartbeat. On reconnect, the browser reloads inventory to catch up on changes that happened while it was disconnected.

## Verification

The backend tests use Testcontainers with PostgreSQL and Redis. With Docker running, use `mvn test` from `backend/`, or `./mvnw.cmd test` on Windows. From `frontend/`, use `npm ci` and `npm run build`. The Docker images provide Java and Node.js for the Compose quickstart.
