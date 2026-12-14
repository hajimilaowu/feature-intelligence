-- Phase 3: changes that land on integration branches, their impact, and notifications.
-- Only merges into a repository's integration branches are recorded; personal branches never notify anyone.

-- One row per first-parent commit that appeared on an integration branch after the branch was first scanned.
create table integration_change (
    id               bigserial primary key,
    project_id       bigint       not null references project (id) on delete cascade,
    repository_id    bigint       not null references code_repository (id) on delete cascade,
    branch_name      varchar(300) not null,
    sha              varchar(64)  not null,
    merged_sha       varchar(64),
    source_branch    varchar(300),
    feature_key_hint varchar(64),
    author_person_id bigint references person (id) on delete set null,
    author_name      text,
    author_email     text,
    committed_at     timestamptz  not null,
    title            text         not null,
    fingerprint      varchar(64)  not null,
    reverts_sha      varchar(64),
    detected_at      timestamptz  not null default now(),
    unique (repository_id, branch_name, sha)
);

create index integration_change_fingerprint_idx on integration_change (repository_id, fingerprint);
create index integration_change_sha_idx on integration_change (repository_id, sha);

create table integration_change_file (
    change_id     bigint not null references integration_change (id) on delete cascade,
    path          text   not null,
    module_id     bigint references code_module (id) on delete set null,
    lines_added   int    not null default 0,
    lines_deleted int    not null default 0,
    primary key (change_id, path)
);

-- CI results reported by webhooks (one row per check name and commit; the latest report wins).
create table ci_status (
    id            bigserial primary key,
    repository_id bigint       not null references code_repository (id) on delete cascade,
    sha           varchar(64)  not null,
    name          varchar(200) not null,
    state         varchar(16)  not null,
    url           text,
    updated_at    timestamptz  not null default now(),
    unique (repository_id, sha, name)
);

-- The analysis of one integration change. Duplicates (same content already analysed) point at the original.
create table impact_event (
    id               bigserial primary key,
    project_id       bigint      not null references project (id) on delete cascade,
    change_id        bigint      not null unique references integration_change (id) on delete cascade,
    feature_id       bigint references feature (id) on delete set null,
    kind             varchar(16) not null, -- MERGE | REVERT | DUPLICATE
    status           varchar(16) not null default 'ACTIVE', -- ACTIVE | REVERTED
    duplicate_of_id  bigint references impact_event (id) on delete set null,
    reverts_event_id bigint references impact_event (id) on delete set null,
    modules          jsonb       not null default '[]',
    created_at       timestamptz not null default now()
);

create index impact_event_project_idx on impact_event (project_id, created_at desc);

create table notification (
    id                  bigserial primary key,
    project_id          bigint      not null references project (id) on delete cascade,
    impact_event_id     bigint      not null references impact_event (id) on delete cascade,
    recipient_person_id bigint      not null references person (id) on delete cascade,
    status              varchar(16) not null default 'PENDING', -- PENDING | IN_PROGRESS | RESOLVED | IGNORED
    reasons             jsonb       not null,
    note                text,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now(),
    version             bigint      not null default 0,
    unique (impact_event_id, recipient_person_id)
);

create index notification_recipient_idx on notification (recipient_person_id, status, created_at desc);

create table notification_transition (
    id              bigserial primary key,
    notification_id bigint      not null references notification (id) on delete cascade,
    from_status     varchar(16),
    to_status       varchar(16) not null,
    actor_person_id bigint references person (id) on delete set null,
    actor           varchar(16) not null, -- USER | SYSTEM
    note            text,
    at              timestamptz not null default now()
);

-- Tokens for machine callers (AI tool hooks, git and CI webhooks). Only a SHA-256 hash is stored.
create table api_token (
    id           bigserial primary key,
    name         varchar(200) not null,
    token_hash   varchar(64)  not null unique,
    created_at   timestamptz  not null default now(),
    last_used_at timestamptz,
    revoked_at   timestamptz
);

-- Deleting a project removes its people and repositories in one statement; commit authors must not block that.
alter table git_commit drop constraint git_commit_author_person_id_fkey;
alter table git_commit add constraint git_commit_author_person_id_fkey
    foreign key (author_person_id) references person (id) on delete set null;
