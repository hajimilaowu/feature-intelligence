-- Phase 2: AI harness sessions and development events.
-- Only metadata is stored (which files and modules a session touched); never prompts, replies or transcripts.

create table harness_session (
    id                  bigserial primary key,
    project_id          bigint not null references project (id) on delete cascade,
    repository_id       bigint references code_repository (id) on delete set null,
    feature_id          bigint references feature (id) on delete set null,
    person_id           bigint references person (id) on delete set null,
    tool                text not null,
    external_session_id text not null,
    branch_name         text,
    stage               text,
    model               text,
    start_source        text,
    started_at          timestamptz not null default now(),
    last_event_at       timestamptz not null default now(),
    ended_at            timestamptz,
    end_reason          text,
    context_chars       int not null default 0,
    source              text not null default 'HARNESS',
    confirmation_status text not null default 'INFERRED',
    version             bigint not null default 0,
    unique (tool, external_session_id)
);

create index harness_session_feature_idx on harness_session (feature_id, last_event_at desc);
create index harness_session_person_idx on harness_session (person_id, last_event_at desc);

create table development_event (
    id          bigserial primary key,
    session_id  bigint not null references harness_session (id) on delete cascade,
    kind        text not null,
    tool_name   text,
    file_path   text,
    module_id   bigint references code_module (id) on delete set null,
    occurred_at timestamptz not null default now(),
    source      text not null default 'HARNESS'
);

create index development_event_session_idx on development_event (session_id, occurred_at);
