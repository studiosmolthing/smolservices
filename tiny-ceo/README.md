# Tiny CEO

A tiny pixel-art office where birbs answer customer tickets.

## Architecture

- `office-app`: React and Phaser frontend.
- `graphql-service`: GraphQL gateway for browser operations.
- `platform-service`: Java/Vert.x business logic, SQL migrations, public REST and private gRPC.
- `event-worker`: routing and asynchronous jobs.
- `contracts`: shared Protobuf, GraphQL and public API contracts.

## Delivery

1. Foundation: contracts, database migration, build structure.
2. Playable office: recruit birbs, change availability, create chat/email, route, accept, reply and close.
3. Event delivery: Kafka, transactional outbox and Debezium.
4. Settings, timeout scenarios, CEO access and guest isolation.
5. End-to-end tests, deployment and monitoring.

This branch introduces the foundation. It is not yet a runnable application. The approved product design and architecture are the implementation source of truth.
