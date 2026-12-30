--liquibase formatted sql
--changeset ceo:001-schema
CREATE TABLE accounts (
  account_id BINARY(16) PRIMARY KEY,
  type ENUM('CEO','PUBLIC') NOT NULL,
  google_sub VARCHAR(255) UNIQUE,
  active_workspace_id BINARY(16),
  expires_at DATETIME(3),
  last_activity_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
);

--changeset ceo:002-schema
CREATE TABLE workspaces (
  workspace_id BINARY(16) PRIMARY KEY,
  account_id BINARY(16) NOT NULL,
  generation BIGINT NOT NULL,
  replaces_workspace_id BINARY(16),
  retired_at DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  UNIQUE(account_id,generation),
  UNIQUE(account_id,workspace_id),
  FOREIGN KEY(account_id) REFERENCES accounts(account_id)
);

--changeset ceo:003-schema
ALTER TABLE accounts ADD CONSTRAINT fk_active_workspace FOREIGN KEY(account_id,active_workspace_id) REFERENCES workspaces(account_id,workspace_id);

--changeset ceo:004-schema
CREATE TABLE sessions (
  session_id BINARY(16) PRIMARY KEY,
  account_id BINARY(16) NOT NULL,
  scope ENUM('OFFICE','CUSTOMER') NOT NULL,
  workspace_id BINARY(16),
  token_hash BINARY(32) NOT NULL UNIQUE,
  expires_at DATETIME(3) NOT NULL,
  revoked_at DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  FOREIGN KEY(account_id) REFERENCES accounts(account_id),
  FOREIGN KEY(account_id,workspace_id) REFERENCES workspaces(account_id,workspace_id),
  INDEX(expires_at)
);

--changeset ceo:005-schema
CREATE TABLE rooms (
  workspace_id BINARY(16) NOT NULL,
  room_id BINARY(16) NOT NULL,
  name VARCHAR(80) NOT NULL,
  map_key VARCHAR(80) NOT NULL,
  version BIGINT DEFAULT 1,
  create_hash BINARY(32),
  deleted_at DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,room_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id)
);

--changeset ceo:006-schema
CREATE TABLE states (
  workspace_id BINARY(16) NOT NULL,
  state_id BINARY(16) NOT NULL,
  name VARCHAR(40) NOT NULL,
  colour CHAR(7) NOT NULL,
  action_key VARCHAR(40) NOT NULL,
  destination_kind VARCHAR(40) NOT NULL,
  is_core BOOLEAN NOT NULL,
  chat_eligible BOOLEAN NOT NULL,
  email_eligible BOOLEAN NOT NULL,
  version BIGINT DEFAULT 1,
  create_hash BINARY(32),
  deleted_at DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,state_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  UNIQUE(workspace_id,name)
);

--changeset ceo:007-schema
CREATE TABLE destinations (
  workspace_id BINARY(16) NOT NULL,
  destination_id BINARY(16) NOT NULL,
  room_id BINARY(16) NOT NULL,
  kind VARCHAR(80) NOT NULL,
  action_key VARCHAR(40) NOT NULL,
  tile_x INT NOT NULL,
  tile_y INT NOT NULL,
  max_occupancy INT UNSIGNED NOT NULL,
  version BIGINT DEFAULT 1,
  create_hash BINARY(32),
  deleted_at DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,destination_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  FOREIGN KEY(workspace_id,room_id) REFERENCES rooms(workspace_id,room_id)
);

--changeset ceo:008-schema
CREATE TABLE birbs (
  workspace_id BINARY(16) NOT NULL,
  birb_id BINARY(16) NOT NULL,
  name VARCHAR(80) NOT NULL,
  breed VARCHAR(40) NOT NULL,
  colour VARCHAR(40) NOT NULL,
  state_id BINARY(16) NOT NULL,
  destination_id BINARY(16),
  version BIGINT NOT NULL DEFAULT 1,
  create_hash BINARY(32) NOT NULL,
  deleted_at DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,birb_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  FOREIGN KEY(workspace_id,state_id) REFERENCES states(workspace_id,state_id),
  FOREIGN KEY(workspace_id,destination_id) REFERENCES destinations(workspace_id,destination_id)
);

