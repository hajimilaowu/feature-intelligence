-- Business words people use ("汇率报价") mapped to the module or feature that implements them (fx-quote), so lookups
-- find code whose names are English. Taught once by anyone, from the web page or the API.
create table glossary_term (
    id          bigserial primary key,
    project_id  bigint       not null references project (id) on delete cascade,
    term        varchar(100) not null,
    module_id   bigint references code_module (id) on delete cascade,
    feature_id  bigint references feature (id) on delete cascade,
    created_by  bigint references person (id) on delete set null,
    created_at  timestamptz  not null default now(),
    check ((module_id is null) <> (feature_id is null))
);

create unique index glossary_term_module_uq on glossary_term (project_id, lower(term), module_id) where module_id is not null;
create unique index glossary_term_feature_uq on glossary_term (project_id, lower(term), feature_id) where feature_id is not null;
