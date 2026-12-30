# Bounded offer retry

An unaccepted offer must not create new database rows forever while a virtual laptop remains online.

| Event | Action |
| --- | --- |
| First offer missed | Release capacity, keep ticket queued, retry after 5s |
| Second missed | Release capacity, retry after 15s |
| Third missed | Release capacity, pause automatic retries |
| New eligible birb or explicit close frees eligible capacity | Start a fresh retry budget for that channel |
| Heartbeat, unrelated ticket, automatic expiry release | Ordinary wake only; do not reset the paused budget |
| Chat is inactive | Keep the ticket but stop live-chat routing per existing rule |

The ticket is never closed by the retry cap. `retryPaused` tells the customer and Inbox that routing is waiting for availability to change.

## Durable state and recovery

- `routing_cursor.eligibility_version`: increments only on a genuine improvement in channel eligibility or an explicit user close that frees an eligible slot. Future capacity-increase settings should increment it too.
- `tickets.offer_eligibility_version`, `offer_attempts`, `offer_retry_at`: persisted retry epoch, attempts in that epoch, and due timestamp.
- Every reservation, release, counter update, retry decision and outbox write uses the workspace transaction lock.
- Due timestamps are consumed once. With no available capacity, the ticket waits for a normal wake rather than repeatedly scanning a completed timer.
- A new eligibility epoch can bypass an old cooldown. It does not reset the ticket's attempt count until an actual new offer is reserved.
- Migration defaults existing queued tickets to a new retry budget; an existing active offer counts as attempt one.

## Trade-off

Three offers are allowed per genuine eligibility/capacity epoch (including the first offer). A paused ticket can stay queued with online birbs until someone changes availability or finishes other work. This is intentional: no automated offer/output amplification when nobody responds. User-triggered changes can create fresh offers, so public ingress limits, guest cleanup and outbox retention still matter. Future manual retry should be a separately authorized, rate-limited action.

## Test evidence expected

Advance DB deadlines deterministically, including two concurrent worker drains. Confirm one release per offer, no re-offer during cooldown, no outbox growth after the third miss despite heartbeats/new tickets, resumed offer after explicit eligible capacity or presence improvement, and no repeated timer scan when a slot stays full.
