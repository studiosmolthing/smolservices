# Platform service

Java / Vert.x business operations and private gRPC. MySQL remains the source of truth.

- Bootstrap endpoints: POST `/api/v1/guest-sessions`, POST `/api/v1/customer-sessions`, GET `/health/ready`.
- Requests to bootstrap must use JSON, `X-Tiny-Request: 1` and the same origin. The platform sets opaque HttpOnly cookies; only token hashes are stored.
- A workspace lock serializes state transitions and routing reservations. Capacity is reserved before an offer, released once when it expires or closes, and checked in MySQL.
- Round-robin cursor advances on each reservation. Worker invokes a bounded drain; no Kafka publication yet. Each change saves its event in the SQL outbox for eventual CDC.
- Core states remain fixed, with optional custom states. Away birbs receive asynchronous email, not chat. Offline birbs receive neither. Desk overflow opens annex/studio.
- Private preview limits per workspace: 24 birbs, 200 tickets, 100 messages per ticket, 4,000 messages per workspace, 2,000 characters per message and 750,000 UTF-8 message bytes total. This bounds the current single-snapshot API. Customer email must end in `.test`; no real email is sent.
- Optional [CEO Google OIDC login and read-only visitor view](docs/ceo-login.md) are gated by explicit HTTPS configuration.
- Pagination, WebSocket and developer REST expansion are planned for later phases.

## Virtual presence

- Laptop connection is independent of availability. Closing stops chat offers immediately and starts the disconnect deadline (30s by default). Reopening cancels the deadline; the current state is retained.
- Leaving the desk leaves state unchanged and starts the idle timer (10 minutes by default); returning cancels the timer. An explicit state change also clears idle. Reopening away starts a fresh idle timer.
- A worker tick updates open virtual-laptop heartbeats every 10s, processes due disconnect and idle rules within a workspace transaction, and applies the configured state or Offline if no target exists. The browser is not a heartbeat source.
- Chat becomes inactive after 1h without interaction. Pending offers are released and not reoffered; assigned conversations keep their slot until closure. A reply reactivates an assigned chat.

## Office settings

- Core Online, Away and Offline are fixed and always listed first. Create up to 12 active custom states, each with its colour, channel eligibility and destination action.
- Custom state changes update affected birbs and release only pending offers that are no longer eligible. Deleting an in-use state moves those birbs Offline, resets its policy references, and preserves assigned ticket reservations.
- Chat/email capacity defaults to 5; change either to 0–20 only if every existing reservation fits. Increases wake eligible queued work.
- Idle and disconnect durations use seconds (0 disables). Disabling clears pending deadlines; changing a nonzero duration affects new deadlines, while pending deadlines keep their original time and use the latest valid target. Re-enabling a disabled rule starts tracking on the next relevant laptop or desk activity, rather than retroactively scheduling existing presence. Missing targets fall back to Offline.
- State and policy changes persist to the settings event outbox; affected birbs also emit their own events. Deleted state names may be recreated with a new ID.

## Birb and ticket lifecycle

- Edit a birb using its current version. Remove it after UI confirmation: free its desk/destination, stop timers, release active reservations once, requeue active tickets and retain history. Inactive unassigned Chat waits for a new customer message.
- Customer follow-up uses the customer's own scoped session and stable message UUID. A new message can reactivate inactive Chat and reopen Pending; assigned slots remain allocated. Closed is terminal.
- End Chat defaults to Close. The customer confirms both ticket and policy versions; changing either requires fresh confirmation before mutation. If conversion is enabled and the end-chat policy says Convert, the same ticket becomes Email with its original history; the old Chat slot is released and Email routing starts. An office birb can also convert an eligible non-Closed Chat explicitly.
- Edit/remove and close/convert retries do not double-apply allocations. Historical messages include the sender name from retained birb and ticket records. Each workspace is limited to 200 lifetime recruits (active or removed), with at most 24 active work spots.

## Tests

Unit tests validate inputs, UUIDs, version checks and UTF-8 budgets. Run the MySQL-backed integration tests against a disposable schema by providing `DB_TEST_URL`, `DB_TEST_USER`, `DB_TEST_PASSWORD` during Maven tests. They cover real migrations, race-safe routing, capacity, retries, message-ID conflicts, snapshot limits, guest isolation, deterministic presence deadlines, independent heartbeats, chat inactivity, custom state lifecycle, policy constraints, removal/reallocation, scoped follow-up and channel conversion.

Developer REST API: [OpenAPI contract and curl walkthrough](../contracts/openapi/README.md). The initial private REST contract exposes core-state and ticket operations; newer settings, presence and lifecycle operations use GraphQL/gRPC.

Expired synthetic guest data: [disabled-by-default cleanup and retention safeguards](../docs/guest-expiry-cleanup.md).
