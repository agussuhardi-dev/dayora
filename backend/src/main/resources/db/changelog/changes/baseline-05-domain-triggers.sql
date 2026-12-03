--liquibase formatted sql

--changeset dayora:baseline-05-domain-triggers splitStatements:false
CREATE FUNCTION seed_task_statuses() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO task_status (id, owner_id, workspace_id, name, category, color, position, is_default)
    SELECT gen_random_uuid(), NEW.owner_id, NEW.id, name, category, color, position, is_default
    FROM (VALUES
        ('To do', 'UNSTARTED', '#6d5dfc', 0, true),
        ('In progress', 'STARTED', '#3b82f6', 1, false),
        ('Done', 'COMPLETED', '#10b981', 2, false),
        ('Canceled', 'CANCELED', '#ef4444', 3, false)
    ) AS defaults(name, category, color, position, is_default);
    RETURN NEW;
END;
$$;

CREATE TRIGGER seed_task_statuses AFTER INSERT ON workspace
    FOR EACH ROW EXECUTE FUNCTION seed_task_statuses();

-- Older clients still exchange the legacy status alongside the custom status ID.
CREATE FUNCTION task_status_compatibility() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    selected_status task_status;
BEGIN
    IF NEW.status_id IS NULL THEN
        SELECT * INTO selected_status FROM task_status
        WHERE owner_id = NEW.owner_id AND workspace_id = NEW.workspace_id AND NOT archived
          AND category = CASE NEW.status WHEN 'TODO' THEN 'UNSTARTED' WHEN 'IN_PROGRESS' THEN 'STARTED'
              WHEN 'DONE' THEN 'COMPLETED' ELSE 'CANCELED' END
        ORDER BY position, id LIMIT 1;
        NEW.status_id := selected_status.id;
    ELSE
        SELECT * INTO selected_status FROM task_status
        WHERE owner_id = NEW.owner_id AND workspace_id = NEW.workspace_id AND id = NEW.status_id FOR SHARE;
    END IF;
    IF selected_status.id IS NULL THEN RAISE EXCEPTION 'status unavailable'; END IF;
    IF selected_status.archived AND (TG_OP = 'INSERT' OR NEW.status_id IS DISTINCT FROM OLD.status_id) THEN
        RAISE EXCEPTION 'status archived';
    END IF;
    NEW.status := CASE selected_status.category WHEN 'UNSTARTED' THEN 'TODO' WHEN 'STARTED' THEN 'IN_PROGRESS'
        WHEN 'COMPLETED' THEN 'DONE' ELSE 'CANCELED' END;
    NEW.completed_at := CASE WHEN selected_status.category = 'COMPLETED' THEN coalesce(NEW.completed_at, now()) ELSE NULL END;
    RETURN NEW;
END;
$$;

CREATE TRIGGER task_status_compatibility BEFORE INSERT OR UPDATE ON task
    FOR EACH ROW EXECUTE FUNCTION task_status_compatibility();

CREATE FUNCTION habit_log_sync_id(habit uuid, completed_on date) RETURNS uuid LANGUAGE sql IMMUTABLE AS $$
    SELECT md5(habit::text || ':' || (to_jsonb(completed_on) #>> '{}'))::uuid
$$;

CREATE FUNCTION sync_payload(row_data jsonb) RETURNS jsonb LANGUAGE sql IMMUTABLE AS $$
    SELECT jsonb_object_agg(
        (SELECT string_agg(CASE WHEN idx = 1 THEN part ELSE initcap(part) END, '' ORDER BY idx)
         FROM unnest(string_to_array(key, '_')) WITH ORDINALITY AS parts(part, idx)), value)
    FROM jsonb_each(row_data - 'owner_id')
$$;

CREATE FUNCTION sync_capture() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    row_data jsonb;
    owner uuid;
    entity uuid;
    entity_type_name text;
    entity_revision bigint;
    change_cursor bigint;
    is_deleted boolean;
    snapshot jsonb;
BEGIN
    row_data := CASE WHEN TG_OP = 'DELETE' THEN to_jsonb(OLD) ELSE to_jsonb(NEW) END;
    owner := (row_data->>'owner_id')::uuid;
    entity := CASE WHEN TG_TABLE_NAME = 'habit_log'
        THEN habit_log_sync_id((row_data->>'habit_id')::uuid, (row_data->>'completed_date')::date)
        ELSE coalesce((row_data->>'id')::uuid, owner) END;
    entity_type_name := CASE WHEN TG_TABLE_NAME = 'account_settings' THEN 'SETTINGS' ELSE upper(TG_TABLE_NAME) END;

    INSERT INTO account_event_counter (owner_id, next_sequence) VALUES (owner, 1) ON CONFLICT DO NOTHING;
    UPDATE account_event_counter SET next_sequence = next_sequence + 1 WHERE owner_id = owner
        RETURNING next_sequence - 1 INTO change_cursor;

    SELECT revision + 1 INTO entity_revision FROM sync_entity
        WHERE owner_id = owner AND entity_type = entity_type_name AND entity_id = entity;
    entity_revision := coalesce((row_data->>'revision')::bigint, entity_revision, 1);
    is_deleted := TG_OP = 'DELETE' OR row_data->>'deleted_at' IS NOT NULL;
    snapshot := sync_payload(row_data) || jsonb_build_object('id', entity, 'revision', entity_revision);

    INSERT INTO sync_entity (owner_id, entity_type, entity_id, revision, deleted, payload)
    VALUES (owner, entity_type_name, entity, entity_revision, is_deleted, snapshot)
    ON CONFLICT (owner_id, entity_type, entity_id) DO UPDATE
        SET revision = excluded.revision, deleted = excluded.deleted, payload = excluded.payload;
    INSERT INTO sync_change (owner_id, cursor, entity_type, entity_id, revision, deleted, payload)
    VALUES (owner, change_cursor, entity_type_name, entity, entity_revision, is_deleted, snapshot);
    RETURN NULL;
END;
$$;

DO $$
DECLARE
    source_table text;
BEGIN
    FOREACH source_table IN ARRAY ARRAY[
        'workspace', 'account_settings', 'task', 'project', 'calendar_event',
        'focus_session', 'time_entry', 'habit', 'habit_log', 'note'
    ] LOOP
        EXECUTE format('CREATE TRIGGER sync_capture AFTER INSERT OR UPDATE OR DELETE ON %I
            FOR EACH ROW EXECUTE FUNCTION sync_capture()', source_table);
    END LOOP;
END;
$$;
