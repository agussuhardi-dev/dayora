-- Dayora fresh PostgreSQL baseline. Apply in a transaction with search_path set to public.

-- Tables

CREATE TABLE public.account_event_counter (
    owner_id uuid NOT NULL,
    next_sequence bigint DEFAULT 1 NOT NULL
);

CREATE TABLE public.account_settings (
    owner_id uuid NOT NULL,
    revision bigint NOT NULL,
    settings jsonb NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.activity_app_icon (
    owner_id uuid NOT NULL,
    target character varying(253) NOT NULL,
    png bytea NOT NULL,
    CONSTRAINT activity_app_icon_png_check CHECK (((octet_length(png) >= 1) AND (octet_length(png) <= 16384)))
);

CREATE TABLE public.activity_device (
    owner_id uuid NOT NULL,
    id uuid NOT NULL,
    name character varying(100) NOT NULL,
    platform character varying(12) NOT NULL,
    sync_enabled boolean NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT activity_device_platform_check CHECK (((platform)::text = ANY ((ARRAY['ANDROID'::character varying, 'MACOS'::character varying, 'WINDOWS'::character varying, 'LINUX'::character varying, 'BROWSER'::character varying])::text[])))
);

CREATE TABLE public.activity_event (
    owner_id uuid NOT NULL,
    device_id uuid NOT NULL,
    id uuid NOT NULL,
    kind character varying(12) NOT NULL,
    target_type character varying(12) NOT NULL,
    target character varying(253) NOT NULL,
    application character varying(253),
    category character varying(20) NOT NULL,
    started_at timestamp with time zone NOT NULL,
    ended_at timestamp with time zone,
    span tstzrange GENERATED ALWAYS AS (tstzrange(started_at, COALESCE(ended_at, started_at),
CASE
    WHEN (ended_at IS NULL) THEN '[]'::text
    ELSE '[)'::text
END)) STORED,
    CONSTRAINT activity_event_category_check CHECK (((category)::text = ANY ((ARRAY['WORK'::character varying, 'STUDY'::character varying, 'COMMUNICATION'::character varying, 'SOCIAL'::character varying, 'ENTERTAINMENT'::character varying, 'OTHER'::character varying])::text[]))),
    CONSTRAINT activity_event_check CHECK (((((kind)::text = ANY ((ARRAY['USAGE'::character varying, 'STATE'::character varying])::text[])) AND (ended_at > started_at) AND (ended_at <= (started_at + '24:00:00'::interval))) OR (((kind)::text = 'BLOCKED'::text) AND (ended_at IS NULL)))),
    CONSTRAINT activity_event_check1 CHECK ((((kind)::text <> 'BLOCKED'::text) = (ended_at IS NOT NULL))),
    CONSTRAINT activity_event_check2 CHECK ((((kind)::text = 'STATE'::text) = ((target_type)::text = 'DEVICE'::text))),
    CONSTRAINT activity_event_check3 CHECK (((application IS NULL) OR ((target_type)::text = ANY ((ARRAY['DOMAIN'::character varying, 'FEATURE'::character varying])::text[])))),
    CONSTRAINT activity_event_kind_check CHECK (((kind)::text = ANY ((ARRAY['USAGE'::character varying, 'BLOCKED'::character varying, 'STATE'::character varying])::text[]))),
    CONSTRAINT activity_event_target_type_check CHECK (((target_type)::text = ANY ((ARRAY['APP'::character varying, 'DOMAIN'::character varying, 'FEATURE'::character varying, 'DEVICE'::character varying])::text[])))
);

CREATE TABLE public.activity_exclusion (
    owner_id uuid NOT NULL,
    target_type character varying(12) NOT NULL,
    target character varying(253) NOT NULL,
    CONSTRAINT activity_exclusion_target_type_check CHECK (((target_type)::text = ANY ((ARRAY['APP'::character varying, 'DOMAIN'::character varying, 'FEATURE'::character varying])::text[])))
);

CREATE TABLE public.activity_focus_period (
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    session_id uuid NOT NULL,
    started_at timestamp with time zone NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    ended_at timestamp with time zone,
    CONSTRAINT activity_focus_period_check CHECK ((expires_at >= started_at)),
    CONSTRAINT activity_focus_period_check1 CHECK (((ended_at IS NULL) OR ((ended_at >= started_at) AND (ended_at <= expires_at))))
);

CREATE TABLE public.activity_purge (
    id bigint NOT NULL,
    owner_id uuid NOT NULL,
    device_id uuid,
    span tstzrange NOT NULL
);

ALTER TABLE public.activity_purge ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.activity_purge_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);

CREATE TABLE public.activity_rule (
    owner_id uuid NOT NULL,
    id uuid NOT NULL,
    device_id uuid,
    target_type character varying(12) NOT NULL,
    target character varying(253) NOT NULL,
    mode character varying(20) NOT NULL,
    enabled boolean NOT NULL,
    until_at timestamp with time zone,
    timezone character varying(64),
    starts_at time without time zone,
    ends_at time without time zone,
    weekdays smallint[],
    limit_seconds integer,
    revision bigint DEFAULT 1 NOT NULL,
    CONSTRAINT activity_rule_limit_seconds_check CHECK (((limit_seconds >= 1) AND (limit_seconds <= 86400))),
    CONSTRAINT activity_rule_mode_check CHECK (((mode)::text = ANY ((ARRAY['BLOCK_NOW'::character varying, 'SCHEDULE'::character varying, 'DAILY_LIMIT'::character varying, 'SESSION_LIMIT'::character varying, 'FOCUS'::character varying])::text[]))),
    CONSTRAINT activity_rule_target_type_check CHECK (((target_type)::text = ANY ((ARRAY['APP'::character varying, 'DOMAIN'::character varying, 'FEATURE'::character varying])::text[])))
);

