create table android_qr_signin (
    id uuid primary key default gen_random_uuid(),
    browser_session_id uuid not null unique references auth_session(id) on delete cascade,
    challenge_hash bytea not null unique,
    expires_at timestamptz not null default now() + interval '3 minutes',
    phone_hash bytea,
    device_name text,
    confirmation text,
    approved boolean not null default false,
    completed boolean not null default false
);

create index android_qr_signin_expires_idx on android_qr_signin (expires_at);
