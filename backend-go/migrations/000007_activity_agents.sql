CREATE TABLE public.activity_agent_token (
    owner_id uuid NOT NULL,
    device_id uuid NOT NULL,
    token_hash bytea NOT NULL UNIQUE,
    PRIMARY KEY (owner_id, device_id),
    FOREIGN KEY (owner_id, device_id)
        REFERENCES public.activity_device(owner_id, id) ON DELETE CASCADE
);
