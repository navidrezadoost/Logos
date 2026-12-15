-- P0-010A disposable-resource registry. Read-only.
-- Lists projects and files that recent Playwright suites created, so a future
-- opt-in cleanup can identify them by name pattern, creation window and owner.
-- Nothing here deletes anything.

\pset footer off
\pset format unaligned
\pset fieldsep '|'

select 'disposable_project' section, p.id::text, p.name, p.team_id::text,
       t.name team_name, p.created_at, p.deleted_at is not null deleted,
       (select count(*) from file f where f.project_id = p.id and f.deleted_at is null) live_files,
       coalesce(string_agg(distinct pr.email, ',' order by pr.email), '') owners
  from project p
  join team t on t.id = p.team_id
  left join team_profile_rel tpr on tpr.team_id = t.id and tpr.is_owner
  left join profile pr on pr.id = tpr.profile_id
 where p.name ~ '^(P0-008B-R2-|P0-00[0-9]|D1C-Drop-Target-|R3-UNDO-REDO-|D1D1-)'
 group by p.id, p.name, p.team_id, t.name, p.created_at, p.deleted_at
 order by p.created_at;

select 'disposable_file' section, f.id::text, f.name, f.project_id::text,
       p.name project_name, f.created_at, f.deleted_at is not null deleted
  from file f join project p on p.id = f.project_id
 where p.name ~ '^(P0-008B-R2-|P0-00[0-9]|D1C-Drop-Target-|R3-UNDO-REDO-|D1D1-)'
 order by f.created_at;

select 'registry_totals' section,
       (select count(*) from project where name ~ '^(P0-008B-R2-|P0-00[0-9]|D1C-Drop-Target-|R3-UNDO-REDO-|D1D1-)') projects,
       (select count(*) from project where deleted_at is not null and name ~ '^(P0-008B-R2-|P0-00[0-9]|D1C-Drop-Target-|R3-UNDO-REDO-|D1D1-)') deleted_projects,
       (select count(*) from file f join project p on p.id=f.project_id where p.name ~ '^(P0-008B-R2-|P0-00[0-9]|D1C-Drop-Target-|R3-UNDO-REDO-|D1D1-)') files,
       (select count(distinct f.id) from file f join project p on p.id=f.project_id where p.name ~ '^(P0-008B-R2-|P0-00[0-9]|D1C-Drop-Target-|R3-UNDO-REDO-|D1D1-)' and f.deleted_at is null) live_files;
