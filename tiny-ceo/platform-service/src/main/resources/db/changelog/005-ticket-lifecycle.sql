--liquibase formatted sql
--changeset ceo:028-chat-end-mode
ALTER TABLE policies
  ADD COLUMN end_chat_mode ENUM('CLOSE','CONVERT') NOT NULL DEFAULT 'CLOSE',
  ADD CONSTRAINT ck_end_chat_conversion CHECK (end_chat_mode<>'CONVERT' OR convert_enabled);

--changeset ceo:029-conversion-identity
ALTER TABLE tickets ADD COLUMN converted_at DATETIME(3);