--changeset ceo:009-schema
CREATE TABLE work_spots (
  workspace_id BINARY(16) NOT NULL,
  spot_id BINARY(16) NOT NULL,
  room_id BINARY(16) NOT NULL,
  birb_id BINARY(16),
  kind ENUM('DESK','STANDING') NOT NULL,
  tile_x INT NOT NULL,
  tile_y INT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,spot_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  UNIQUE(workspace_id,birb_id),
  FOREIGN KEY(workspace_id,room_id) REFERENCES rooms(workspace_id,room_id),
  FOREIGN KEY(workspace_id,birb_id) REFERENCES birbs(workspace_id,birb_id)
);

--changeset ceo:010-schema
CREATE TABLE birb_sessions (
  workspace_id BINARY(16) NOT NULL,
  birb_id BINARY(16) NOT NULL,
  connected BOOLEAN NOT NULL,
  generation BIGINT NOT NULL DEFAULT 1,
  version BIGINT NOT NULL DEFAULT 1,
  last_heartbeat_at DATETIME(3),
  last_activity_at DATETIME(3),
  disconnect_due_at DATETIME(3),
  idle_due_at DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,birb_id),
  FOREIGN KEY(workspace_id,birb_id) REFERENCES birbs(workspace_id,birb_id),
  INDEX(idle_due_at,workspace_id,birb_id),
  INDEX(disconnect_due_at,workspace_id,birb_id)
);

--changeset ceo:011-schema
CREATE TABLE policies (
  workspace_id BINARY(16) PRIMARY KEY,
  routing_mode ENUM('ROUND_ROBIN','MOST_AVAILABLE') NOT NULL DEFAULT 'ROUND_ROBIN',
  chat_limit INT UNSIGNED NOT NULL DEFAULT 5,
  email_limit INT UNSIGNED NOT NULL DEFAULT 5,
  idle_seconds INT UNSIGNED DEFAULT 600,
  disconnect_seconds INT UNSIGNED DEFAULT 30,
  offer_seconds INT UNSIGNED DEFAULT 30,
  chat_inactive_seconds INT UNSIGNED DEFAULT 3600,
  idle_state_id BINARY(16),
  disconnect_state_id BINARY(16),
  convert_enabled BOOLEAN NOT NULL DEFAULT FALSE,
  version BIGINT NOT NULL DEFAULT 1,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  FOREIGN KEY(workspace_id,idle_state_id) REFERENCES states(workspace_id,state_id),
  FOREIGN KEY(workspace_id,disconnect_state_id) REFERENCES states(workspace_id,state_id)
);

--changeset ceo:012-schema
CREATE TABLE appearance (
  workspace_id BINARY(16) PRIMARY KEY,
  theme ENUM('BRIGHT','LIGHT','DARK') NOT NULL DEFAULT 'LIGHT',
  accent_color CHAR(7) NOT NULL DEFAULT '#526F87',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id)
);

--changeset ceo:013-schema
CREATE TABLE tickets (
  workspace_id BINARY(16) NOT NULL,
  ticket_id BINARY(16) NOT NULL,
  customer_account_id BINARY(16) NOT NULL,
  customer_name VARCHAR(80) NOT NULL,
  customer_email VARCHAR(255) NOT NULL,
  birb_id BINARY(16),
  active_offer_id BINARY(16),
  channel ENUM('CHAT','EMAIL') NOT NULL,
  status ENUM('NEW','OPEN','PENDING','CLOSED') NOT NULL,
  routing_phase ENUM('QUEUED','OFFERED','ASSIGNED','NONE') NOT NULL,
  subject VARCHAR(255),
  chat_active BOOLEAN NOT NULL,
  last_activity_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  chat_inactive_at DATETIME(3),
  version BIGINT NOT NULL DEFAULT 1,
  create_hash BINARY(32) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,ticket_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  FOREIGN KEY(customer_account_id,workspace_id) REFERENCES workspaces(account_id,workspace_id),
  FOREIGN KEY(workspace_id,birb_id) REFERENCES birbs(workspace_id,birb_id),
  INDEX ix_route(workspace_id,routing_phase,status,channel,created_at,ticket_id),
  INDEX(chat_active,chat_inactive_at,workspace_id,ticket_id)
);

