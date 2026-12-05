CREATE TABLE activity_agent_receipt (
    owner_id uuid NOT NULL,
    device_id uuid NOT NULL,
    event_id uuid NOT NULL,
    fingerprint bytea NOT NULL,
    PRIMARY KEY (owner_id, device_id, event_id),
    FOREIGN KEY (owner_id, device_id) REFERENCES activity_device(owner_id, id) ON DELETE CASCADE
);

CREATE INDEX ix_activity_agent_session_end ON activity_event(owner_id, device_id, ended_at)
    WHERE kind = 'USAGE';
