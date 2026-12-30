--liquibase formatted sql
--changeset ceo:030-appearance-version
ALTER TABLE appearance ADD COLUMN version BIGINT NOT NULL DEFAULT 1;
