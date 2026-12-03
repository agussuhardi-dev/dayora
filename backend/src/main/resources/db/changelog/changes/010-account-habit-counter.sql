--liquibase formatted sql

--changeset dayora:010-account-habit-counter
ALTER TABLE focus_session DROP CONSTRAINT fk_focus_habit_same_workspace;
ALTER TABLE focus_session ADD CONSTRAINT fk_focus_habit_owner
    FOREIGN KEY (owner_id, habit_id) REFERENCES habit(owner_id, id);
ALTER TABLE habit DROP CONSTRAINT uq_habit_owner_workspace_id;
ALTER TABLE habit DROP COLUMN workspace_id;
CREATE INDEX ix_habit_owner ON habit (owner_id) WHERE deleted_at IS NULL;
UPDATE habit SET revision=revision+1;

CREATE TABLE habit_timer (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    habit_id uuid NOT NULL,
    started_at timestamptz NOT NULL,
    ended_at timestamptz,
    CONSTRAINT fk_habit_timer_owner FOREIGN KEY (owner_id, habit_id) REFERENCES habit(owner_id, id),
    CONSTRAINT ck_habit_timer_clock CHECK (ended_at >= started_at)
);
CREATE UNIQUE INDEX uq_habit_timer_active ON habit_timer (owner_id) WHERE ended_at IS NULL;
CREATE INDEX ix_habit_timer_report ON habit_timer (owner_id, started_at);
