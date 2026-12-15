-- Keep the email the AI tool reported, so a session recorded before its author or feature was known can be linked
-- once a later scan discovers them.
alter table harness_session add column user_email text;
