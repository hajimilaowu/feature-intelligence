-- Development progress written by the developer's AI tool, and requirement changes, so a feature's history is
-- complete without anyone filling in a form. Only short summaries the AI writes on purpose are stored, never prompts,
-- replies or transcripts.

create table feature_progress (
    id            bigserial primary key,
    project_id    bigint      not null references project (id) on delete cascade,
    feature_id    bigint references feature (id) on delete set null,
    person_id     bigint references person (id) on delete set null,
    repository_id bigint references code_repository (id) on delete set null,
    branch_name   text,
    user_email    text,
    tool          varchar(40),
    summary       text        not null,
    next_steps    text,
    blockers      text,
    decisions     text,
    created_at    timestamptz not null default now()
);

create index feature_progress_feature_idx on feature_progress (feature_id, created_at desc);
create index feature_progress_person_idx on feature_progress (project_id, person_id, created_at desc);

-- A change to what a feature must do. Recorded once the developer agreed (from the AI tool) or by hand on the web page;
-- a wrong record is retracted with a reason, never deleted, so the history stays honest.
create table requirement_change (
    id                    bigserial primary key,
    project_id            bigint      not null references project (id) on delete cascade,
    feature_id            bigint      not null references feature (id) on delete cascade,
    summary               text        not null,
    reason                text,
    requested_by          text,
    requirement_version   varchar(64),
    recorded_by_person_id bigint references person (id) on delete set null,
    source                varchar(32) not null, -- HARNESS | MANUAL
    tool                  varchar(40),
    status                varchar(16) not null default 'ACTIVE', -- ACTIVE | RETRACTED
    retract_note          text,
    created_at            timestamptz not null default now(),
    updated_at            timestamptz not null default now(),
    version               bigint      not null default 0
);

create index requirement_change_feature_idx on requirement_change (feature_id, created_at desc);

-- Notifications are now about either a merged change or a requirement change.
alter table notification alter column impact_event_id drop not null;
alter table notification add column requirement_change_id bigint references requirement_change (id) on delete cascade;
alter table notification add constraint notification_subject_chk
    check ((impact_event_id is null) <> (requirement_change_id is null));
create unique index notification_requirement_uq on notification (requirement_change_id, recipient_person_id)
    where requirement_change_id is not null;
