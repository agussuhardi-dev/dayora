CREATE FUNCTION notify_dayora_focus_push() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    PERFORM pg_notify('dayora_focus_push', '');
    RETURN NULL;
END;
$$;

CREATE TRIGGER wake_dayora_focus_push
    AFTER INSERT ON push_job
    FOR EACH ROW
    WHEN (NEW.payload->>'type' = 'focus_invalidated')
    EXECUTE FUNCTION notify_dayora_focus_push();
