--liquibase formatted sql
--changeset ceo:020-virtual-desk-presence
ALTER TABLE birb_sessions ADD COLUMN at_desk BOOLEAN NOT NULL DEFAULT TRUE;

--changeset ceo:021-presence-existing-location
UPDATE birb_sessions bs JOIN birbs b ON b.workspace_id=bs.workspace_id AND b.birb_id=bs.birb_id
SET bs.at_desk=(b.destination_id IS NULL);

--changeset ceo:022-virtual-heartbeat-index
CREATE INDEX ix_virtual_heartbeat ON birb_sessions(connected,last_heartbeat_at,workspace_id);
