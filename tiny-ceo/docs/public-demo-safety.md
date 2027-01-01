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

Compose exposes only the local ingress. Existing guest sessions can resume at capacity. Retained guest cap intentionally blocks new admissions once storage is full, unless explicitly marked expired guest rows are safely collected by the opt-in cleanup. The database-scoped admission lock is released by physical connection close after commit: if adopting connection pooling, explicitly release it **after** the transaction.

The ingress does not trust arbitrary forwarded-client-IP headers. Behind a TLS proxy, configure real-IP trust for that exact proxy or apply client-level limits at the edge. The inner limits still bound aggregate traffic. Ingress records fixed 429/5xx status codes only; request-context nginx error logs are suppressed. Do not log cookies, bodies, customer names, or ticket content.

## Hosting requirements

- Deploy a separate empty/synthetic demo database, not an owner's actual office.
- Keep database and gRPC endpoints private.
- HTTPS reverse proxy; `PUBLIC_DEMO=true`, `COOKIE_SECURE=true`, exact HTTPS `PUBLIC_ORIGIN`.
- Generate unique secrets; do not embed them in Git, images, URLs, logs, or browser code.
- Install the [VM resource guard and stop switch](vm-operations.md), monitor resource and ingress warnings, and confirm hosting charges and DNS/TLS setup before exposing a port.
- Do not enter real names, emails, credentials or sensitive content in the demo.
- Public deployment still requires real safety tests, outbox retention and the hosting decision below.

## Guest cleanup and offer retries

- [Expired synthetic guest cleanup](guest-expiry-cleanup.md): opt-in, 48-hour post-expiry grace by default, marker/type/ownership checks, bounded batches; never deletes undelivered outbox rows.
- [Bounded offer retries](offer-retry.md): three attempts per genuine eligibility epoch; missed offers back off and remain queued, never silently closed.
- Run real MySQL and full-stack tests for both changes before public exposure. Outbox acknowledgement-based retention and disk guard remain required.

## Checks

`GuestLimitsTest` exercises caps, concurrent admission, session expiry and TLS configuration against disposable MySQL. `npm test` checks poll scheduling/backoff. The Playwright `polling.spec.js` exercises the actual running app with one injected transient outage. After normal end-to-end tests, run `python3 tests/e2e/public_limits.py` in disposable Compose to prove rate limiting, including spoofed forwarded-IP headers.
