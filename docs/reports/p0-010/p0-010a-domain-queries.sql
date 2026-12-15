-- P0-010A domain-path queries. Read-only. These statements replicate the SQL
-- that the running Penpot CE backend executes for the authenticated dashboard
-- and for opening a file. Run against the live database and the isolated
-- restored database and diff the output.
--
-- Usage:
--   psql ... -v profile_id=<uuid> -v team_id=<uuid> -v file_id=<uuid> \
--        -f p0-010a-domain-queries.sql

\pset footer off
\pset format unaligned
\pset fieldsep '|'

-- Source: backend/src/app/rpc/commands/teams.clj  sql:get-teams-with-permissions
select 'domain_teams' section, count(*)::text rows,
       coalesce(md5(string_agg(
          t.id::text || '|' || t.name || '|' || tp.is_owner::text || '|' ||
          tp.is_admin::text || '|' || tp.can_edit::text || '|' ||
          (t.id = :'profile_id'::uuid)::text, ',' order by tp.created_at, t.id)), 'empty') digest
  from team_profile_rel tp join team t on t.id = tp.team_id
 where t.deleted_at is null and tp.profile_id = :'profile_id';

-- Source: backend/src/app/rpc/commands/projects.clj  sql:projects
select 'domain_projects' section, count(*)::text rows,
       coalesce(md5(string_agg(
          p.id::text || '|' || p.name || '|' || p.team_id::text || '|' ||
          p.modified_at::text || '|' || coalesce(tpp.is_pinned,false)::text || '|' ||
          (select count(*) from file f where f.project_id = p.id and f.deleted_at is null)::text || '|' ||
          (select count(*) from file f where f.project_id = p.id)::text,
          E'\n' order by p.modified_at desc, p.id)), 'empty') digest
  from project p
  join team t on t.id = p.team_id
  left join team_project_profile_rel tpp
         on tpp.project_id = p.id and tpp.team_id = p.team_id
        and tpp.profile_id = :'profile_id'
 where p.team_id = :'team_id' and t.deleted_at is null;

-- Source: backend/src/app/binfile/common.clj  sql:get-file (file with data)
select 'domain_file' section, f.id::text file_id, f.name, f.project_id::text,
       p.team_id::text, coalesce(fd.backend,'legacy-db') backend,
       coalesce(octet_length(fd.data),0)::text data_bytes,
       coalesce(md5(fd.data),'null') data_md5,
       coalesce(fd.metadata::text,'null') metadata,
       f.revn::text, f.vern::text
  from file f
  left join file_data fd on (fd.file_id = f.id and fd.id = f.id)
  join project p on p.id = f.project_id
 where f.id = :'file_id';

-- Source: backend/src/app/rpc/commands/projects.clj  sql:project-permissions
select 'domain_permissions' section, count(*)::text rows,
       coalesce(md5(string_agg(is_owner::text || '|' || is_admin::text || '|' ||
          can_edit::text, ',' order by is_owner, is_admin, can_edit)), 'empty') digest
  from (
    select tpr.is_owner, tpr.is_admin, tpr.can_edit
      from team_profile_rel tpr
      join project p on p.team_id = tpr.team_id
     where p.id = (select project_id from file where id = :'file_id')
       and tpr.profile_id = :'profile_id'
    union all
    select ppr.is_owner, ppr.is_admin, ppr.can_edit
      from project_profile_rel ppr
      join project p on p.id = ppr.project_id
     where ppr.project_id = (select project_id from file where id = :'file_id')
       and ppr.profile_id = :'profile_id'
       and exists (select 1 from team_profile_rel tpr
                    where tpr.team_id = p.team_id
                      and tpr.profile_id = ppr.profile_id)
  ) perms;