--changeset ceo:014-schema
CREATE TABLE messages (
  workspace_id BINARY(16) NOT NULL,
  message_id BINARY(16) NOT NULL,
  ticket_id BINARY(16) NOT NULL,
  sender_type ENUM('CUSTOMER','BIRB') NOT NULL,
  sender_account_id BINARY(16),
  sender_birb_id BINARY(16),
  body TEXT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,message_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  FOREIGN KEY(workspace_id,ticket_id) REFERENCES tickets(workspace_id,ticket_id),
  FOREIGN KEY(sender_account_id,workspace_id) REFERENCES workspaces(account_id,workspace_id),
  FOREIGN KEY(workspace_id,sender_birb_id) REFERENCES birbs(workspace_id,birb_id),
  CONSTRAINT ck_sender CHECK ((sender_type='CUSTOMER' AND sender_account_id IS NOT NULL AND sender_birb_id IS NULL) OR (sender_type='BIRB' AND sender_birb_id IS NOT NULL AND sender_account_id IS NULL)),
  INDEX(workspace_id,ticket_id,created_at,message_id)
);

--changeset ceo:015-schema
CREATE TABLE offers (
  workspace_id BINARY(16) NOT NULL,
  offer_id BINARY(16) NOT NULL,
  ticket_id BINARY(16) NOT NULL,
  birb_id BINARY(16) NOT NULL,
  channel ENUM('CHAT','EMAIL') NOT NULL,
  status ENUM('OFFERED','ACCEPTED','DECLINED','EXPIRED','RELEASED') NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  released_at DATETIME(3),
  version BIGINT NOT NULL DEFAULT 1,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,offer_id),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  UNIQUE(workspace_id,ticket_id,offer_id),
  FOREIGN KEY(workspace_id,ticket_id) REFERENCES tickets(workspace_id,ticket_id),
  FOREIGN KEY(workspace_id,birb_id) REFERENCES birbs(workspace_id,birb_id),
  INDEX(status,expires_at,workspace_id,offer_id)
);

--changeset ceo:016-schema
ALTER TABLE tickets ADD CONSTRAINT fk_active_offer FOREIGN KEY(workspace_id,ticket_id,active_offer_id) REFERENCES offers(workspace_id,ticket_id,offer_id);

--changeset ceo:017-schema
CREATE TABLE channel_capacity (
  workspace_id BINARY(16) NOT NULL,
  birb_id BINARY(16) NOT NULL,
  channel ENUM('CHAT','EMAIL') NOT NULL,
  used INT UNSIGNED NOT NULL DEFAULT 0,
  max_slots INT UNSIGNED NOT NULL DEFAULT 5,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  CONSTRAINT ck_capacity CHECK (used <= max_slots),
  PRIMARY KEY(workspace_id,birb_id,channel),
  FOREIGN KEY(workspace_id,birb_id) REFERENCES birbs(workspace_id,birb_id)
);

--changeset ceo:018-schema
CREATE TABLE routing_cursor (
  workspace_id BINARY(16) NOT NULL,
  channel ENUM('CHAT','EMAIL') NOT NULL,
  last_birb_id BINARY(16),
  wake_version BIGINT NOT NULL DEFAULT 0,
  handled_version BIGINT NOT NULL DEFAULT 0,
  lease_token BINARY(16),
  lease_until DATETIME(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY(workspace_id,channel),
  FOREIGN KEY(workspace_id) REFERENCES workspaces(workspace_id),
  FOREIGN KEY(workspace_id,last_birb_id) REFERENCES birbs(workspace_id,birb_id)
);

--changeset ceo:019-schema
CREATE TABLE event_outbox (
  event_id BINARY(16) PRIMARY KEY,
  workspace_id BINARY(16) NOT NULL,
  aggregate_type VARCHAR(40) NOT NULL,
  aggregate_id BINARY(16) NOT NULL,
  aggregate_version BIGINT NOT NULL,
  event_type VARCHAR(80) NOT NULL,
  topic VARCHAR(80) NOT NULL,
  partition_key VARCHAR(160) NOT NULL,
  payload BLOB NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  INDEX(created_at),
  INDEX(workspace_id)
);
