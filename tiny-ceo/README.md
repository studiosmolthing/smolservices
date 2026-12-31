# Tiny CEO

A tiny office where birbs work 9 to 5, handle difficult customers and take very important coffee breaks.

## Play the private preview

**GitHub Codespaces** (no local Docker installation needed):

1. [Create a Codespace](https://codespaces.new/studiosmolthing/smolservices?quickstart=1) or [resume one](https://github.com/codespaces).
2. In the terminal, run `bash tiny-ceo/run-local.sh` and wait for the containers to start.
3. Open the printed HTTPS URL or port **8080** in the Ports tab. Keep visibility **Private**.
4. After the Codespace stops, resume it and run the command again.

If the editor starts in recovery mode, use `Codespaces: Rebuild Container` (not a full rebuild), then try again. Codespaces is a temporary private preview, not permanent public hosting.

**Local** (Docker with Compose):

```sh
cd tiny-ceo
bash run-local.sh
```

Open http://localhost:8080 when ready. Check startup with `curl -fsS http://localhost:8080/health/ready`.

## Try it

- Recruit a birb, set them **Online**, change their profile and watch them walk to a desk. Tap props for a little fun.
- Open **Ask a birb**, create a chat or email using a fictional `.test` email, then accept, reply and close the ticket in the Inbox.
- Try custom states, laptop disconnect, idle timeouts, capacity, chat-to-email conversion and the light/dark theme. Reset the guest office only when you want a fresh one.
- **Mobile:** open the HTTPS app in Safari and use Share → Add to Home Screen (Open as Web App, if shown). On Android, use your browser’s Install app / Add to Home Screen option. Launch the installed app to open straight into game view; use **Play full screen** in a regular browser. Fit the whole room or swipe around in Detail view. **Exit game** or **Team** returns to office management. The static shell can work offline; server changes require connectivity. This is an in-app immersive view, not a request to hide browser chrome.

![Tiny CEO office with an online birb](docs/office-screenshot.webp)

## How it works

| Service | Role |
| --- | --- |
| office-app | React/Phaser, responsive office, installable PWA |
| graphql-service | GraphQL gateway to private gRPC |
| platform-service | Java/Vert.x, state, tickets, routing and MySQL transactions |
| event-worker | Durable routing, timers and expired-offer polling via gRPC |
| mysql | Liquibase-managed database |

The default preview uses MySQL-backed routing, polling for live updates and isolated guest sessions. The optional CDC stack supports WebSocket updates. No real customer data or email delivery. Optional CEO sign-in needs a configured Google OAuth client; real provider sign-in still needs verification.

## Explore locally

These optional experiments use local Docker, not the Codespaces preview:

- Kafka + Debezium CDC: `bash run-cdc.sh`. See [live office updates](docs/realtime.md).
- [REST API](contracts/openapi/README.md): OpenAPI contract and curl walkthrough.
- [Private Prometheus metrics](docs/metrics.md): aggregate health, traffic and latency.
- [Local Kubernetes](infra/kubernetes/README.md): manifests validated by API-server dry-run; real deployment remains separate.

## Verify locally

For local Compose only: install Python 3 and Node/npm, then run from `tiny-ceo` with the base stack running on disposable demo data:

```sh
python3 tests/e2e/smoke.py
cd tests/e2e
npm ci
npx playwright install chromium
npm test
```

[GitHub Actions](https://github.com/studiosmolthing/smolservices/actions) runs Java and MySQL tests, frontend build/tests, real desktop/mobile browser journeys and opt-in CDC/metrics checks.

## Hosting

Keep the preview private until the [public demo safety requirements](docs/public-demo-safety.md) are met, including isolated synthetic data, secure hosting, outbox retention and disk guards. Public hosting and real Google OAuth login still require separate setup and verification.

For an access-protected, persistent VM preview, see the [HTTPS VM setup](docs/private-vm-hosting.md). This keeps the preview database separate and does not enable a public demo.

## Birb art

The canonical [birb art workflow](docs/art/README.md) documents the approved PNG source poses, optimized WebP atlases, runtime manifest, and generator.
