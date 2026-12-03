--liquibase formatted sql

--changeset dayora:009-focus-habits
ALTER TABLE habit ADD CONSTRAINT uq_habit_owner_workspace_id UNIQUE (owner_id, workspace_id, id);
ALTER TABLE focus_session
    ADD COLUMN habit_id uuid,
    ADD CONSTRAINT fk_focus_habit_same_workspace FOREIGN KEY (owner_id, workspace_id, habit_id)
        REFERENCES habit(owner_id, workspace_id, id),
    ADD CONSTRAINT ck_focus_activity CHECK (task_id IS NULL OR habit_id IS NULL);
CREATE INDEX ix_focus_habit_completion ON focus_session (owner_id, workspace_id, ended_at DESC, id)
    WHERE habit_id IS NOT NULL AND state = 'COMPLETED' AND phase = 'FOCUS';
