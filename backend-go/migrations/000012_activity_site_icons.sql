CREATE TABLE activity_site_icon (
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    domain varchar(253) NOT NULL,
    media_type text,
    image bytea,
    checked_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, domain),
    CHECK ((media_type IS NULL) = (image IS NULL)),
    CHECK (image IS NULL OR octet_length(image) BETWEEN 1 AND 65536)
);
