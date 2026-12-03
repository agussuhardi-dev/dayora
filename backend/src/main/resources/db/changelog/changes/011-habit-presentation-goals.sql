--liquibase formatted sql

--changeset dayora:011-habit-presentation-goals
ALTER TABLE habit
    ADD COLUMN emoji varchar(16),
    ADD COLUMN daily_target_minutes integer,
    ADD CONSTRAINT ck_habit_daily_target CHECK (daily_target_minutes BETWEEN 1 AND 1440);
