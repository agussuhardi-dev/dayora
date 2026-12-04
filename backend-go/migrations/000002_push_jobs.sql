CREATE TABLE push_job (
    job_key text PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    payload jsonb NOT NULL,
    token text,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ix_push_job_ready ON push_job (created_at, job_key);

CREATE FUNCTION enqueue_dayora_invalidation() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    owner uuid;
    event_type text;
BEGIN
    owner := CASE WHEN TG_OP = 'DELETE' THEN OLD.owner_id ELSE NEW.owner_id END;
    event_type := CASE WHEN TG_TABLE_NAME IN ('focus_session', 'habit_timer') THEN 'focus_invalidated'
                       ELSE 'sync_invalidated' END;
    IF NOT EXISTS (SELECT 1 FROM push_device_token WHERE owner_id = owner) THEN
        RETURN NULL;
    END IF;
    INSERT INTO push_job(job_key, owner_id, payload)
        VALUES (event_type || ':' || owner::text, owner, jsonb_build_object('type', event_type))
        ON CONFLICT (job_key) DO NOTHING;
    RETURN NULL;
END;
$$;

CREATE TRIGGER enqueue_focus_invalidation AFTER INSERT OR UPDATE ON focus_session
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_sync_invalidation AFTER INSERT ON sync_change
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_habit_invalidation AFTER INSERT OR UPDATE OF ended_at ON habit_timer
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_activity_rules_invalidation AFTER INSERT OR UPDATE OR DELETE ON activity_rule
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_activity_exclusion_invalidation AFTER INSERT OR DELETE ON activity_exclusion
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_activity_purge_invalidation AFTER INSERT ON activity_purge
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_task_status_invalidation AFTER INSERT OR UPDATE OR DELETE ON task_status
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_label_invalidation AFTER INSERT OR UPDATE OR DELETE ON label
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
CREATE TRIGGER enqueue_task_label_invalidation AFTER INSERT OR DELETE ON task_label
    FOR EACH ROW EXECUTE FUNCTION enqueue_dayora_invalidation();
