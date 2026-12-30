# Tiny CEO REST API

The [OpenAPI contract](tiny-ceo-v1.yaml) is the developer-facing REST interface.
It is currently intended for the private demo only; it does not provision or publish a host.

## How it works

- Start an isolated office session and a customer session using the same cookie jar.
- Office session: read the workspace, recruit and update birbs, accept and manage tickets.
- Customer session: create fictional tickets. Use a `.test` email address; no real email is sent.
- Unsafe requests require JSON and `X-Tiny-Request: 1`. HTTPS callers must send an exact matching `Origin`; local HTTP callers may omit it, but any supplied value must match.
- Versions are decimal strings. Use caller-generated UUIDs for resources/messages so supported retries return the existing result.
- Both the REST and gRPC façades use the same domain stores, access checks and MySQL transactions.

## Curl example

Run the existing Docker Compose stack, then use Bash with `curl`, `jq` and `python3`.
This creates a fresh, isolated guest workspace with synthetic data.

```bash
set -euo pipefail
origin=http://localhost:8080
jar=$(mktemp)
trap 'rm -f "$jar"' EXIT
api() {
  curl --fail-with-body -sS -b "$jar" -c "$jar" \
    -H "Origin: $origin" -H "Content-Type: application/json" \
    -H "X-Tiny-Request: 1" "$origin/api/v1/$1" "${@:2}"
}
uid() { python3 -c 'import uuid; print(uuid.uuid4())'; }
api guest-sessions -d '{}'
api customer-sessions -d '{}'

birb=$(uid)
bird=$(api birbs -d "{\"birbId\":\"$birb\",\"name\":\"Lulu\",\"species\":\"cockatiel\",\"colour\":\"lutino\"}")
version=$(jq -r .version <<< "$bird")
api "birbs/$birb/state" -X PATCH -d "{\"state\":\"ONLINE\",\"version\":\"$version\"}"

ticket=$(uid)
message=$(uid)
api tickets -d "{\"ticketId\":\"$ticket\",\"firstMessageId\":\"$message\",\"channel\":\"CHAT\",\"customerName\":\"Guest\",\"customerEmail\":\"demo@example.test\",\"subject\":\"Seeds\",\"message\":\"Hello birb!\"}"

# Wait for the running routing worker to reserve an offer.
offered=
for attempt in $(seq 1 30); do
  offered=$(api office | jq -c --arg id "$ticket" '.tickets[] | select(.id == $id and .routingPhase == "OFFERED")')
  [ -n "$offered" ] && break
  sleep 1
done
if [ -z "$offered" ]; then echo "No offer received"; exit 1; fi
offer=$(jq -r .offerId <<< "$offered")
version=$(jq -r .version <<< "$offered")
api "tickets/$ticket/accept" -d "{\"offerId\":\"$offer\",\"version\":\"$version\"}"
reply=$(api "tickets/$ticket/messages" -d "{\"messageId\":\"$(uid)\",\"birbId\":\"$birb\",\"body\":\"Seeds are here!\"}")
version=$(jq -r .version <<< "$reply")
api "tickets/$ticket/close" -d "{\"version\":\"$version\"}"
api office | jq '.birbs[] | {name, chatUsed, emailUsed}'
```

Expected: the final ticket is closed and the birb's `chatUsed` returns to zero.

## Error codes

| Status | Meaning |
| --- | --- |
| 400 | Invalid JSON, input or version |
| 401 | Missing, wrong-role or expired session |
| 403 | Forbidden or unsafe request |
| 404 | Resource not found in this workspace |
| 409 | Stale version, ID conflict or invalid lifecycle transition |
| 413 | Request exceeds body limit |
| 429 | Demo resource limit reached |
| 500 | Operation unavailable |

This contract covers the initial core-state and ticket lifecycle slice. Later presence or settings fields, additional operations, production developer authentication, pagination and webhooks are separate work.
