--liquibase formatted sql
--changeset ceo:demo-cleanup-marker-1
ALTER TABLE accounts ADD COLUMN is_demo_guest BOOLEAN NOT NULL DEFAULT FALSE;

--changeset ceo:demo-cleanup-expiry-index-1
CREATE INDEX ix_demo_guest_expiry ON accounts(type,is_demo_guest,expires_at,account_id);
