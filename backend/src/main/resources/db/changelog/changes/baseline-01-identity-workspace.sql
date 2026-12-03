--liquibase formatted sql

--changeset dayora:baseline-01-identity-workspace
CREATE TABLE app_user (
    id uuid NOT NULL,
    username varchar(120) NOT NULL,
    normalized_username varchar(120) NOT NULL,
    password_hash varchar(255) NOT NULL,
    role varchar(20) DEFAULT 'USER' NOT NULL,
    status varchar(20) DEFAULT 'ACTIVE' NOT NULL,
    timezone varchar(64) DEFAULT 'UTC' NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    updated_at timestamptz DEFAULT now() NOT NULL,
    CONSTRAINT app_user_pkey PRIMARY KEY (id),
    CONSTRAINT uq_app_user_normalized_username UNIQUE (normalized_username)
);

CREATE TABLE external_identity (
    issuer varchar(500) NOT NULL,
    subject varchar(500) NOT NULL,
    account_id uuid NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    CONSTRAINT pk_external_identity PRIMARY KEY (issuer, subject),
    CONSTRAINT uq_external_identity_account UNIQUE (account_id),
    CONSTRAINT fk_external_identity_account FOREIGN KEY (account_id) REFERENCES app_user(id)
);

CREATE TABLE workspace (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    name varchar(120) NOT NULL,
    created_at timestamptz NOT NULL,
    CONSTRAINT uq_workspace_owner_id UNIQUE (owner_id, id),
    CONSTRAINT uq_workspace_owner_name UNIQUE (owner_id, name),
    CONSTRAINT workspace_pkey PRIMARY KEY (id),
    CONSTRAINT fk_workspace_owner FOREIGN KEY (owner_id) REFERENCES app_user(id)
);

CREATE TABLE account_settings (
    owner_id uuid NOT NULL,
    revision bigint NOT NULL,
    settings jsonb NOT NULL,
    updated_at timestamptz DEFAULT now() NOT NULL,
    CONSTRAINT pk_account_settings PRIMARY KEY (owner_id),
    CONSTRAINT fk_account_settings_owner FOREIGN KEY (owner_id) REFERENCES app_user(id) ON DELETE CASCADE
);

CREATE TABLE account_event_counter (
    owner_id uuid NOT NULL,
    next_sequence bigint DEFAULT 1 NOT NULL,
    CONSTRAINT account_event_counter_pkey PRIMARY KEY (owner_id),
    CONSTRAINT fk_account_event_counter_owner FOREIGN KEY (owner_id) REFERENCES app_user(id)
);

CREATE TABLE spring_session (
    primary_id character(36) NOT NULL,
    session_id character(36) NOT NULL,
    creation_time bigint NOT NULL,
    last_access_time bigint NOT NULL,
    max_inactive_interval integer NOT NULL,
    expiry_time bigint NOT NULL,
    principal_name varchar(100),
    CONSTRAINT spring_session_pk PRIMARY KEY (primary_id)
);
CREATE UNIQUE INDEX spring_session_ix1 ON spring_session (session_id);
CREATE INDEX spring_session_ix2 ON spring_session (expiry_time);
CREATE INDEX spring_session_ix3 ON spring_session (principal_name);

CREATE TABLE spring_session_attributes (
    session_primary_id character(36) NOT NULL,
    attribute_name varchar(200) NOT NULL,
    attribute_bytes bytea NOT NULL,
    CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name),
    CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id) REFERENCES spring_session(primary_id) ON DELETE CASCADE
);
