--liquibase formatted sql
--changeset ceo:023-eligibility-epoch
ALTER TABLE routing_cursor ADD COLUMN eligibility_version BIGINT NOT NULL DEFAULT 0;

--changeset ceo:024-ticket-offer-retry
ALTER TABLE tickets
  ADD COLUMN offer_attempts SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  ADD COLUMN offer_eligibility_version BIGINT NOT NULL DEFAULT 0,
  ADD COLUMN offer_retry_at DATETIME(3);

--changeset ceo:025-ticket-offer-retry-index
CREATE INDEX ix_offer_retry ON tickets(workspace_id,offer_retry_at);

--changeset ceo:026-existing-active-offer-attempt
UPDATE tickets SET offer_attempts=1 WHERE routing_phase='OFFERED';
