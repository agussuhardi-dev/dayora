--liquibase formatted sql

--changeset dayora:008-habit-reminders
CREATE TABLE habit_reminder (
    habit_id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    local_time time(0) NOT NULL,
    next_fire_at timestamptz NOT NULL,
    CONSTRAINT fk_habit_reminder_habit FOREIGN KEY (owner_id, habit_id)
        REFERENCES habit(owner_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_habit_reminder_time CHECK (local_time < time '24:00:00')
);
CREATE INDEX ix_habit_reminder_due ON habit_reminder (next_fire_at, habit_id);

--rollback DROP TABLE habit_reminder;
