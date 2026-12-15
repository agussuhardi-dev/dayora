ALTER TABLE habit_timer
    DROP CONSTRAINT ck_habit_timer_source,
    ADD CONSTRAINT ck_habit_timer_source
        CHECK (source IN ('MANUAL', 'ANDROID_SLEEP_ESTIMATE', 'IOS_HEALTHKIT', 'WATCH_HEALTH_SERVICES'));

ALTER TABLE activity_device
    DROP CONSTRAINT activity_device_platform_check,
    ADD CONSTRAINT activity_device_platform_check
        CHECK (platform IN ('ANDROID', 'MACOS', 'WINDOWS', 'LINUX', 'BROWSER', 'WEAR_OS'));

ALTER TABLE activity_event
    DROP CONSTRAINT activity_event_target_type_check,
    ADD CONSTRAINT activity_event_target_type_check
        CHECK (target_type IN ('APP', 'DOMAIN', 'FEATURE', 'DEVICE', 'ACTIVITY'));

ALTER TABLE activity_event
    DROP CONSTRAINT activity_event_category_check,
    ADD CONSTRAINT activity_event_category_check
        CHECK (category IN ('WORK', 'STUDY', 'COMMUNICATION', 'SOCIAL', 'ENTERTAINMENT', 'EXERCISE', 'REST', 'OTHER'));
