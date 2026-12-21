;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.commands.search
  (:require
   [app.common.data.macros :as dm]
   [app.common.schema :as sm]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.teams :as teams]
   [app.rpc.doc :as-alias doc]
   [app.rpc.permissions :as perms]
   [app.util.services :as sv]))

(def ^:private sql:search-files
  "with projects as (
     select p.*
       from project as p
      inner join team_profile_rel as tpr on (tpr.team_id = p.team_id)
      where tpr.profile_id = ?
        and p.team_id = ?
        and (p.deleted_at is null)
        and (tpr.is_admin = true or
             tpr.is_owner = true or
             tpr.can_edit = true)
      union
     select p.*
       from project as p
      inner join project_profile_rel as ppr on (ppr.project_id = p.id)
      where ppr.profile_id = ?
        and p.team_id = ?
        and (p.deleted_at is null)
        and exists (select 1
                      from team_profile_rel as tpr
                     where tpr.team_id = p.team_id
                       and tpr.profile_id = ppr.profile_id)
        and (p.organization_id is not null or
             ppr.is_admin = true or
             ppr.is_owner = true or
             ppr.can_edit = true)
      union
     select p.*
       from project as p
      inner join logos_project_team_grant as g
         on (g.project_id = p.id and g.organization_id = p.organization_id)
      inner join team_profile_rel as tpr on (tpr.team_id = g.team_id)
      where tpr.profile_id = ?
        and p.team_id = ?
        and p.deleted_at is null
        and g.status = 'active'
     union
     select p.*
       from project as p
      inner join logos_organization_member as om
         on (om.organization_id = p.organization_id
             and om.profile_id = ?)
      where p.team_id = ?
        and p.deleted_at is null
        and om.membership_status = 'active'
        and om.role in ('organization-owner', 'organization-admin')
   )
   select distinct
          f.id,
          f.revn,
          f.project_id,
          f.created_at,
          f.modified_at,
          f.name,
          f.is_shared,
          pr.organization_id,
          ft.media_id
     from file as f
     left join file_thumbnail as ft on (ft.file_id = f.id and ft.revn = f.revn)
    inner join projects as pr on (f.project_id = pr.id)
    where f.name ilike ('%' || ? || '%')
      and (f.deleted_at is null)
      and not exists (select 1 from logos_branch as lb
                       where lb.branch_file_id = f.id
                         and not lb.is_main)
      and (pr.organization_id is null or
           (exists (select 1 from logos_organization as o
                     where o.id = pr.organization_id and o.status = 'active')
            and (exists (select 1 from project_profile_rel as pgrant
                          where pgrant.project_id = pr.id
                            and pgrant.profile_id = ?)
                 or exists (select 1 from logos_organization_member as om
                             where om.organization_id = pr.organization_id
                               and om.profile_id = ?
                               and om.membership_status = 'active'
                               and om.role in ('organization-owner', 'organization-admin'))
                 or exists (select 1 from logos_project_team_grant as g
                             join team_profile_rel as tpr
                               on (tpr.team_id = g.team_id and tpr.profile_id = ?)
                            where g.project_id = pr.id
                              and g.organization_id = pr.organization_id
                              and g.status = 'active'))))
    order by f.created_at asc")

(defn search-files
  [conn profile-id team-id search-term]
  (let [rows (db/exec! conn [sql:search-files
                             profile-id team-id
                             profile-id team-id
                             profile-id team-id
                             profile-id team-id
                             search-term profile-id profile-id profile-id])
        project-ids (into [] (comp (filter :organization-id) (map :project-id)) rows)
        allowed (perms/get-organization-project-permissions-bulk
                 conn profile-id project-ids)]
    (->> rows
         (filter #(or (nil? (:organization-id %))
                      (contains? allowed (:project-id %))))
         (mapv (fn [{:keys [media-id] :as row}]
                 (cond-> (dissoc row :organization-id :media-id)
                   media-id (assoc :thumbnail-id media-id)))))))

(def ^:private schema:search-files
  [:map {:title "search-files"}
   [:team-id ::sm/uuid]
   [:search-term {:optional true} [:string {:max 250}]]])

(sv/defmethod ::search-files
  {::doc/added "1.17"
   ::doc/module :files
   ::sm/params schema:search-files}
  [{:keys [::db/pool] :as cfg} {:keys [::rpc/profile-id team-id search-term]}]
  (dm/with-open [conn (db/open pool)]
    (teams/check-read-permissions! conn profile-id team-id)
    (some->> search-term (search-files conn profile-id team-id))))
