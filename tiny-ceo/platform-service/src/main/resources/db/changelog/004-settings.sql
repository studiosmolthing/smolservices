--liquibase formatted sql
--changeset ceo:027-active-state-names
ALTER TABLE states
  DROP INDEX workspace_id,
  ADD COLUMN active_name VARCHAR(40) GENERATED ALWAYS AS (IF(deleted_at IS NULL,name,NULL)) STORED,
  ADD UNIQUE KEY uq_active_state_name(workspace_id,active_name);
