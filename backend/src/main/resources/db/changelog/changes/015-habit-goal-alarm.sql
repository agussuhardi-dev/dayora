--liquibase formatted sql

--changeset dayora:015-habit-goal-alarm
ALTER TABLE habit_timer ADD COLUMN goal_alarm_at timestamptz, ADD COLUMN goal_alarm_sent_at timestamptz;
UPDATE habit_timer t SET goal_alarm_at = t.started_at + make_interval(mins => h.daily_target_minutes)
FROM habit h
WHERE h.owner_id = t.owner_id AND h.id = t.habit_id AND t.ended_at IS NULL
  AND h.daily_target_minutes > 0 AND t.started_at + make_interval(mins => h.daily_target_minutes) > now();
CREATE INDEX ix_habit_timer_pending_goal_alarm ON habit_timer (goal_alarm_at)
    WHERE goal_alarm_at IS NOT NULL AND goal_alarm_sent_at IS NULL;
