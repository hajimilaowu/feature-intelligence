-- Why the last scan of a repository failed; null when it succeeded. Shown on the repositories page.
alter table code_repository add column last_scan_error varchar(500);
