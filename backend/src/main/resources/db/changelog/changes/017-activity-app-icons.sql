--liquibase formatted sql

--changeset dayora:017-activity-app-icons
CREATE TABLE activity_app_icon (
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    target varchar(253) NOT NULL,
    png bytea NOT NULL CHECK (octet_length(png) BETWEEN 1 AND 16384),
    PRIMARY KEY (owner_id, target)
);

CREATE INDEX ix_activity_event_app_icon
    ON activity_event (owner_id, device_id, (coalesce(application, CASE WHEN target_type = 'APP' THEN target END)));
