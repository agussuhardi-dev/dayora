ALTER TABLE habit_timer DROP CONSTRAINT ck_habit_timer_source;
ALTER TABLE habit_timer ADD CONSTRAINT ck_habit_timer_source
    CHECK (source IN ('MANUAL', 'ANDROID_SLEEP_ESTIMATE', 'IOS_HEALTHKIT', 'WATCH_HEALTH_SERVICES'));