CREATE TABLE public.app_user (
    id uuid NOT NULL,
    username character varying(120) NOT NULL,
    normalized_username character varying(120) NOT NULL,
    password_hash character varying(255) NOT NULL,
    role character varying(20) DEFAULT 'USER'::character varying NOT NULL,
    status character varying(20) DEFAULT 'ACTIVE'::character varying NOT NULL,
    timezone character varying(64) DEFAULT 'UTC'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.calendar_event (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    task_id uuid,
    title character varying(240) NOT NULL,
    starts_at timestamp with time zone NOT NULL,
    ends_at timestamp with time zone NOT NULL,
    timezone character varying(64) NOT NULL,
    category character varying(64),
    color character varying(32),
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamp with time zone NOT NULL,
    updated_at timestamp with time zone NOT NULL,
    deleted_at timestamp with time zone,
    workspace_id uuid NOT NULL,
    kind character varying(16) DEFAULT 'EVENT'::character varying NOT NULL,
    project_id uuid,
    CONSTRAINT ck_calendar_kind CHECK (((kind)::text = ANY ((ARRAY['EVENT'::character varying, 'TIME_BLOCK'::character varying])::text[]))),
    CONSTRAINT ck_calendar_range CHECK ((ends_at > starts_at)),
    CONSTRAINT ck_calendar_revision CHECK ((revision > 0)),
    CONSTRAINT ck_calendar_title CHECK ((length(btrim((title)::text)) > 0))
);

CREATE TABLE public.external_identity (
    issuer character varying(500) NOT NULL,
    subject character varying(500) NOT NULL,
    account_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.focus_session (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    task_id uuid,
    state character varying(20) NOT NULL,
    duration_seconds bigint NOT NULL,
    active_duration_seconds bigint DEFAULT 0 NOT NULL,
    started_at timestamp with time zone NOT NULL,
    running_since timestamp with time zone,
    ended_at timestamp with time zone,
    mode character varying(20) DEFAULT 'NORMAL'::character varying NOT NULL,
    phase character varying(20) DEFAULT 'FOCUS'::character varying NOT NULL,
    completed_focus_count integer DEFAULT 0 NOT NULL,
    focus_duration_minutes integer DEFAULT 25 NOT NULL,
    short_break_duration_minutes integer DEFAULT 5 NOT NULL,
    long_break_duration_minutes integer DEFAULT 15 NOT NULL,
    workspace_id uuid NOT NULL,
    cycles_before_long_break integer DEFAULT 4 NOT NULL,
    habit_id uuid,
    CONSTRAINT ck_focus_activity CHECK (((task_id IS NULL) OR (habit_id IS NULL))),
    CONSTRAINT ck_focus_clock CHECK (((((state)::text = 'RUNNING'::text) = (running_since IS NOT NULL)) AND (((state)::text = ANY ((ARRAY['COMPLETED'::character varying, 'CANCELLED'::character varying])::text[])) = (ended_at IS NOT NULL)))),
    CONSTRAINT ck_focus_cycles CHECK (((cycles_before_long_break >= 1) AND (cycles_before_long_break <= 12))),
    CONSTRAINT ck_focus_duration CHECK (((duration_seconds > 0) AND (active_duration_seconds >= 0) AND (completed_focus_count >= 0) AND ((focus_duration_minutes >= 1) AND (focus_duration_minutes <= 1440)) AND ((short_break_duration_minutes >= 1) AND (short_break_duration_minutes <= 1440)) AND ((long_break_duration_minutes >= 1) AND (long_break_duration_minutes <= 1440)))),
    CONSTRAINT ck_focus_mode CHECK (((mode)::text = ANY ((ARRAY['NORMAL'::character varying, 'POMODORO'::character varying])::text[]))),
    CONSTRAINT ck_focus_phase CHECK (((phase)::text = ANY ((ARRAY['FOCUS'::character varying, 'SHORT_BREAK'::character varying, 'LONG_BREAK'::character varying])::text[]))),
    CONSTRAINT ck_focus_state CHECK (((state)::text = ANY ((ARRAY['RUNNING'::character varying, 'PAUSED'::character varying, 'COMPLETED'::character varying, 'CANCELLED'::character varying])::text[])))
);

CREATE TABLE public.habit (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    name character varying(200) NOT NULL,
    color character varying(32),
    frequency character varying(20) NOT NULL,
    weekdays character varying(32),
    archived boolean DEFAULT false NOT NULL,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    deleted_at timestamp with time zone,
    emoji character varying(16),
    daily_target_minutes integer,
    preset_key text,
    CONSTRAINT ck_habit_color CHECK (((color)::text ~ '^#[0-9A-Fa-f]{6}$'::text)),
    CONSTRAINT ck_habit_daily_target CHECK (((daily_target_minutes >= 1) AND (daily_target_minutes <= 1440))),
    CONSTRAINT ck_habit_frequency CHECK (((((frequency)::text = 'DAILY'::text) AND (weekdays IS NULL)) OR (((frequency)::text = 'WEEKLY'::text) AND (weekdays IS NOT NULL) AND (length(btrim((weekdays)::text)) > 0)))),
    CONSTRAINT ck_habit_name CHECK ((length(btrim((name)::text)) > 0)),
    CONSTRAINT ck_habit_revision CHECK ((revision > 0))
);

CREATE TABLE public.habit_goal (
    habit_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    effective_week date NOT NULL,
    target_count smallint,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT ck_habit_goal_target CHECK (((target_count >= 1) AND (target_count <= 7))),
    CONSTRAINT ck_habit_goal_week CHECK ((isfinite(effective_week) AND (EXTRACT(isodow FROM effective_week) = (1)::numeric)))
);

COMMENT ON COLUMN public.habit_goal.target_count IS 'Weekly check-in target, or NULL for deactivation.';

CREATE TABLE public.habit_log (
    habit_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    completed_date date NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.habit_reminder (
    habit_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    local_time time(0) without time zone NOT NULL,
    next_fire_at timestamp with time zone NOT NULL,
    CONSTRAINT ck_habit_reminder_time CHECK ((local_time < '24:00:00'::time without time zone))
);

CREATE TABLE public.habit_template (
    code text NOT NULL,
    category text NOT NULL,
    name text NOT NULL,
    name_id text NOT NULL,
    emoji text NOT NULL,
    daily_target_minutes integer,
    weekdays text,
    CONSTRAINT habit_template_daily_target_minutes_check CHECK (((daily_target_minutes >= 1) AND (daily_target_minutes <= 1440))),
    CONSTRAINT habit_template_weekdays_check CHECK ((weekdays ~ '^[1-7](,[1-7]){0,6}$'::text))
);

CREATE TABLE public.habit_timer (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    habit_id uuid NOT NULL,
    started_at timestamp with time zone NOT NULL,
    ended_at timestamp with time zone,
    source text DEFAULT 'MANUAL'::text NOT NULL,
    goal_alarm_at timestamp with time zone,
    goal_alarm_sent_at timestamp with time zone,
    CONSTRAINT ck_habit_timer_clock CHECK ((ended_at >= started_at)),
    CONSTRAINT ck_habit_timer_source CHECK ((source = ANY (ARRAY['MANUAL'::text, 'ANDROID_SLEEP_ESTIMATE'::text])))
);

CREATE TABLE public.label (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    name character varying(120) NOT NULL,
    color character varying(7) NOT NULL,
    CONSTRAINT ck_label_color CHECK (((color)::text ~ '^#[0-9A-Fa-f]{6}$'::text)),
    CONSTRAINT ck_label_name CHECK ((((name)::text = btrim((name)::text)) AND (length((name)::text) > 0)))
);

CREATE TABLE public.note (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    title character varying(240) NOT NULL,
    body text NOT NULL,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    deleted_at timestamp with time zone,
    body_format character varying(16) DEFAULT 'PLAIN_TEXT'::character varying NOT NULL,
    CONSTRAINT ck_note_body_format CHECK (((body_format)::text = ANY ((ARRAY['PLAIN_TEXT'::character varying, 'MARKDOWN'::character varying])::text[]))),
    CONSTRAINT ck_note_revision CHECK ((revision > 0)),
    CONSTRAINT ck_note_title CHECK ((length(btrim((title)::text)) > 0))
);

CREATE TABLE public.project (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    name character varying(160) NOT NULL,
    color character varying(32),
    archived boolean DEFAULT false NOT NULL,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    deleted_at timestamp with time zone,
    CONSTRAINT ck_project_color CHECK (((color)::text ~ '^#[0-9A-Fa-f]{6}$'::text)),
    CONSTRAINT ck_project_name CHECK ((length(btrim((name)::text)) > 0)),
    CONSTRAINT ck_project_revision CHECK ((revision > 0))
);

CREATE TABLE public.push_device_token (
    token_key character varying(64) NOT NULL,
    token character varying(4096) NOT NULL,
    owner_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    platform character varying(16) DEFAULT 'ANDROID'::character varying NOT NULL,
    login_session_id uuid,
    CONSTRAINT ck_push_token_platform CHECK (((platform)::text = ANY ((ARRAY['ANDROID'::character varying, 'WEB'::character varying])::text[])))
);

CREATE TABLE public.sync_change (
    owner_id uuid NOT NULL,
    cursor bigint NOT NULL,
    entity_type text NOT NULL,
    entity_id uuid NOT NULL,
    revision bigint NOT NULL,
    deleted boolean NOT NULL,
    payload jsonb NOT NULL
);

CREATE TABLE public.sync_device (
    owner_id uuid NOT NULL,
    id uuid NOT NULL,
    last_seen_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.sync_entity (
    owner_id uuid NOT NULL,
    entity_type text NOT NULL,
    entity_id uuid NOT NULL,
    revision bigint NOT NULL,
    deleted boolean NOT NULL,
    payload jsonb NOT NULL
);

CREATE TABLE public.sync_receipt (
    owner_id uuid NOT NULL,
    device_id uuid NOT NULL,
    operation_id uuid NOT NULL,
    request jsonb NOT NULL,
    response jsonb NOT NULL
);

CREATE TABLE public.task (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    title character varying(240) NOT NULL,
    notes text,
    priority character varying(20) DEFAULT 'NONE'::character varying NOT NULL,
    due_date date,
    completed_at timestamp with time zone,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    deleted_at timestamp with time zone,
    workspace_id uuid NOT NULL,
    status character varying(20) DEFAULT 'TODO'::character varying NOT NULL,
    status_id uuid CONSTRAINT task_status_id_not_null1 NOT NULL,
    project_id uuid,
    CONSTRAINT ck_task_priority CHECK (((priority)::text = ANY ((ARRAY['NONE'::character varying, 'LOW'::character varying, 'MEDIUM'::character varying, 'HIGH'::character varying])::text[]))),
    CONSTRAINT ck_task_revision CHECK ((revision > 0)),
    CONSTRAINT ck_task_status CHECK ((((status)::text = ANY ((ARRAY['TODO'::character varying, 'IN_PROGRESS'::character varying, 'DONE'::character varying, 'CANCELED'::character varying])::text[])) AND (((status)::text = 'DONE'::text) = (completed_at IS NOT NULL)))),
    CONSTRAINT ck_task_title CHECK ((length(btrim((title)::text)) > 0))
);

CREATE TABLE public.task_label (
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    task_id uuid NOT NULL,
    label_id uuid NOT NULL
);

CREATE TABLE public.task_status (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    name character varying(120) NOT NULL,
    color character varying(20),
    category character varying(20) NOT NULL,
    "position" integer DEFAULT 0 NOT NULL,
    is_default boolean DEFAULT false NOT NULL,
    archived boolean DEFAULT false NOT NULL,
    CONSTRAINT task_status_category_check CHECK (((category)::text = ANY ((ARRAY['UNSTARTED'::character varying, 'STARTED'::character varying, 'COMPLETED'::character varying, 'CANCELED'::character varying])::text[]))),
    CONSTRAINT task_status_name_check CHECK ((length(btrim((name)::text)) > 0))
);

CREATE TABLE public.time_entry (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    focus_session_id uuid,
    task_id uuid,
    duration_seconds bigint NOT NULL,
    started_at timestamp with time zone NOT NULL,
    ended_at timestamp with time zone NOT NULL,
    workspace_id uuid NOT NULL,
    source character varying(16) DEFAULT 'FOCUS'::character varying NOT NULL,
    revision bigint DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    deleted_at timestamp with time zone,
    CONSTRAINT ck_time_range CHECK (((ended_at >= started_at) AND (duration_seconds >= 0) AND (((source)::text <> 'MANUAL'::text) OR ((ended_at > started_at) AND (duration_seconds > 0) AND ((duration_seconds)::numeric = floor(EXTRACT(epoch FROM (ended_at - started_at)))))))),
    CONSTRAINT ck_time_revision CHECK ((revision > 0)),
    CONSTRAINT ck_time_source CHECK (((((source)::text = 'FOCUS'::text) AND (focus_session_id IS NOT NULL)) OR (((source)::text = 'MANUAL'::text) AND (focus_session_id IS NULL))))
);

CREATE TABLE public.wear_command (
    owner_id uuid NOT NULL,
    operation_id uuid NOT NULL,
    device_id character varying(120) NOT NULL,
    payload_hash character varying(64) NOT NULL,
    response text NOT NULL
);

CREATE TABLE public.wear_device (
    owner_id uuid NOT NULL,
    device_id character varying(120) NOT NULL,
    paired_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE public.wear_pairing_token (
    token_hash character varying(64) NOT NULL,
    owner_id uuid NOT NULL,
    device_id character varying(120) NOT NULL,
    expires_at timestamp with time zone NOT NULL
);

CREATE TABLE public.workspace (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    name character varying(120) NOT NULL,
    created_at timestamp with time zone NOT NULL
);

CREATE TABLE public.auth_session (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id uuid NOT NULL,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    device_name text NOT NULL,
    credential_version timestamptz NOT NULL,
    signed_in_at timestamptz NOT NULL DEFAULT now(),
    last_activity_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    UNIQUE (owner_id, id)
);

-- Functions

CREATE FUNCTION public.activity_millis(periods tstzmultirange) RETURNS bigint
    LANGUAGE sql IMMUTABLE
    AS $$
    SELECT coalesce(floor(sum(extract(epoch from upper(period)-lower(period)))*1000),0)::bigint
    FROM unnest(periods) AS p(period)
$$;

CREATE FUNCTION public.capture_activity_focus_period() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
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

CREATE FUNCTION public.habit_log_sync_id(habit uuid, completed_on date) RETURNS uuid
    LANGUAGE sql IMMUTABLE
    AS $$
    SELECT md5(habit::text || ':' || (to_jsonb(completed_on) #>> '{}'))::uuid
$$;

CREATE FUNCTION public.seed_default_habits(account uuid) RETURNS void
    LANGUAGE sql
    AS $$
    INSERT INTO habit (id, owner_id, name, frequency, emoji, preset_key)
    SELECT gen_random_uuid(), account, defaults.name, 'DAILY', defaults.emoji, defaults.key
    FROM (VALUES
        ('SLEEP', 'Sleep', '🛌', 'tidur'),
        ('SHOWER', 'Shower', '🚿', 'mandi'),
        ('EXERCISE', 'Exercise', '🏃', 'olahraga'),
        ('READ', 'Read', '📚', 'baca')
    ) AS defaults(key, name, emoji, local_name)
    WHERE NOT EXISTS (
        SELECT 1 FROM habit h WHERE h.owner_id=account AND
            (h.preset_key=defaults.key OR lower(btrim(h.name)) IN (lower(defaults.name), defaults.local_name))
    )
$$;

CREATE FUNCTION public.seed_default_habits_after_registration() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    PERFORM seed_default_habits(NEW.id);
    RETURN NEW;
END;
$$;

CREATE FUNCTION public.seed_task_statuses() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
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

CREATE FUNCTION public.sync_capture() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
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

CREATE FUNCTION public.sync_payload(row_data jsonb) RETURNS jsonb
    LANGUAGE sql IMMUTABLE
    AS $$
    SELECT jsonb_object_agg(
        (SELECT string_agg(CASE WHEN idx = 1 THEN part ELSE initcap(part) END, '' ORDER BY idx)
         FROM unnest(string_to_array(key, '_')) WITH ORDINALITY AS parts(part, idx)), value)
    FROM jsonb_each(row_data - 'owner_id')
$$;

CREATE FUNCTION public.task_status_compatibility() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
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


-- Keys and indexes

ALTER TABLE ONLY public.account_event_counter
    ADD CONSTRAINT account_event_counter_pkey PRIMARY KEY (owner_id);

ALTER TABLE ONLY public.activity_app_icon
    ADD CONSTRAINT activity_app_icon_pkey PRIMARY KEY (owner_id, target);

ALTER TABLE ONLY public.activity_device
    ADD CONSTRAINT activity_device_pkey PRIMARY KEY (owner_id, id);

ALTER TABLE ONLY public.activity_event
    ADD CONSTRAINT activity_event_pkey PRIMARY KEY (owner_id, device_id, id);

ALTER TABLE ONLY public.activity_exclusion
    ADD CONSTRAINT activity_exclusion_pkey PRIMARY KEY (owner_id, target_type, target);

ALTER TABLE ONLY public.activity_focus_period
    ADD CONSTRAINT activity_focus_period_pkey PRIMARY KEY (session_id, started_at);

ALTER TABLE ONLY public.activity_purge
    ADD CONSTRAINT activity_purge_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.activity_rule
    ADD CONSTRAINT activity_rule_pkey PRIMARY KEY (owner_id, id);

ALTER TABLE ONLY public.app_user
    ADD CONSTRAINT app_user_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.calendar_event
    ADD CONSTRAINT calendar_event_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.focus_session
    ADD CONSTRAINT focus_session_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.habit_log
    ADD CONSTRAINT habit_log_pkey PRIMARY KEY (habit_id, completed_date);

ALTER TABLE ONLY public.habit
    ADD CONSTRAINT habit_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.habit_reminder
    ADD CONSTRAINT habit_reminder_pkey PRIMARY KEY (habit_id);

ALTER TABLE ONLY public.habit_template
    ADD CONSTRAINT habit_template_pkey PRIMARY KEY (code);

ALTER TABLE ONLY public.habit_timer
    ADD CONSTRAINT habit_timer_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.label
    ADD CONSTRAINT label_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.note
    ADD CONSTRAINT note_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.account_settings
    ADD CONSTRAINT pk_account_settings PRIMARY KEY (owner_id);

ALTER TABLE ONLY public.external_identity
    ADD CONSTRAINT pk_external_identity PRIMARY KEY (issuer, subject);

ALTER TABLE ONLY public.habit_goal
    ADD CONSTRAINT pk_habit_goal PRIMARY KEY (habit_id, effective_week);

ALTER TABLE ONLY public.task_label
    ADD CONSTRAINT pk_task_label PRIMARY KEY (task_id, label_id);

ALTER TABLE ONLY public.project
    ADD CONSTRAINT project_owner_id_workspace_id_id_key UNIQUE (owner_id, workspace_id, id);

ALTER TABLE ONLY public.project
    ADD CONSTRAINT project_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.push_device_token
    ADD CONSTRAINT push_device_token_pkey PRIMARY KEY (token_key);

ALTER TABLE ONLY public.sync_change
    ADD CONSTRAINT sync_change_pkey PRIMARY KEY (owner_id, cursor);

ALTER TABLE ONLY public.sync_device
    ADD CONSTRAINT sync_device_pkey PRIMARY KEY (owner_id, id);

ALTER TABLE ONLY public.sync_entity
    ADD CONSTRAINT sync_entity_pkey PRIMARY KEY (owner_id, entity_type, entity_id);

ALTER TABLE ONLY public.sync_receipt
    ADD CONSTRAINT sync_receipt_pkey PRIMARY KEY (owner_id, device_id, operation_id);

ALTER TABLE ONLY public.task
    ADD CONSTRAINT task_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_status
    ADD CONSTRAINT task_status_owner_id_workspace_id_id_key UNIQUE (owner_id, workspace_id, id);

ALTER TABLE ONLY public.task_status
    ADD CONSTRAINT task_status_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_status
    ADD CONSTRAINT task_status_workspace_id_name_key UNIQUE (workspace_id, name);

ALTER TABLE ONLY public.time_entry
    ADD CONSTRAINT time_entry_focus_session_id_key UNIQUE (focus_session_id);

ALTER TABLE ONLY public.time_entry
    ADD CONSTRAINT time_entry_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.app_user
    ADD CONSTRAINT uq_app_user_normalized_username UNIQUE (normalized_username);

ALTER TABLE ONLY public.external_identity
    ADD CONSTRAINT uq_external_identity_account UNIQUE (account_id);

ALTER TABLE ONLY public.focus_session
    ADD CONSTRAINT uq_focus_owner_workspace_id UNIQUE (owner_id, workspace_id, id);

ALTER TABLE ONLY public.habit
    ADD CONSTRAINT uq_habit_owner_id UNIQUE (owner_id, id);

ALTER TABLE ONLY public.label
    ADD CONSTRAINT uq_label_scope_id UNIQUE (owner_id, workspace_id, id);

ALTER TABLE ONLY public.task
    ADD CONSTRAINT uq_task_owner_workspace_id UNIQUE (owner_id, workspace_id, id);

ALTER TABLE ONLY public.time_entry
    ADD CONSTRAINT uq_time_owner_workspace_id UNIQUE (owner_id, workspace_id, id);

ALTER TABLE ONLY public.workspace
    ADD CONSTRAINT uq_workspace_owner_id UNIQUE (owner_id, id);

ALTER TABLE ONLY public.workspace
    ADD CONSTRAINT uq_workspace_owner_name UNIQUE (owner_id, name);

ALTER TABLE ONLY public.wear_command
    ADD CONSTRAINT wear_command_pkey PRIMARY KEY (owner_id, operation_id);

ALTER TABLE ONLY public.wear_device
    ADD CONSTRAINT wear_device_pkey PRIMARY KEY (owner_id, device_id);

ALTER TABLE ONLY public.wear_pairing_token
    ADD CONSTRAINT wear_pairing_token_pkey PRIMARY KEY (token_hash);

ALTER TABLE ONLY public.workspace
    ADD CONSTRAINT workspace_pkey PRIMARY KEY (id);

CREATE INDEX idx_task_owner_due_date ON public.task USING btree (owner_id, due_date);

CREATE INDEX idx_task_owner_updated ON public.task USING btree (owner_id, updated_at);

CREATE INDEX ix_activity_event_app_icon ON public.activity_event USING btree (owner_id, device_id, COALESCE(application,
CASE
    WHEN ((target_type)::text = 'APP'::text) THEN target
    ELSE NULL::character varying
END));

CREATE INDEX ix_activity_event_owner_time ON public.activity_event USING btree (owner_id, started_at DESC, device_id, id);

CREATE INDEX ix_activity_event_span ON public.activity_event USING gist (span);

CREATE INDEX ix_activity_event_state ON public.activity_event USING btree (owner_id, device_id, started_at) WHERE ((kind)::text = 'STATE'::text);

CREATE INDEX ix_activity_focus_period_owner ON public.activity_focus_period USING btree (owner_id, started_at);

CREATE INDEX ix_activity_purge_owner ON public.activity_purge USING btree (owner_id, device_id);

CREATE INDEX ix_calendar_owner_time ON public.calendar_event USING btree (owner_id, starts_at) WHERE (deleted_at IS NULL);

CREATE INDEX ix_calendar_workspace_time ON public.calendar_event USING btree (owner_id, workspace_id, starts_at) WHERE (deleted_at IS NULL);

CREATE INDEX ix_focus_habit_completion ON public.focus_session USING btree (owner_id, workspace_id, ended_at DESC, id) WHERE ((habit_id IS NOT NULL) AND ((state)::text = 'COMPLETED'::text) AND ((phase)::text = 'FOCUS'::text));

CREATE INDEX ix_focus_owner_workspace_started ON public.focus_session USING btree (owner_id, workspace_id, started_at);

CREATE INDEX ix_focus_pomodoro_running ON public.focus_session USING btree (running_since) WHERE (((state)::text = 'RUNNING'::text) AND ((mode)::text = 'POMODORO'::text));

CREATE INDEX ix_habit_log_owner_date ON public.habit_log USING btree (owner_id, completed_date);

CREATE INDEX ix_habit_owner ON public.habit USING btree (owner_id) WHERE (deleted_at IS NULL);

CREATE INDEX ix_habit_reminder_due ON public.habit_reminder USING btree (next_fire_at, habit_id);

CREATE INDEX ix_habit_timer_pending_goal_alarm ON public.habit_timer USING btree (goal_alarm_at) WHERE ((goal_alarm_at IS NOT NULL) AND (goal_alarm_sent_at IS NULL));

CREATE INDEX ix_habit_timer_report ON public.habit_timer USING btree (owner_id, started_at);

CREATE INDEX ix_note_scope ON public.note USING btree (owner_id, workspace_id, updated_at DESC, id) WHERE (deleted_at IS NULL);

CREATE INDEX ix_note_search ON public.note USING gin (((to_tsvector('simple'::regconfig, (title)::text) || to_tsvector('simple'::regconfig, body)))) WHERE (deleted_at IS NULL);

CREATE INDEX ix_project_scope ON public.project USING btree (owner_id, workspace_id, deleted_at);

CREATE INDEX ix_push_login_session ON public.push_device_token USING btree (login_session_id) WHERE (login_session_id IS NOT NULL);

CREATE INDEX ix_push_token_owner ON public.push_device_token USING btree (owner_id);

CREATE INDEX ix_task_label_label ON public.task_label USING btree (label_id);

CREATE INDEX ix_task_project ON public.task USING btree (project_id) WHERE ((project_id IS NOT NULL) AND (deleted_at IS NULL));

CREATE INDEX ix_task_status ON public.task USING btree (status_id);

CREATE INDEX ix_time_owner_workspace_started ON public.time_entry USING btree (owner_id, workspace_id, started_at);

CREATE UNIQUE INDEX uq_focus_active_owner ON public.focus_session USING btree (owner_id) WHERE ((state)::text = ANY ((ARRAY['RUNNING'::character varying, 'PAUSED'::character varying])::text[]));

CREATE UNIQUE INDEX uq_habit_preset ON public.habit USING btree (owner_id, preset_key) WHERE (preset_key IS NOT NULL);

CREATE UNIQUE INDEX uq_habit_timer_active ON public.habit_timer USING btree (owner_id) WHERE (ended_at IS NULL);

CREATE UNIQUE INDEX uq_label_workspace_normalized_name ON public.label USING btree (workspace_id, lower((name)::text));

CREATE UNIQUE INDEX uq_task_status_default ON public.task_status USING btree (workspace_id) WHERE (is_default AND (NOT archived));

CREATE UNIQUE INDEX uq_task_status_workspace_name ON public.task_status USING btree (workspace_id, lower((name)::text));

CREATE INDEX ix_auth_session_owner ON public.auth_session (owner_id, expires_at);

CREATE INDEX ix_auth_session_expiry ON public.auth_session (expires_at);

CREATE INDEX ix_task_report_completion ON public.task (owner_id, completed_at)
    WHERE deleted_at IS NULL AND completed_at IS NOT NULL;

CREATE INDEX ix_time_entry_report_start ON public.time_entry (owner_id, source, started_at)
    WHERE deleted_at IS NULL;

-- Foreign keys

ALTER TABLE ONLY public.activity_app_icon
    ADD CONSTRAINT activity_app_icon_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_device
    ADD CONSTRAINT activity_device_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_event
    ADD CONSTRAINT activity_event_owner_id_device_id_fkey FOREIGN KEY (owner_id, device_id) REFERENCES public.activity_device(owner_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_exclusion
    ADD CONSTRAINT activity_exclusion_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_focus_period
    ADD CONSTRAINT activity_focus_period_owner_id_workspace_id_session_id_fkey FOREIGN KEY (owner_id, workspace_id, session_id) REFERENCES public.focus_session(owner_id, workspace_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_purge
    ADD CONSTRAINT activity_purge_owner_id_device_id_fkey FOREIGN KEY (owner_id, device_id) REFERENCES public.activity_device(owner_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_purge
    ADD CONSTRAINT activity_purge_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_rule
    ADD CONSTRAINT activity_rule_owner_id_device_id_fkey FOREIGN KEY (owner_id, device_id) REFERENCES public.activity_device(owner_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.activity_rule
    ADD CONSTRAINT activity_rule_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.account_event_counter
    ADD CONSTRAINT fk_account_event_counter_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.account_settings
    ADD CONSTRAINT fk_account_settings_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.calendar_event
    ADD CONSTRAINT fk_calendar_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.calendar_event
    ADD CONSTRAINT fk_calendar_project FOREIGN KEY (owner_id, workspace_id, project_id) REFERENCES public.project(owner_id, workspace_id, id);

ALTER TABLE ONLY public.calendar_event
    ADD CONSTRAINT fk_calendar_task_same_workspace FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES public.task(owner_id, workspace_id, id);

ALTER TABLE ONLY public.calendar_event
    ADD CONSTRAINT fk_calendar_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.external_identity
    ADD CONSTRAINT fk_external_identity_account FOREIGN KEY (account_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.focus_session
    ADD CONSTRAINT fk_focus_habit_owner FOREIGN KEY (owner_id, habit_id) REFERENCES public.habit(owner_id, id);

ALTER TABLE ONLY public.focus_session
    ADD CONSTRAINT fk_focus_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.focus_session
    ADD CONSTRAINT fk_focus_task_same_workspace FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES public.task(owner_id, workspace_id, id);

ALTER TABLE ONLY public.focus_session
    ADD CONSTRAINT fk_focus_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.habit_goal
    ADD CONSTRAINT fk_habit_goal_habit FOREIGN KEY (owner_id, habit_id) REFERENCES public.habit(owner_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.habit_log
    ADD CONSTRAINT fk_habit_log_habit FOREIGN KEY (owner_id, habit_id) REFERENCES public.habit(owner_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.habit_log
    ADD CONSTRAINT fk_habit_log_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.habit
    ADD CONSTRAINT fk_habit_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.habit_reminder
    ADD CONSTRAINT fk_habit_reminder_habit FOREIGN KEY (owner_id, habit_id) REFERENCES public.habit(owner_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.habit_timer
    ADD CONSTRAINT fk_habit_timer_owner FOREIGN KEY (owner_id, habit_id) REFERENCES public.habit(owner_id, id);

ALTER TABLE ONLY public.label
    ADD CONSTRAINT fk_label_workspace FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.note
    ADD CONSTRAINT fk_note_workspace FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.project
    ADD CONSTRAINT fk_project_workspace FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.push_device_token
    ADD CONSTRAINT fk_push_token_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_label
    ADD CONSTRAINT fk_task_label_label FOREIGN KEY (owner_id, workspace_id, label_id) REFERENCES public.label(owner_id, workspace_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_label
    ADD CONSTRAINT fk_task_label_task FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES public.task(owner_id, workspace_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task
    ADD CONSTRAINT fk_task_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.task
    ADD CONSTRAINT fk_task_project FOREIGN KEY (owner_id, workspace_id, project_id) REFERENCES public.project(owner_id, workspace_id, id);

ALTER TABLE ONLY public.task
    ADD CONSTRAINT fk_task_status_workspace FOREIGN KEY (owner_id, workspace_id, status_id) REFERENCES public.task_status(owner_id, workspace_id, id);

ALTER TABLE ONLY public.task
    ADD CONSTRAINT fk_task_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.time_entry
    ADD CONSTRAINT fk_time_entry_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.time_entry
    ADD CONSTRAINT fk_time_focus_scope FOREIGN KEY (owner_id, workspace_id, focus_session_id) REFERENCES public.focus_session(owner_id, workspace_id, id);

ALTER TABLE ONLY public.time_entry
    ADD CONSTRAINT fk_time_task_same_workspace FOREIGN KEY (owner_id, workspace_id, task_id) REFERENCES public.task(owner_id, workspace_id, id);

ALTER TABLE ONLY public.time_entry
    ADD CONSTRAINT fk_time_workspace_owner FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.workspace
    ADD CONSTRAINT fk_workspace_owner FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.note
    ADD CONSTRAINT note_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.project
    ADD CONSTRAINT project_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.sync_change
    ADD CONSTRAINT sync_change_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.sync_device
    ADD CONSTRAINT sync_device_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.sync_entity
    ADD CONSTRAINT sync_entity_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id);

ALTER TABLE ONLY public.sync_receipt
    ADD CONSTRAINT sync_receipt_owner_id_device_id_fkey FOREIGN KEY (owner_id, device_id) REFERENCES public.sync_device(owner_id, id);

ALTER TABLE ONLY public.task_status
    ADD CONSTRAINT task_status_owner_id_workspace_id_fkey FOREIGN KEY (owner_id, workspace_id) REFERENCES public.workspace(owner_id, id);

ALTER TABLE ONLY public.wear_command
    ADD CONSTRAINT wear_command_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.wear_device
    ADD CONSTRAINT wear_device_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.wear_pairing_token
    ADD CONSTRAINT wear_pairing_token_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.auth_session
    ADD CONSTRAINT fk_auth_session_owner FOREIGN KEY (owner_id)
    REFERENCES public.app_user(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.push_device_token
    ADD CONSTRAINT fk_push_token_auth_session FOREIGN KEY (owner_id, login_session_id)
    REFERENCES public.auth_session(owner_id, id) ON DELETE CASCADE;

-- Triggers

CREATE TRIGGER capture_activity_focus_period AFTER INSERT OR UPDATE OF state, phase, running_since ON public.focus_session FOR EACH ROW EXECUTE FUNCTION public.capture_activity_focus_period();

CREATE TRIGGER seed_default_habits_after_registration AFTER INSERT ON public.app_user FOR EACH ROW EXECUTE FUNCTION public.seed_default_habits_after_registration();

CREATE TRIGGER seed_task_statuses AFTER INSERT ON public.workspace FOR EACH ROW EXECUTE FUNCTION public.seed_task_statuses();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.account_settings FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.calendar_event FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.focus_session FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.habit FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.habit_log FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.note FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.project FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.task FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.time_entry FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER sync_capture AFTER INSERT OR DELETE OR UPDATE ON public.workspace FOR EACH ROW EXECUTE FUNCTION public.sync_capture();

CREATE TRIGGER task_status_compatibility BEFORE INSERT OR UPDATE ON public.task FOR EACH ROW EXECUTE FUNCTION public.task_status_compatibility();

-- Habit template seed data

INSERT INTO habit_template (code, category, name, name_id, emoji, daily_target_minutes, weekdays) VALUES
    ('eat', 'Food and drink', 'Eat a meal', 'Makan', '🍽️', 20, NULL),
    ('breakfast', 'Food and drink', 'Breakfast', 'Sarapan', '🥣', 15, NULL),
    ('lunch', 'Food and drink', 'Lunch', 'Makan siang', '🍱', 25, NULL),
    ('dinner', 'Food and drink', 'Dinner', 'Makan malam', '🍛', 25, NULL),
    ('snack', 'Food and drink', 'Have a snack', 'Makan camilan', '🍎', NULL, NULL),
    ('drink_water', 'Food and drink', 'Drink water', 'Minum air putih', '💧', NULL, NULL),
    ('coffee', 'Food and drink', 'Coffee break', 'Ngopi', '☕', 10, NULL),
    ('make_tea', 'Food and drink', 'Make tea', 'Seduh teh', '🍵', 5, NULL),
    ('cook', 'Food and drink', 'Cook a meal', 'Memasak', '🍳', 30, NULL),
    ('meal_prep', 'Food and drink', 'Meal prep', 'Siapkan bekal', '🍲', 30, '6,7'),
    ('walk', 'Movement', 'Walk', 'Jalan kaki', '🚶', 20, NULL),
    ('morning_walk', 'Movement', 'Morning walk', 'Jalan pagi', '🌅', 20, NULL),
    ('run', 'Movement', 'Run', 'Lari', '🏃', 25, '1,3,5'),
    ('exercise', 'Movement', 'Exercise', 'Olahraga', '💪', 30, NULL),
    ('strength', 'Movement', 'Strength training', 'Latihan beban', '🏋️', 30, '1,3,5'),
    ('stretch', 'Movement', 'Stretch', 'Peregangan', '🤸', 10, '1,3,5'),
    ('yoga', 'Movement', 'Yoga', 'Yoga', '🧘', 20, NULL),
    ('cycle', 'Movement', 'Cycle', 'Bersepeda', '🚲', 30, NULL),
    ('swim', 'Movement', 'Swim', 'Berenang', '🏊', 30, '6,7'),
    ('stairs', 'Movement', 'Take the stairs', 'Naik tangga', '👟', 5, NULL),
    ('dance', 'Movement', 'Dance', 'Menari', '💃', 20, NULL),
    ('badminton', 'Movement', 'Play badminton', 'Main bulu tangkis', '🏸', 30, '6,7'),
    ('play', 'Leisure', 'Play', 'Main santai', '🪁', 20, NULL),
    ('video_games', 'Leisure', 'Play video games', 'Main game', '🎮', 30, NULL),
    ('board_games', 'Leisure', 'Play board games', 'Main board game', '🎲', 30, '6,7'),
    ('watch', 'Leisure', 'Watch a show', 'Nonton serial', '📺', 30, NULL),
    ('movie', 'Leisure', 'Watch a movie', 'Nonton film', '🎬', 90, '6,7'),
    ('listen_music', 'Leisure', 'Listen to music', 'Dengar musik', '🎧', 20, NULL),
    ('podcast', 'Leisure', 'Listen to a podcast', 'Dengar podcast', '🎙️', 25, NULL),
    ('practice_music', 'Leisure', 'Practice an instrument', 'Latihan alat musik', '🎸', 20, NULL),
    ('draw', 'Leisure', 'Draw or paint', 'Menggambar atau melukis', '🎨', 20, NULL),
    ('photography', 'Leisure', 'Take photos', 'Fotografi', '📷', 20, '6,7'),
    ('social_media', 'Leisure', 'Browse social media', 'Buka media sosial', '📱', NULL, NULL),
    ('sleep', 'Rest and care', 'Sleep', 'Tidur', '🛌', NULL, NULL),
    ('nap', 'Rest and care', 'Take a nap', 'Tidur siang', '😴', NULL, NULL),
    ('shower', 'Rest and care', 'Shower', 'Mandi', '🚿', 10, NULL),
    ('brush_teeth', 'Rest and care', 'Brush teeth', 'Sikat gigi', '🪥', NULL, NULL),
    ('skincare', 'Rest and care', 'Skin care', 'Perawatan kulit', '🧴', 5, NULL),
    ('meditate', 'Rest and care', 'Meditate', 'Meditasi', '🧘', 10, NULL),
    ('rest', 'Rest and care', 'Take a break', 'Istirahat', '🛋️', 10, NULL),
    ('breathing', 'Rest and care', 'Breathing exercise', 'Latihan napas', '🌬️', 5, NULL),
    ('prayer', 'Rest and care', 'Pray', 'Ibadah atau salat', '🙏', NULL, NULL),
    ('dishes', 'Home and errands', 'Wash dishes', 'Cuci piring', '🧽', 10, NULL),
    ('laundry', 'Home and errands', 'Do laundry', 'Cuci baju', '🧺', 20, '6,7'),
    ('tidy_room', 'Home and errands', 'Tidy the room', 'Rapikan kamar', '🧹', 10, NULL),
    ('clean_home', 'Home and errands', 'Clean the house', 'Bersihkan rumah', '🏠', 25, '6,7'),
    ('groceries', 'Home and errands', 'Buy groceries', 'Belanja kebutuhan', '🛒', 30, '6,7'),
    ('garden', 'Home and errands', 'Garden', 'Berkebun', '🌱', 20, '6,7'),
    ('water_plants', 'Home and errands', 'Water plants', 'Siram tanaman', '🪴', 5, NULL),
    ('pet_care', 'Home and errands', 'Care for a pet', 'Rawat hewan peliharaan', '🐾', 15, NULL),
    ('commute', 'Home and errands', 'Commute', 'Perjalanan kerja', '🚌', NULL, '1,2,3,4,5'),
    ('budget', 'Home and errands', 'Review the budget', 'Cek anggaran', '💰', 15, '7'),
    ('study', 'Learning and work', 'Study', 'Belajar', '📖', 30, '1,2,3,4,5'),
    ('read', 'Learning and work', 'Read', 'Baca buku', '📚', 20, NULL),
    ('journal', 'Learning and work', 'Journal', 'Tulis jurnal', '📓', 10, NULL),
    ('language', 'Learning and work', 'Practice a language', 'Latihan bahasa', '💬', 15, NULL),
    ('online_course', 'Learning and work', 'Take an online course', 'Ikut kursus online', '🎓', 30, NULL),
    ('write', 'Learning and work', 'Write', 'Menulis', '✍️', 20, NULL),
    ('code', 'Learning and work', 'Practice coding', 'Latihan coding', '💻', 30, NULL),
    ('homework', 'Learning and work', 'Do homework', 'Kerjakan PR', '📝', 30, '1,2,3,4,5'),
    ('plan_day', 'Learning and work', 'Plan the day', 'Rencanakan hari', '🗓️', 10, NULL),
    ('review_week', 'Learning and work', 'Review the week', 'Tinjau minggu ini', '📊', 20, '7'),
    ('family_time', 'People and care', 'Family time', 'Waktu bersama keluarga', '🏡', 30, NULL),
    ('play_children', 'People and care', 'Play with children', 'Main bersama anak', '🧸', 30, NULL),
    ('read_children', 'People and care', 'Read to children', 'Bacakan buku untuk anak', '📚', 15, NULL),
    ('call_family', 'People and care', 'Call family', 'Telepon keluarga', '📞', 15, NULL),
    ('meet_friend', 'People and care', 'Meet a friend', 'Temui teman', '🤝', 30, '6,7'),
    ('walk_dog', 'People and care', 'Walk the dog', 'Ajak anjing jalan', '🐕', 20, NULL),
    ('help_family', 'People and care', 'Help a family member', 'Bantu anggota keluarga', '🤲', NULL, NULL),
    ('volunteer', 'People and care', 'Volunteer', 'Jadi relawan', '💛', NULL, '6,7');
