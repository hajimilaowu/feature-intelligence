-- A token can belong to a person: requests made with it act as that person, whatever email the client sends.
-- Tokens without an owner stay machine tokens (CI, webhooks, shared demo laptops).
alter table api_token add column owner_email text;
create index api_token_owner_idx on api_token (owner_email) where owner_email is not null;

-- When a change merged into an integration branch also reached main/master or a release branch, so a feature's stage
-- can say "released" without anyone updating it.
alter table integration_change add column released_at timestamptz;
alter table integration_change add column released_branch varchar(300);
