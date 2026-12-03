--liquibase formatted sql

--changeset dayora:012-activity splitStatements:false
CREATE TABLE activity_device (
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    id uuid NOT NULL,
    name varchar(100) NOT NULL,
    platform varchar(12) NOT NULL CHECK (platform IN ('ANDROID','MACOS','WINDOWS','LINUX','BROWSER')),
    sync_enabled boolean NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id,id)
);

CREATE TABLE activity_event (
    owner_id uuid NOT NULL,
    device_id uuid NOT NULL,
    id uuid NOT NULL,
    kind varchar(12) NOT NULL CHECK (kind IN ('USAGE','BLOCKED','STATE')),
    target_type varchar(12) NOT NULL CHECK (target_type IN ('APP','DOMAIN','FEATURE','DEVICE')),
    target varchar(253) NOT NULL,
    application varchar(253),
    category varchar(20) NOT NULL CHECK (category IN ('WORK','STUDY','COMMUNICATION','SOCIAL','ENTERTAINMENT','OTHER')),
    started_at timestamptz NOT NULL,
    ended_at timestamptz,
    span tstzrange GENERATED ALWAYS AS
        (tstzrange(started_at, coalesce(ended_at, started_at), CASE WHEN ended_at IS NULL THEN '[]' ELSE '[)' END)) STORED,
    PRIMARY KEY (owner_id,device_id,id),
    FOREIGN KEY (owner_id,device_id) REFERENCES activity_device(owner_id,id) ON DELETE CASCADE,
    CHECK ((kind IN ('USAGE','STATE') AND ended_at > started_at AND ended_at <= started_at+interval '24 hours')
        OR (kind='BLOCKED' AND ended_at IS NULL)),
    CHECK ((kind<>'BLOCKED') = (ended_at IS NOT NULL)),
    CHECK ((kind='STATE') = (target_type='DEVICE')),
    CHECK (application IS NULL OR target_type IN ('DOMAIN','FEATURE'))
);
CREATE INDEX ix_activity_event_owner_time ON activity_event (owner_id,started_at DESC,device_id,id);
CREATE INDEX ix_activity_event_state ON activity_event (owner_id,device_id,started_at) WHERE kind='STATE';
CREATE INDEX ix_activity_event_span ON activity_event USING gist (span);

CREATE TABLE activity_exclusion (
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    target_type varchar(12) NOT NULL CHECK (target_type IN ('APP','DOMAIN','FEATURE')),
    target varchar(253) NOT NULL,
    PRIMARY KEY (owner_id,target_type,target)
);

CREATE TABLE activity_purge (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    device_id uuid,
    span tstzrange NOT NULL,
    FOREIGN KEY (owner_id,device_id) REFERENCES activity_device(owner_id,id) ON DELETE CASCADE
);
CREATE INDEX ix_activity_purge_owner ON activity_purge (owner_id,device_id);

CREATE TABLE activity_rule (
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    id uuid NOT NULL,
    device_id uuid,
    target_type varchar(12) NOT NULL CHECK (target_type IN ('APP','DOMAIN','FEATURE')),
    target varchar(253) NOT NULL,
    mode varchar(20) NOT NULL CHECK (mode IN ('BLOCK_NOW','SCHEDULE','DAILY_LIMIT','SESSION_LIMIT','FOCUS')),
    enabled boolean NOT NULL,
    until_at timestamptz,
    timezone varchar(64),
    starts_at time,
    ends_at time,
    weekdays smallint[],
    limit_seconds integer CHECK (limit_seconds BETWEEN 1 AND 86400),
    revision bigint NOT NULL DEFAULT 1,
    PRIMARY KEY (owner_id,id),
    FOREIGN KEY (owner_id,device_id) REFERENCES activity_device(owner_id,id) ON DELETE CASCADE
);

CREATE TABLE activity_focus_period (
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    session_id uuid NOT NULL,
    started_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    ended_at timestamptz,
    PRIMARY KEY (session_id,started_at),
    FOREIGN KEY (owner_id,workspace_id,session_id) REFERENCES focus_session(owner_id,workspace_id,id) ON DELETE CASCADE,
    CHECK (expires_at >= started_at),
    CHECK (ended_at IS NULL OR ended_at BETWEEN started_at AND expires_at)
);
CREATE INDEX ix_activity_focus_period_owner ON activity_focus_period (owner_id,started_at);
INSERT INTO activity_focus_period(owner_id,workspace_id,session_id,started_at,expires_at)
SELECT owner_id,workspace_id,id,running_since,
       running_since+greatest(0,duration_seconds-active_duration_seconds)*interval '1 second'
FROM focus_session WHERE phase='FOCUS' AND state='RUNNING';

CREATE FUNCTION capture_activity_focus_period() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='UPDATE' THEN
        IF OLD.state='RUNNING' AND OLD.phase='FOCUS'
            AND (NEW.state<>'RUNNING' OR NEW.phase<>'FOCUS' OR NEW.running_since IS DISTINCT FROM OLD.running_since) THEN
            UPDATE activity_focus_period
            SET ended_at=greatest(started_at,least(expires_at,coalesce(NEW.ended_at,clock_timestamp())))
            WHERE session_id=OLD.id AND started_at=OLD.running_since AND ended_at IS NULL;
        END IF;
    END IF;
    IF NEW.state='RUNNING' AND NEW.phase='FOCUS' THEN
        INSERT INTO activity_focus_period(owner_id,workspace_id,session_id,started_at,expires_at)
        VALUES (NEW.owner_id,NEW.workspace_id,NEW.id,NEW.running_since,
                NEW.running_since+greatest(0,NEW.duration_seconds-NEW.active_duration_seconds)*interval '1 second')
        ON CONFLICT (session_id,started_at) DO NOTHING;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER capture_activity_focus_period AFTER INSERT OR UPDATE OF state,phase,running_since ON focus_session
    FOR EACH ROW EXECUTE FUNCTION capture_activity_focus_period();

CREATE FUNCTION activity_millis(periods tstzmultirange) RETURNS bigint LANGUAGE sql IMMUTABLE AS $$
    SELECT coalesce(floor(sum(extract(epoch from upper(period)-lower(period)))*1000),0)::bigint
    FROM unnest(periods) AS p(period)
$$;
