--liquibase formatted sql

--changeset dayora:baseline-03-focus-tracking-habits
CREATE TABLE focus_session (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    task_id uuid,
    state varchar(20) NOT NULL,
    duration_seconds bigint NOT NULL,
    active_duration_seconds bigint DEFAULT 0 NOT NULL,
    started_at timestamptz NOT NULL,
    running_since timestamptz,
    ended_at timestamptz,
    mode varchar(20) DEFAULT 'NORMAL' NOT NULL,
    phase varchar(20) DEFAULT 'FOCUS' NOT NULL,
    completed_focus_count integer DEFAULT 0 NOT NULL,
    focus_duration_minutes integer DEFAULT 25 NOT NULL,
    short_break_duration_minutes integer DEFAULT 5 NOT NULL,
    long_break_duration_minutes integer DEFAULT 15 NOT NULL,
    workspace_id uuid NOT NULL,
    cycles_before_long_break integer DEFAULT 4 NOT NULL,
    CONSTRAINT ck_focus_cycles CHECK (cycles_before_long_break BETWEEN 1 AND 12),
    CONSTRAINT ck_focus_state CHECK (state IN ('RUNNING', 'PAUSED', 'COMPLETED', 'CANCELLED')),
    CONSTRAINT ck_focus_mode CHECK (mode IN ('NORMAL', 'POMODORO')),
    CONSTRAINT ck_focus_phase CHECK (phase IN ('FOCUS', 'SHORT_BREAK', 'LONG_BREAK')),
    CONSTRAINT ck_focus_clock CHECK ((state = 'RUNNING') = (running_since IS NOT NULL)
        AND ((state IN ('COMPLETED', 'CANCELLED')) = (ended_at IS NOT NULL))),
    CONSTRAINT ck_focus_duration CHECK (duration_seconds > 0 AND active_duration_seconds >= 0
        AND completed_focus_count >= 0 AND focus_duration_minutes BETWEEN 1 AND 1440
        AND short_break_duration_minutes BETWEEN 1 AND 1440 AND long_break_duration_minutes BETWEEN 1 AND 1440),
    CONSTRAINT focus_session_pkey PRIMARY KEY (id),
    CONSTRAINT uq_focus_owner_workspace_id UNIQUE (owner_id, workspace_id, id),
    CONSTRAINT fk_focus_owner FOREIGN KEY (owner_id) REFERENCES app_user(id),
    CONSTRAINT fk_focus_task_same_workspace FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES task(owner_id, workspace_id, id),
    CONSTRAINT fk_focus_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id)
);
CREATE INDEX ix_focus_owner_workspace_started ON focus_session (owner_id, workspace_id, started_at);
CREATE UNIQUE INDEX uq_focus_active_owner ON focus_session (owner_id) WHERE state IN ('RUNNING', 'PAUSED');
CREATE INDEX ix_focus_pomodoro_running ON focus_session (running_since) WHERE state = 'RUNNING' AND mode = 'POMODORO';

CREATE TABLE time_entry (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    focus_session_id uuid,
    task_id uuid,
    duration_seconds bigint NOT NULL,
    started_at timestamptz NOT NULL,
    ended_at timestamptz NOT NULL,
    workspace_id uuid NOT NULL,
    source varchar(16) NOT NULL DEFAULT 'FOCUS',
    revision bigint NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    deleted_at timestamptz,
    CONSTRAINT fk_time_focus_scope FOREIGN KEY (owner_id, workspace_id, focus_session_id) REFERENCES focus_session(owner_id, workspace_id, id),
    CONSTRAINT ck_time_source CHECK ((source = 'FOCUS' AND focus_session_id IS NOT NULL)
        OR (source = 'MANUAL' AND focus_session_id IS NULL)),
    CONSTRAINT ck_time_range CHECK (ended_at >= started_at AND duration_seconds >= 0
        AND (source <> 'MANUAL' OR (ended_at > started_at AND duration_seconds > 0
            AND duration_seconds = floor(extract(epoch FROM ended_at - started_at))))),
    CONSTRAINT ck_time_revision CHECK (revision > 0),
    CONSTRAINT time_entry_focus_session_id_key UNIQUE (focus_session_id),
    CONSTRAINT time_entry_pkey PRIMARY KEY (id),
    CONSTRAINT uq_time_owner_workspace_id UNIQUE (owner_id, workspace_id, id),
    CONSTRAINT fk_time_entry_owner FOREIGN KEY (owner_id) REFERENCES app_user(id),
    CONSTRAINT fk_time_task_same_workspace FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES task(owner_id, workspace_id, id),
    CONSTRAINT fk_time_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id)
);
CREATE INDEX ix_time_owner_workspace_started ON time_entry (owner_id, workspace_id, started_at);

CREATE TABLE habit (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    name varchar(200) NOT NULL,
    color varchar(32),
    frequency varchar(20) NOT NULL,
    weekdays varchar(32),
    archived boolean DEFAULT false NOT NULL,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    updated_at timestamptz DEFAULT now() NOT NULL,
    deleted_at timestamptz,
    CONSTRAINT ck_habit_frequency CHECK ((frequency = 'DAILY' AND weekdays IS NULL)
        OR (frequency = 'WEEKLY' AND weekdays IS NOT NULL AND length(btrim(weekdays)) > 0)),
    CONSTRAINT ck_habit_name CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_habit_color CHECK (color ~ '^#[0-9A-Fa-f]{6}$'),
    CONSTRAINT ck_habit_revision CHECK (revision > 0),
    CONSTRAINT habit_pkey PRIMARY KEY (id),
    CONSTRAINT uq_habit_owner_id UNIQUE (owner_id, id),
    CONSTRAINT fk_habit_owner FOREIGN KEY (owner_id) REFERENCES app_user(id),
    CONSTRAINT fk_habit_workspace FOREIGN KEY (owner_id, workspace_id) REFERENCES workspace(owner_id, id)
);
CREATE INDEX ix_habit_scope ON habit (owner_id, workspace_id) WHERE deleted_at IS NULL;

CREATE TABLE habit_log (
    habit_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    completed_date date NOT NULL,
    created_at timestamptz DEFAULT now() NOT NULL,
    CONSTRAINT habit_log_pkey PRIMARY KEY (habit_id, completed_date),
    CONSTRAINT fk_habit_log_habit FOREIGN KEY (owner_id, habit_id) REFERENCES habit(owner_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_habit_log_owner FOREIGN KEY (owner_id) REFERENCES app_user(id)
);
CREATE INDEX ix_habit_log_owner_date ON habit_log (owner_id, completed_date);
