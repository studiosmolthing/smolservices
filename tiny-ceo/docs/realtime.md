# Live office updates (optional CDC mode)

**What it does:** When Lulu receives a ticket, the open office notices and reloads its own GraphQL data. No ticket contents, identifiers or customer details travel over the socket.

```mermaid
sequenceDiagram
  participant P as platform-service
  participant DB as MySQL
  participant D as Debezium
  participant K as Kafka
  participant G as graphql-service
  participant U as office-app
  P->>DB: Commit ticket + outbox event
  DB-->>D: Committed binlog
  D->>K: Binary DomainEvent (workspace key)
  K-->>G: New events
  G->>P: ResolveOfficeSession (private gRPC)
  P-->>G: Active workspace only
  G-->>U: office_changed
  U->>G: GraphQL office query
  G->>P: GetOffice (private gRPC)
  P-->>U: Scoped snapshot through GraphQL
```

1. Browser opens `/events` with its existing HttpOnly office cookie.
2. Gateway compares the browser Origin exactly, resolves the current workspace via private gRPC, and upgrades to WebSocket.
3. Each gateway sees **all new** events on the three domain topics, but notifies only connections in the matching workspace. The gateway revalidates the session before notifying.
4. React debounces notifications and refetches GraphQL. While connected it also polls every five seconds; otherwise the original one-second polling remains. Hidden or offline offices close the socket and pause fetching; existing HTTP failure backoff is preserved. Reconnect backoff caps at one minute.
5. Ping/pong detects broken connections; auth is rechecked periodically so expired or retired sessions close. WebSocket frames are bounded to 512 bytes; incoming application data is rejected. Ingress and gateway cap connections.

**Why a separate Kafka consumer group?** The event-worker processes durable routing work and commits offsets. WebSocket notifications are only refresh hints: every gateway has a unique noncommitting group, reads latest events, coalesces bursts and may drop notifications during overload or reconnect. Polling restores the latest database state; there is no duplicate routing execution.

**Local testing**
- DB-only Compose: normal functionality remains available; `/events` rejects upgrades while no CDC consumer is configured.
- Private CDC Compose: `./run-cdc.sh`, then `python tests/e2e/realtime-smoke.py` alongside the existing CDC smoke test. This exercises real proxy → native WebSocket → private auth → Kafka invalidation and checks two separate visitor workspaces, then rotates one actual guest session and checks stale-socket closure and denied reuse.
- Maven unit tests exercise a real Vert.x WebSocket handshake, invalid origin, invalid token, scoped notification and revocation with a fake session resolver.

Not a public-deployment approval. Production needs trusted ingress rate limiting, TLS, capacity/load checks and shared auth attempt state before gateway replication. Kubernetes DB-only manifests continue to use polling.

References: [Vert.x WebSocket](https://vertx.io/docs/apidocs/io/vertx/core/http/ServerWebSocketHandshake.html), [Kafka consumer API](https://kafka.apache.org/44/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html), [WebSocket API](https://developer.mozilla.org/en-US/docs/Web/API/WebSocket).
