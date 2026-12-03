--liquibase formatted sql

--changeset dayora:006-habit-goals
CREATE TABLE habit_goal (
    habit_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    effective_week date NOT NULL,
    target_count smallint,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_habit_goal PRIMARY KEY (habit_id, effective_week),
    CONSTRAINT fk_habit_goal_habit FOREIGN KEY (owner_id, habit_id)
        REFERENCES habit(owner_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_habit_goal_week CHECK (isfinite(effective_week) AND extract(isodow FROM effective_week) = 1),
    CONSTRAINT ck_habit_goal_target CHECK (target_count BETWEEN 1 AND 7)
);

-- A null target marks deactivation from that week while preserving earlier targets.
COMMENT ON COLUMN habit_goal.target_count IS 'Weekly check-in target, or NULL for deactivation.';

--rollback DROP TABLE habit_goal;
