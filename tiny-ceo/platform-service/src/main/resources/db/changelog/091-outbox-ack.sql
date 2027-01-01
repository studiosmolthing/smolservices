--liquibase formatted sql
--changeset ceo:091-outbox-ack
-- Separate retention evidence: the Debezium-captured event_outbox must not be updated.
CREATE TABLE event_outbox_ack (
  event_id BINARY(16) PRIMARY KEY,
  acknowledged_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  INDEX ix_outbox_ack_retention(acknowledged_at,event_id),
  FOREIGN KEY(event_id) REFERENCES event_outbox(event_id) ON DELETE CASCADE
);
