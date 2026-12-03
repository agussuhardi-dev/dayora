--liquibase formatted sql

--changeset dayora:013-login-session-push
ALTER TABLE push_device_token ADD COLUMN login_session_id char(36)
    REFERENCES spring_session(session_id) ON DELETE CASCADE ON UPDATE CASCADE;
CREATE INDEX ix_push_login_session ON push_device_token (login_session_id) WHERE login_session_id IS NOT NULL;
