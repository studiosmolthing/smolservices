# Tiny CEO

A tiny pixel-art office where birbs answer customer tickets.

## Play the private preview

Requirements: Docker with Compose (or GitHub Codespaces). From this repository:

```sh
cd tiny-ceo
./run-local.sh
```

Open http://localhost:8080. In Codespaces, forward port 8080 privately and open the forwarded HTTPS link. A stopped Codespace must be resumed; this is not persistent hosting.

1. Recruit Lulu and set her **Online**.
2. Open **Ask a birb**, create a chat or email using a fictional `.test` email.
3. Open the Inbox, accept Lulu's ticket, reply and close.
4. Watch reserved capacity release and queued work route again.

## Services

| Service | Role |
| --- | --- |
| office-app | React/Phaser, responsive office, installable PWA |
| graphql-service | GraphQL gateway to private gRPC |
| platform-service | Java/Vert.x, state, tickets, routing and MySQL transactions |
| event-worker | Durable routing and expired-offer polling via gRPC |
| mysql | Liquibase-managed database |

The browser caches static assets only. Writes require the running backend. The current preview is isolated per automatic guest session. No real customer data or email delivery.

## Verify

```sh
python3 tests/e2e/smoke.py
cd tests/e2e
npm ci
npx playwright install chromium
npm test
```

Java contract/unit/real-MySQL tests and UI unit/build tests run in GitHub Actions. The Compose integration workflow exercises the real stack on desktop and mobile and keeps screenshots/test reports.

## Next phases

- Kafka + Debezium CDC, richer presence/timeout and settings, customer replies and channel conversion.
- CEO login/read-only view, guest cleanup and abuse controls.
- Public API and hosting, monitoring, scalable Kubernetes configuration.

This is the first vertical slice, not the entire RFC. It is not yet a public deployment.
