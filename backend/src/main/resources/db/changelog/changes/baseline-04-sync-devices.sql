--liquibase formatted sql

--changeset dayora:baseline-04-sync-devices
CREATE TABLE sync_device (
    owner_id uuid NOT NULL,
    id uuid NOT NULL,
    last_seen_at timestamptz DEFAULT now() NOT NULL,
    CONSTRAINT sync_device_pkey PRIMARY KEY (owner_id, id),
    CONSTRAINT sync_device_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id)
);

CREATE TABLE sync_receipt (
    owner_id uuid NOT NULL,
    device_id uuid NOT NULL,
    operation_id uuid NOT NULL,
    request jsonb NOT NULL,
    response jsonb NOT NULL,
    CONSTRAINT sync_receipt_pkey PRIMARY KEY (owner_id, device_id, operation_id),
    CONSTRAINT sync_receipt_owner_id_device_id_fkey FOREIGN KEY (owner_id, device_id) REFERENCES sync_device(owner_id, id)
);

CREATE TABLE sync_entity (
    owner_id uuid NOT NULL,
    entity_type text NOT NULL,
    entity_id uuid NOT NULL,
    revision bigint NOT NULL,
    deleted boolean NOT NULL,
    payload jsonb NOT NULL,
    CONSTRAINT sync_entity_pkey PRIMARY KEY (owner_id, entity_type, entity_id),
    CONSTRAINT sync_entity_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id)
);

CREATE TABLE sync_change (
    owner_id uuid NOT NULL,
    cursor bigint NOT NULL,
    entity_type text NOT NULL,
    entity_id uuid NOT NULL,
    revision bigint NOT NULL,
    deleted boolean NOT NULL,
    payload jsonb NOT NULL,
    CONSTRAINT sync_change_pkey PRIMARY KEY (owner_id, cursor),
    CONSTRAINT sync_change_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id)
);

CREATE TABLE push_device_token (
    token_key varchar(64) NOT NULL,
    token varchar(4096) NOT NULL,
    owner_id uuid NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    platform varchar(16) DEFAULT 'ANDROID' NOT NULL,
    CONSTRAINT ck_push_token_platform CHECK (platform IN ('ANDROID', 'WEB')),
    CONSTRAINT push_device_token_pkey PRIMARY KEY (token_key),
    CONSTRAINT fk_push_token_owner FOREIGN KEY (owner_id) REFERENCES app_user(id) ON DELETE CASCADE
);
CREATE INDEX ix_push_token_owner ON push_device_token (owner_id);

CREATE TABLE wear_device (
    owner_id uuid NOT NULL,
    device_id varchar(120) NOT NULL,
    paired_at timestamptz DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT wear_device_pkey PRIMARY KEY (owner_id, device_id),
    CONSTRAINT wear_device_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id) ON DELETE CASCADE
);

CREATE TABLE wear_pairing_token (
    token_hash varchar(64) NOT NULL,
    owner_id uuid NOT NULL,
    device_id varchar(120) NOT NULL,
    expires_at timestamptz NOT NULL,
    CONSTRAINT wear_pairing_token_pkey PRIMARY KEY (token_hash),
    CONSTRAINT wear_pairing_token_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id) ON DELETE CASCADE
);

CREATE TABLE wear_command (
    owner_id uuid NOT NULL,
    operation_id uuid NOT NULL,
    device_id varchar(120) NOT NULL,
    payload_hash varchar(64) NOT NULL,
    response text NOT NULL,
    CONSTRAINT wear_command_pkey PRIMARY KEY (owner_id, operation_id),
    CONSTRAINT wear_command_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id) ON DELETE CASCADE
);
