# Public demo safety gate

This is a **private preview**. Rate limits and admission caps reduce abuse but do not make the app ready for public exposure.

## Limits

| Guard | Default |
| --- | --- |
| Bootstrap per peer / global | 10 / 40 requests per minute, finite burst |
| GraphQL per peer / global | 4 / 25 requests per second, finite burst |
| Ingress concurrent requests | 8 per peer, 32 global |
| MySQL transactions per platform instance | 16, fail fast when busy |
| Guest accounts | 50 active, 250 retained |
| Sessions per guest account | 8 total, including expired rows |

Compose exposes only the local ingress. Existing guest sessions can resume at capacity. Retained guest cap intentionally blocks new admissions once storage is full, until cleanup exists. The database-scoped admission lock is released by physical connection close after commit: if adopting connection pooling, explicitly release it **after** the transaction.

The ingress does not trust arbitrary forwarded-client-IP headers. Behind a TLS proxy, configure real-IP trust for that exact proxy or apply client-level limits at the edge. The inner limits still bound aggregate traffic. Access logging is disabled; do not log cookies, bodies, customer names, or ticket content.

## Hosting requirements

- Deploy a separate empty/synthetic demo database, not an owner's actual office.
- Keep database and gRPC endpoints private.
- HTTPS reverse proxy; `PUBLIC_DEMO=true`, `COOKIE_SECURE=true`, exact HTTPS `PUBLIC_ORIGIN`.
- Generate unique secrets; do not embed them in Git, images, URLs, logs, or browser code.
- Add disk/CPU/memory/429/5xx alerts, resource limits and a stop switch; confirm hosting charges and DNS/TLS setup before exposing a port.
- Do not enter real names, emails, credentials or sensitive content in the demo.
- Public deployment still requires the cleanup and bounded offer-retry work below.

## Safe guest cleanup (not implemented)

1. Re-read all current FK constraints and CDC contracts after feature migrations. Cleanup only expired **PUBLIC** accounts; never select CEO or non-expiring accounts.
2. Select bounded batches (e.g. 5 accounts) using an expiry index; lock and recheck account type/expiry. Lock its owned workspaces, mark retired and revoke sessions. Clear active workspace pointer in the same transaction. Normal guest mutations must reject retired workspaces; routing must skip them.
3. For each workspace, verify ownership and clear `tickets.active_offer_id`. Delete scoped messages, offers, tickets; routing cursors, channel capacities, birb sessions and work spots; birbs, policies, appearance, destinations, rooms, then states. Recheck ordering after schema changes. Remove the account's sessions before deleting workspace rows and finally the account. Do not use global deletes or disable FK checks.
4. Outbox retention needs its own safety gate: once CDC is enabled, purge only events confirmed delivered/obsolete under the retention policy. Ensure no downstream replay resurrects deleted demo data.
5. Use small transactions, retry deadlocks, report bounded progress and stop on unexpected ownership/FK errors. Test with disposable data: active guest + expired guest + CEO sentinels; stale-token replay, concurrent routing and session issuance; repeated cleanup and interrupted cleanup; preserved active/CEO rows.
6. Prevent infinite offer cycling while nobody is connected: bound retry attempts, add cooldown and require an explicit eligible-presence change to resume. Test idle offer growth. Until this and cleanup pass, **do not publish**.

## Checks

`GuestLimitsTest` exercises caps, concurrent admission, session expiry and TLS configuration against disposable MySQL. `npm test` checks poll scheduling/backoff. The Playwright `polling.spec.js` exercises the actual running app with one injected transient outage. After normal end-to-end tests, run `python3 tests/e2e/public_limits.py` in disposable Compose to prove rate limiting, including spoofed forwarded-IP headers.
