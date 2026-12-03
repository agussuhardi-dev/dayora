--liquibase formatted sql

--changeset dayora:007-note-search-format
ALTER TABLE note ADD COLUMN body_format varchar(16) NOT NULL DEFAULT 'PLAIN_TEXT';
ALTER TABLE note ADD CONSTRAINT ck_note_body_format CHECK (body_format IN ('PLAIN_TEXT', 'MARKDOWN'));

CREATE INDEX ix_note_search ON note USING gin (
    (to_tsvector('simple'::regconfig, title) || to_tsvector('simple'::regconfig, body))
) WHERE deleted_at IS NULL;

--rollback DROP INDEX ix_note_search;
--rollback ALTER TABLE note DROP COLUMN body_format;
