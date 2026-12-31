# office-app

React + Phaser client for Tiny CEO. Uses the shared GraphQL contract and same-origin, cookie-based sessions. No fake API or seeded customer data in the production client.

## Local development

From `tiny-ceo`, use the Docker Compose stack to start the real gateway, backend and office. For frontend-only compilation:

```sh
cd office-app
npm ci
npm test
npm run build
```

- The pathfinding tests cover shortest paths, blocked routes and sprite resolution.
- `tests/ui-smoke.py` uses Playwright Chromium with isolated GraphQL fixtures for desktop/mobile interactions. It does **not** prove the backend works.
- To run it, install Python Playwright and its Chromium browser, build the app, then run `python tests/ui-smoke.py`. Screenshots are written to `test-results/`.
- The PWA precaches only the compiled static app, room blueprints and original sprite assets. API calls and private office data are never cached. The static shell is available offline after initial installation, but all business operations require the backend.

## Current scope

Recruit, edit and remove birbs; change core/custom states; simulate laptop disconnect/reconnect and walking away/returning; view roster/capacity; create chat/email tickets, accept, reply, change Open/Pending status, convert enabled chats to email and close. Customers can follow up and explicitly end a chat according to the office policy. Office settings support custom availability states, destination selection, channel eligibility, team capacity and idle/disconnect timeout policies. Theme and accent are saved to the office through the versioned appearance API. Unsaved changes are previews only; the device caches the last preference for bootstrap/offline use, and the server wins on reconnection. Advanced routing modes depend on later backend contracts. Virtual presence does not replace core availability; timeout policy changes are applied by the backend.

## Office motion

The visual layer uses the approved room blueprints without changing collision data or backend positions. A recruit animation is triggered only by a successful recruit response, then uses a walkable capsule-adjacent tile and the server's assigned destination. The runtime motion atlas is derived from the original layered boxing-bag and table-tennis art; coffee steam, plant sway and sports effects are cosmetic. Reduced-motion mode suppresses the animation and displays server positions directly. Keyboard-accessible office interaction buttons complement the map.

Public visitors can reset their demo office once from **Settings → Demo**. The
confirmation replaces the current workspace and reloads the app with the
rotated session, clearing local conversations. The old workspace is no longer
accessible and is retained for the expiry and cleanup policy. CEO accounts cannot reset, and reset is
never automatically retried after an uncertain network response.

### Birb motions

The approved v12 manifest supplies 19 drawn motions for eight bird variants. The room loads only the atlas required by each visible birb; team/recruit portraits share a small separate texture.

- Walking follows the real server-selected destination and BFS path. Available birds at desks type; rest/play destinations choose cosmetic poses.
- A newly routed ticket triggers the startled pose and preserves the existing clickable workstation `!` indicator.
- **Play with the office** → select a birb and motion for a cosmetic animation without changing its availability, position or tickets.
- Legacy lovebird colours retain their existing art; pigeon and light-grey cockatiel are additional valid recruit/profile variants.
- Reduced-motion mode uses stable poses, and hidden documents skip animation. Atlas URLs include the content version.
