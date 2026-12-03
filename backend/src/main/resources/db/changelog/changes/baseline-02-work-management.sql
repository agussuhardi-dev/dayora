--liquibase formatted sql

--changeset dayora:baseline-02-work-management
CREATE TABLE project (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    color varchar(32),
    archived boolean DEFAULT false NOT NULL,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    updated_at timestamptz DEFAULT now() NOT NULL,
    deleted_at timestamptz,
    CONSTRAINT ck_project_name CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_project_revision CHECK (revision > 0),
    CONSTRAINT ck_project_color CHECK (color ~ '^#[0-9A-Fa-f]{6}$'),
    CONSTRAINT project_owner_id_workspace_id_id_key UNIQUE (owner_id, workspace_id, id),
    CONSTRAINT project_pkey PRIMARY KEY (id),
    CONSTRAINT fk_project_workspace FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id),
    CONSTRAINT project_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id)
);
CREATE INDEX ix_project_scope ON project (owner_id, workspace_id, deleted_at);

CREATE TABLE task_status (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    name varchar(120) NOT NULL,
    color varchar(20),
    category varchar(20) NOT NULL,
    "position" integer DEFAULT 0 NOT NULL,
    is_default boolean DEFAULT false NOT NULL,
    archived boolean DEFAULT false NOT NULL,
    CONSTRAINT task_status_category_check CHECK (category IN ('UNSTARTED', 'STARTED', 'COMPLETED', 'CANCELED')),
    CONSTRAINT task_status_name_check CHECK (length(btrim(name)) > 0),
    CONSTRAINT task_status_owner_id_workspace_id_id_key UNIQUE (owner_id, workspace_id, id),
    CONSTRAINT task_status_pkey PRIMARY KEY (id),
    CONSTRAINT task_status_workspace_id_name_key UNIQUE (workspace_id, name),
    CONSTRAINT task_status_owner_id_workspace_id_fkey FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id)
);
CREATE UNIQUE INDEX uq_task_status_default ON task_status (workspace_id) WHERE (is_default AND (NOT archived));
CREATE UNIQUE INDEX uq_task_status_workspace_name ON task_status (workspace_id, lower(name));

CREATE TABLE task (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    title varchar(240) NOT NULL,
    notes text,
    priority varchar(20) DEFAULT 'NONE' NOT NULL,
    due_date date,
    completed_at timestamptz,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    updated_at timestamptz DEFAULT now() NOT NULL,
    deleted_at timestamptz,
    workspace_id uuid NOT NULL,
    status varchar(20) DEFAULT 'TODO' NOT NULL,
    status_id uuid NOT NULL,
    project_id uuid,
    CONSTRAINT ck_task_status CHECK (status IN ('TODO', 'IN_PROGRESS', 'DONE', 'CANCELED') AND ((status = 'DONE') = (completed_at IS NOT NULL))),
    CONSTRAINT ck_task_revision CHECK (revision > 0),
    CONSTRAINT ck_task_title CHECK (length(btrim(title)) > 0),
    CONSTRAINT ck_task_priority CHECK (priority IN ('NONE', 'LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT task_pkey PRIMARY KEY (id),
    CONSTRAINT uq_task_owner_workspace_id UNIQUE (owner_id, workspace_id, id),
    CONSTRAINT fk_task_owner FOREIGN KEY (owner_id) REFERENCES app_user(id),
    CONSTRAINT fk_task_project FOREIGN KEY (owner_id, workspace_id, project_id) REFERENCES project(owner_id, workspace_id, id),
    CONSTRAINT fk_task_status_workspace FOREIGN KEY (owner_id, workspace_id, status_id) REFERENCES task_status(owner_id, workspace_id, id),
    CONSTRAINT fk_task_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id)
);
CREATE INDEX idx_task_owner_due_date ON task (owner_id, due_date);
CREATE INDEX idx_task_owner_updated ON task (owner_id, updated_at);
CREATE INDEX ix_task_status ON task (status_id);
CREATE INDEX ix_task_project ON task (project_id) WHERE project_id IS NOT NULL AND deleted_at IS NULL;

CREATE TABLE label (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    name varchar(120) NOT NULL,
    color varchar(7) NOT NULL,
    CONSTRAINT ck_label_color CHECK (color ~ '^#[0-9A-Fa-f]{6}$'),
    CONSTRAINT ck_label_name CHECK (name = btrim(name) AND length(name) > 0),
    CONSTRAINT label_pkey PRIMARY KEY (id),
    CONSTRAINT uq_label_scope_id UNIQUE (owner_id, workspace_id, id),
    CONSTRAINT fk_label_workspace FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id)
);
CREATE UNIQUE INDEX uq_label_workspace_normalized_name ON label (workspace_id, lower(name));

CREATE TABLE task_label (
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    task_id uuid NOT NULL,
    label_id uuid NOT NULL,
    CONSTRAINT pk_task_label PRIMARY KEY (task_id, label_id),
    CONSTRAINT fk_task_label_label FOREIGN KEY (owner_id, workspace_id, label_id) REFERENCES label(owner_id, workspace_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_task_label_task FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES task(owner_id, workspace_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_task_label_label ON task_label (label_id);

CREATE TABLE calendar_event (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    task_id uuid,
    title varchar(240) NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    timezone varchar(64) NOT NULL,
    category varchar(64),
    color varchar(32),
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    deleted_at timestamptz,
    workspace_id uuid NOT NULL,
    kind varchar(16) NOT NULL DEFAULT 'EVENT',
    project_id uuid,
    CONSTRAINT fk_calendar_project FOREIGN KEY (owner_id, workspace_id, project_id) REFERENCES project(owner_id, workspace_id, id),
    CONSTRAINT ck_calendar_kind CHECK (kind IN ('EVENT', 'TIME_BLOCK')),
    CONSTRAINT ck_calendar_title CHECK (length(btrim(title)) > 0),
    CONSTRAINT ck_calendar_range CHECK (ends_at > starts_at),
    CONSTRAINT ck_calendar_revision CHECK (revision > 0),
    CONSTRAINT calendar_event_pkey PRIMARY KEY (id),
    CONSTRAINT fk_calendar_owner FOREIGN KEY (owner_id) REFERENCES app_user(id),
    CONSTRAINT fk_calendar_task_same_workspace FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES task(owner_id, workspace_id, id),
    CONSTRAINT fk_calendar_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id)
);
CREATE INDEX ix_calendar_owner_time ON calendar_event (owner_id, starts_at) WHERE deleted_at IS NULL;
CREATE INDEX ix_calendar_workspace_time ON calendar_event (owner_id, workspace_id, starts_at) WHERE deleted_at IS NULL;

CREATE TABLE note (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    title varchar(240) NOT NULL,
    body text NOT NULL,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    updated_at timestamptz DEFAULT now() NOT NULL,
    deleted_at timestamptz,
    CONSTRAINT ck_note_revision CHECK (revision > 0),
    CONSTRAINT ck_note_title CHECK (length(btrim(title)) > 0),
    CONSTRAINT note_pkey PRIMARY KEY (id),
    CONSTRAINT fk_note_workspace FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id),
    CONSTRAINT note_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES app_user(id)
);
CREATE INDEX ix_note_scope ON note (owner_id, workspace_id, updated_at DESC, id) WHERE deleted_at IS NULL;
