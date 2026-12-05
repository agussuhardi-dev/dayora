CREATE TABLE activity_device_group (
    owner_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    name varchar(100) NOT NULL,
    PRIMARY KEY (owner_id, id)
);

CREATE TABLE activity_device_group_member (
    owner_id uuid NOT NULL,
    device_id uuid NOT NULL,
    group_id uuid NOT NULL,
    PRIMARY KEY (owner_id, device_id),
    FOREIGN KEY (owner_id, device_id) REFERENCES activity_device(owner_id, id) ON DELETE CASCADE,
    FOREIGN KEY (owner_id, group_id) REFERENCES activity_device_group(owner_id, id) ON DELETE CASCADE
);

CREATE INDEX ix_activity_group_members ON activity_device_group_member(owner_id, group_id);
