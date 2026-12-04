--liquibase formatted sql

--changeset dayora:014-habit-defaults-sleep splitStatements:false
ALTER TABLE habit ADD COLUMN preset_key text;
CREATE UNIQUE INDEX uq_habit_preset ON habit (owner_id, preset_key) WHERE preset_key IS NOT NULL;
ALTER TABLE habit_timer ADD COLUMN source text NOT NULL DEFAULT 'MANUAL',
    ADD CONSTRAINT ck_habit_timer_source CHECK (source IN ('MANUAL', 'ANDROID_SLEEP_ESTIMATE'));

-- Reuse an existing Sleep or Tidur habit, including archived/deleted records,
-- without changing its name, schedule, or archived state.
WITH existing_sleep AS (
    SELECT DISTINCT ON (owner_id) owner_id, id
    FROM habit WHERE lower(btrim(name)) IN ('sleep', 'tidur')
    ORDER BY owner_id, (deleted_at IS NOT NULL), archived, created_at, id
)
UPDATE habit h SET preset_key='SLEEP', revision=h.revision + 1, updated_at=now()
FROM existing_sleep existing WHERE h.id=existing.id;

CREATE FUNCTION seed_default_habits(account uuid) RETURNS void LANGUAGE sql AS $$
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

SELECT seed_default_habits(id) FROM app_user;

CREATE FUNCTION seed_default_habits_after_registration() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM seed_default_habits(NEW.id);
    RETURN NEW;
END;
$$;

CREATE TRIGGER seed_default_habits_after_registration AFTER INSERT ON app_user
    FOR EACH ROW EXECUTE FUNCTION seed_default_habits_after_registration();
