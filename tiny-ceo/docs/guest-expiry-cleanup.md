# Expired demo guest cleanup

**Disabled by default.** Only enable in the dedicated synthetic demo with `ENABLE_GUEST_CLEANUP=true`. Do not run against real customer data. `GUEST_CLEANUP_GRACE_HOURS` defaults to 48 hours after account expiry (48–168 hours allowed).

## What is safe to delete?

A candidate must satisfy **all** of these, rechecked under the account row lock:

- PUBLIC account type, explicitly marked `is_demo_guest=true` during automatic guest bootstrap.
- No Google identity, non-null expiration older than the retention grace.
- Only its own workspace rows and sessions; never another account or a CEO account.

Existing records get `is_demo_guest=false` during migration and are never guessed/backfilled from their type. Use a fresh synthetic database for the public demo; legacy preview cleanup needs an explicit separate decision.

## Bounded maintenance

Every minute while enabled, a platform instance processes at most five accounts, at most two workspaces per account. A single account transaction:

1. Locks and revalidates the expired guest account (skip a contended account); locks its workspaces in ID order, clears the account's active pointer and retires owned workspaces.
2. Clears ticket active-offer pointers; deletes scoped messages, offers, tickets, routing cursors, capacities, sessions/work spots, birbs, settings, destinations, rooms and states in FK-safe order.
3. Deletes the workspace and its sessions. Removes the guest account only after all its workspaces are gone; larger accounts continue next tick.
4. On lock/constraint/ownership failure the account transaction rolls back. No foreign key checks are disabled. The maintenance timer logs only aggregate counts/errors, and retries on a later tick.

The normal workspace lock and worker re-check that the account is still active, unexpired and its active workspace is unchanged. Expired/replaced/deleted work is skipped even if selected before cleanup. Multiple cleanup instances serialize via DB row locks.

## Outbox retention is separate

Cleanup intentionally **never deletes event_outbox rows**, including unacknowledged Debezium records. Current events contain pseudonymous IDs/type/version, not names, emails or message bodies. Consumers must ignore missing/retired workspace events rather than recreate deleted data. Before public hosting, verify a delivery watermark/acknowledgement retention strategy against Kafka/Debezium, cap retained event volume and monitor disk; do not blindly delete old unpublished records.

## Test gate

Disposable real-MySQL tests verify disabled mode, marker/type/identity/grace safeguards, all child FK rows, unchanged outbox, stale token rejection, preserved active/CEO/legacy accounts and other guests, bounded batches and concurrent stale-worker/cleanup races. Run in isolated CI, never production. Public exposure still requires green safety tests and the hosting/retention decision.
