ALTER TABLE push_device_token DROP CONSTRAINT ck_push_token_platform;
ALTER TABLE push_device_token ADD CONSTRAINT ck_push_token_platform
    CHECK (platform IN ('ANDROID', 'ANDROID_FLUTTER', 'IOS', 'WEB'));

ALTER TABLE push_job ADD COLUMN token_platform character varying(16);
