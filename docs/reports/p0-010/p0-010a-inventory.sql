-- P0-010A recovery inventory. Read-only. Run against the live database and
-- against the isolated restored database, then diff the two outputs.
-- Sections are labelled so a diff readout points at the failing area.

\pset footer off
\pset format unaligned
\pset fieldsep '|'

-- 1. Cluster and database identity
select 'identity' section, current_database() database,
       (select setting from pg_settings where name='server_version') server_version,
       pg_size_pretty(pg_database_size(current_database())) database_size;

-- 2. Extensions
select 'extension' section, extname, extversion
  from pg_extension order by extname;

-- 3. Schema object counts in the public schema
select 'schema' section, 'tables' kind, count(*)::text value
  from information_schema.tables where table_schema='public' and table_type='BASE TABLE'
union all
select 'schema', 'views', count(*)::text
  from information_schema.views where table_schema='public'
union all
select 'schema', 'sequences', count(*)::text
  from information_schema.sequences where sequence_schema='public'
union all
select 'schema', 'indexes', count(*)::text
  from pg_indexes where schemaname='public'
union all
select 'schema', 'foreign_keys', count(*)::text
  from pg_constraint c join pg_namespace n on n.oid=c.connamespace
 where n.nspname='public' and c.contype='f'
union all
select 'schema', 'check_constraints', count(*)::text
  from pg_constraint c join pg_namespace n on n.oid=c.connamespace
 where n.nspname='public' and c.contype='c'
union all
select 'schema', 'unique_constraints', count(*)::text
  from pg_constraint c join pg_namespace n on n.oid=c.connamespace
 where n.nspname='public' and c.contype in ('p','u')
union all
select 'schema', 'functions', count(*)::text
  from information_schema.routines where routine_schema='public'
order by 1, 2;

-- 4. Migration ledger
select 'migrations' section, count(*)::text steps,
       coalesce(min(created_at)::text,'') first_at,
       coalesce(max(created_at)::text,'') last_at,
       md5(string_agg(module || '/' || step, ',' order by module, step)) ledger_hash
  from migrations;

select 'migration_module' section, module, count(*)::text steps
  from migrations group by module order by module;

-- 5. Row counts for every base table in the public schema
select 'rows' section, table_name, rows::text
  from (
    select table_name,
           (xpath('/row/c/text()',
                  query_to_xml(format('select count(*) as c from public.%I', table_name),
                               false, true, '')))[1]::text::bigint rows
      from information_schema.tables
     where table_schema='public' and table_type='BASE TABLE'
  ) t
 order by table_name;

-- 6. Payload and reference checksums
select 'payload' section, 'file_data_rows', count(*)::text
  from file_data
union all
select 'payload', 'file_data_md5_all',
       coalesce(md5(string_agg(id::text || coalesce(encode(data,'hex'),''), '' order by id)), 'empty')
  from file_data
union all
select 'payload', 'file_data_total_bytes', coalesce(sum(pg_column_size(data)),0)::text
  from file_data
union all
select 'payload', 'file_thumbnail_rows', count(*)::text from file_thumbnail
union all
select 'payload', 'file_change_rows', count(*)::text from file_change
union all
select 'payload', 'file_migration_rows', count(*)::text from file_migration
union all
select 'payload', 'storage_object_rows', count(*)::text
  from storage_object where deleted_at is null
union all
select 'payload', 'storage_object_ids_md5',
       coalesce(md5(string_agg(id::text, ',' order by id)), 'empty')
  from storage_object where deleted_at is null
order by 1, 2;

-- 7. Per-file payload digest for the newest files (document fragments)
select 'file_payload' section, f.id::text, f.project_id::text, fd.id::text data_id,
       coalesce(md5(encode(fd.data,'hex')),'null') data_md5,
       fd.type, fd.backend
  from file f join file_data fd on fd.file_id = f.id
 where f.deleted_at is null
 order by f.created_at desc, fd.id
 limit 8;

-- 8. Ownership of tables and sequences
select 'owner' section, 'table' kind, tablename name, tableowner owner
  from pg_tables where schemaname='public'
union all
select 'owner', 'sequence', c.relname, pg_get_userbyid(c.relowner)
  from pg_class c join pg_namespace n on n.oid=c.relnamespace
 where c.relkind='S' and n.nspname='public'
order by 1, 2, 3;

-- 9. Representative foreign-key relationships
select 'relationship' section, 'file_without_project', count(*)::text from file f
  left join project p on p.id = f.project_id where p.id is null
union all
select 'relationship', 'project_without_team', count(*)::text from project p
  left join team t on t.id = p.team_id where t.id is null
union all
select 'relationship', 'project_profile_without_project', count(*)::text
  from project_profile_rel r left join project p on p.id=r.project_id where p.id is null
union all
select 'relationship', 'project_profile_without_profile', count(*)::text
  from project_profile_rel r left join profile p on p.id=r.profile_id where p.id is null
union all
select 'relationship', 'team_profile_without_team', count(*)::text
  from team_profile_rel r left join team t on t.id=r.team_id where t.id is null
union all
select 'relationship', 'team_profile_without_profile', count(*)::text
  from team_profile_rel r left join profile p on p.id=r.profile_id where p.id is null
union all
select 'relationship', 'file_data_without_file', count(*)::text
  from file_data d left join file f on f.id=d.file_id where f.id is null
union all
select 'relationship', 'thumbnail_without_file', count(*)::text
  from file_thumbnail t left join file f on f.id=t.file_id where f.id is null
union all
select 'relationship', 'thumbnail_without_object', count(*)::text
  from file_thumbnail t left join storage_object o on o.id=t.media_id where o.id is null
union all
select 'relationship', 'profile_without_photo_object', count(*)::text
  from profile p left join storage_object o on o.id=p.photo_id
 where p.photo_id is not null and o.id is null
union all
select 'relationship', 'team_without_photo_object', count(*)::text
  from team t left join storage_object o on o.id=t.photo_id
 where t.photo_id is not null and o.id is null
order by 1, 2;
