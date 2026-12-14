-- Feature Intelligence phase 1 schema.
-- Conventions: inferred relations carry source, confirmation_status, evidence (JSON text),
-- created_at / updated_at and an optimistic-lock version (see docs/adr/0003).

create table project (
    id          bigserial primary key,
    project_key varchar(64)  not null unique,
    name        varchar(200) not null,
    description text,
    created_at  timestamptz  not null default now(),
    updated_at  timestamptz  not null default now()
);

create table business_domain (
    id         bigserial primary key,
    project_id bigint       not null references project (id) on delete cascade,
    name       varchar(120) not null,
    sort_order int          not null default 0,
    unique (project_id, name)
);

create table person (
    id            bigserial primary key,
    project_id    bigint       not null references project (id) on delete cascade,
    display_name  varchar(200) not null,
    primary_email varchar(320) not null,
    source        varchar(32)  not null,
    created_at    timestamptz  not null default now(),
    updated_at    timestamptz  not null default now(),
    unique (project_id, primary_email)
);

create table person_identity (
    id         bigserial primary key,
    project_id bigint       not null references project (id) on delete cascade,
    person_id  bigint       not null references person (id) on delete cascade,
    email      varchar(320) not null,
    name       varchar(200),
    unique (project_id, email)
);

create table code_repository (
    id                   bigserial primary key,
    project_id           bigint       not null references project (id) on delete cascade,
    name                 varchar(200) not null,
    location             text         not null,
    local_path           text         not null,
    default_branch       varchar(200),
    integration_branches varchar(500) not null default 'develop',
    last_scanned_at      timestamptz,
    created_at           timestamptz  not null default now(),
    updated_at           timestamptz  not null default now(),
    unique (project_id, name)
);

create table branch (
    id             bigserial primary key,
    repository_id  bigint       not null references code_repository (id) on delete cascade,
    name           varchar(300) not null,
    kind           varchar(32)  not null,
    head_sha       varchar(64)  not null,
    feature_key    varchar(64),
    last_commit_at timestamptz,
    deleted        boolean      not null default false,
    created_at     timestamptz  not null default now(),
    updated_at     timestamptz  not null default now(),
    unique (repository_id, name)
);

create table code_module (
    id            bigserial primary key,
    repository_id bigint       not null references code_repository (id) on delete cascade,
    path          varchar(500) not null,
    name          varchar(200) not null,
    kind          varchar(32)  not null,
    unique (repository_id, path)
);

create table git_commit (
    id               bigserial primary key,
    repository_id    bigint      not null references code_repository (id) on delete cascade,
    sha              varchar(64) not null,
    author_person_id bigint references person (id),
    author_name      varchar(200),
    author_email     varchar(320),
    committed_at     timestamptz not null,
    message          text,
    parent_count     int         not null,
    lines_added      int         not null default 0,
    lines_deleted    int         not null default 0,
    unique (repository_id, sha)
);
create index idx_git_commit_author on git_commit (author_person_id);

create table commit_module_change (
    id            bigserial primary key,
    commit_id     bigint not null references git_commit (id) on delete cascade,
    module_id     bigint not null references code_module (id) on delete cascade,
    files_changed int    not null,
    lines_added   int    not null,
    lines_deleted int    not null,
    unique (commit_id, module_id)
);
create index idx_cmc_module on commit_module_change (module_id);

create table commit_reviewer (
    id        bigserial primary key,
    commit_id bigint not null references git_commit (id) on delete cascade,
    person_id bigint not null references person (id) on delete cascade,
    unique (commit_id, person_id)
);

-- Commits reachable from a branch but not from main or any integration branch
-- (i.e. work that has not been shared yet). Rebuilt on every scan.
create table branch_exclusive_commit (
    branch_id bigint not null references branch (id) on delete cascade,
    commit_id bigint not null references git_commit (id) on delete cascade,
    primary key (branch_id, commit_id)
);

create table codeowners_rule (
    id            bigserial primary key,
    repository_id bigint       not null references code_repository (id) on delete cascade,
    file_path     varchar(200) not null,
    line_no       int          not null,
    pattern       varchar(500) not null,
    owners        varchar(1000) not null
);

create table module_ownership (
    id                  bigserial primary key,
    module_id           bigint        not null references code_module (id) on delete cascade,
    person_id           bigint        not null references person (id) on delete cascade,
    role                varchar(32)   not null,
    score               numeric(6, 4) not null,
    evidence            text,
    source              varchar(32)   not null,
    confirmation_status varchar(16)   not null,
    created_at          timestamptz   not null default now(),
    updated_at          timestamptz   not null default now(),
    version             bigint        not null default 0,
    unique (module_id, person_id, role)
);

create table feature (
    id                  bigserial primary key,
    project_id          bigint       not null references project (id) on delete cascade,
    feature_key         varchar(64)  not null,
    name                varchar(200) not null,
    description         text,
    domain_id           bigint references business_domain (id) on delete set null,
    status              varchar(16)  not null,
    owner_person_id     bigint references person (id) on delete set null,
    owner_source        varchar(32),
    owner_confirmation  varchar(16),
    requirement_version varchar(64),
    design_version      varchar(64),
    source              varchar(32)  not null,
    confirmation_status varchar(16)  not null,
    created_at          timestamptz  not null default now(),
    updated_at          timestamptz  not null default now(),
    version             bigint       not null default 0,
    unique (project_id, feature_key)
);

create table feature_branch (
    id                  bigserial primary key,
    feature_id          bigint      not null references feature (id) on delete cascade,
    branch_id           bigint      not null references branch (id) on delete cascade,
    source              varchar(32) not null,
    confirmation_status varchar(16) not null,
    created_at          timestamptz not null default now(),
    unique (feature_id, branch_id)
);

create table feature_module (
    id                  bigserial primary key,
    feature_id          bigint      not null references feature (id) on delete cascade,
    module_id           bigint      not null references code_module (id) on delete cascade,
    source              varchar(32) not null,
    confirmation_status varchar(16) not null,
    evidence            text,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now(),
    unique (feature_id, module_id)
);

create table feature_dependency (
    id                    bigserial primary key,
    feature_id            bigint      not null references feature (id) on delete cascade,
    depends_on_feature_id bigint      not null references feature (id) on delete cascade,
    description           varchar(500),
    source                varchar(32) not null,
    confirmation_status   varchar(16) not null,
    created_at            timestamptz not null default now(),
    unique (feature_id, depends_on_feature_id),
    check (feature_id <> depends_on_feature_id)
);

create table feature_baseline (
    id                  bigserial primary key,
    feature_id          bigint      not null references feature (id) on delete cascade,
    captured_at         timestamptz not null default now(),
    requirement_version varchar(64),
    design_version      varchar(64),
    branch_heads        text        not null,
    dependency_keys     text        not null,
    note                varchar(500)
);
