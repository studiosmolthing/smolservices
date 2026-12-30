# Platform service

Java / Vert.x business operations and private gRPC. MySQL remains the source of truth.

- Bootstrap endpoints: POST `/api/v1/guest-sessions`, POST `/api/v1/customer-sessions`, GET `/health/ready`.
- Requests to bootstrap must use JSON, `X-Tiny-Request: 1` and the same origin. The platform sets opaque HttpOnly cookies; only token hashes are stored.
- A workspace lock serializes state transitions and routing reservations. Capacity is reserved before an offer, released once when it expires or closes, and checked in MySQL.
- Round-robin cursor advances on each reservation. Worker invokes a bounded drain; no Kafka publication yet. Each change saves its event in the SQL outbox for eventual CDC.
- Core states only. Away birbs receive asynchronous email, not chat. Offline birbs receive neither. Desk overflow opens annex/studio.
- Private preview limits per workspace: 24 birbs, 200 tickets, 100 messages per ticket, 2,000 characters per message and 750,000 UTF-8 message bytes total. This bounds the current single-snapshot API. Customer email must end in `.test`; no real email is sent.
- CEO login, public read-only CEO office, custom states, editable presence policies, channel conversion, pagination, WebSocket and public REST resource API are planned for later phases.

## Virtual presence

- Laptop connection is independent of availability. Closing stops chat offers immediately and starts the disconnect deadline (30s by default). Reopening cancels the deadline; the current state is retained.
- Leaving the desk leaves state unchanged and starts the idle timer (10 minutes by default); returning cancels the timer. An explicit state change also clears idle. Reopening away starts a fresh idle timer.
- A worker tick updates open virtual-laptop heartbeats every 10s, processes due disconnect and idle rules within a workspace transaction, and applies the configured state or Offline if no target exists. The browser is not a heartbeat source.
- Chat becomes inactive after 1h without interaction. Pending offers are released and not reoffered; assigned conversations keep their slot until closure. A reply reactivates an assigned chat.

## Tests

Unit tests validate inputs, UUIDs, version checks and UTF-8 budgets. Run the MySQL-backed integration tests against a disposable schema by providing `DB_TEST_URL`, `DB_TEST_USER`, `DB_TEST_PASSWORD` during Maven tests. They cover real migrations, race-safe routing, capacity, retries, message-ID conflicts, snapshot limits, guest isolation, deterministic presence deadlines, independent heartbeats and chat inactivity.
