;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.commands.projects
  (:require
   [app.common.data :as d]
   [app.common.data.macros :as dm]
   [app.common.exceptions :as ex]
   [app.common.schema :as sm]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.db.sql :as-alias sql]
   [app.features.logical-deletion :as ldel]
   [app.features.logos-main-protection :as main-prot]
   [app.loggers.audit :as-alias audit]
   [app.loggers.webhooks :as webhooks]
   [app.nitrate :as nitrate]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.teams :as teams]
   [app.rpc.doc :as-alias doc]
   [app.rpc.helpers :as rph]
   [app.rpc.logos-project-roles :as logos.roles]
   [app.rpc.permissions :as perms]
   [app.rpc.quotes :as quotes]
   [app.util.services :as sv]
   [app.worker :as wrk]
   [clojure.string :as str]))

;; --- Check Project Permissions

(def ^:private sql:project-permissions
  "select tpr.is_owner,
          tpr.is_admin,
          tpr.can_edit
     from team_profile_rel as tpr
    inner join project as p on (p.team_id = tpr.team_id)
    where p.id = ?
      and tpr.profile_id = ?
   union all
   select ppr.is_owner,
          ppr.is_admin,
          ppr.can_edit
     from project_profile_rel as ppr
    inner join project as p on (p.id = ppr.project_id)
    where ppr.project_id = ?
      and ppr.profile_id = ?
      and exists (select 1
                    from team_profile_rel as tpr
                   where tpr.team_id = p.team_id
                     and tpr.profile_id = ppr.profile_id)")

(defn- get-native-permissions
  [conn profile-id project-id]
  (let [rows     (db/exec! conn [sql:project-permissions
                                 project-id profile-id
                                 project-id profile-id])
        is-owner (boolean (some :is-owner rows))
        is-admin (boolean (some :is-admin rows))
        can-edit (boolean (some :can-edit rows))]
    (when (seq rows)
      {:is-owner is-owner
       :is-admin (or is-owner is-admin)
       :can-edit (or is-owner is-admin can-edit)
       :can-read true})))

(defn- get-permissions
  [conn profile-id project-id]
  (let [project (db/get conn :project {:id project-id})]
    (if (:organization-id project)
      (perms/get-organization-project-permissions conn profile-id project)
      (get-native-permissions conn profile-id project-id))))

(defn- get-read-permissions
  [cfg profile-id project-id]
  (let [project (db/get cfg :project {:id project-id})]
    (if (:organization-id project)
      (perms/get-organization-project-permissions cfg profile-id project)
      (or (get-native-permissions cfg profile-id project-id)
          (perms/get-organization-owner-permissions cfg profile-id
                                                    :project-id project-id)))))

(def has-edit-permissions?
  (perms/make-edition-predicate-fn get-permissions))

(def has-read-permissions?
  (perms/make-read-predicate-fn get-read-permissions))

(def check-edition-permissions!
  (perms/make-check-fn has-edit-permissions?))

(def check-read-permissions!
  (perms/make-check-fn has-read-permissions?))

(defn- filter-project-rows-by-effective-read
  [cfg profile-id rows]
  (let [rows          (vec rows)
        organization-project-ids
        (into [] (comp (filter :organization-id) (map :id)) rows)
        permissions (perms/get-organization-project-permissions-bulk
                     cfg profile-id organization-project-ids)]
    (filterv #(or (nil? (:organization-id %))
                  (contains? permissions (:id %)))
             rows)))

;; --- PROJECT EDIT AUTHORIZATION LEASE
;;
;; P0-018B1-CF7-F2. `create-file` decides edit authority through
;; `check-edition-permissions!` and then inserts a File into the Project. A
;; Team role demotion or a Project grant revocation that commits in between
;; would leave the insert authorized by authority that no longer exists.
;; `check-edition-permissions-under-lock!` closes that window: it takes a
;; shared `FOR SHARE` lock on the Project row the same writers conflict with,
;; then re-runs the check while the lock is held. The shared mode is the same
;; one Merge and Publish take, so it never forms a wait cycle with them.
;;
;; `create-file` already holds the Team row `FOR UPDATE` when it calls this,
;; so its order is Team -> Project. The Team writers take Team
;; `FOR NO KEY UPDATE` and then write every Project row; taking Project
;; `FOR SHARE` before Team `FOR UPDATE` would form a `40P01` cycle. Callers
;; must therefore hold the Team lock (if any) before this function runs, and
;; must not take a File advisory lock before it.

(def ^:private sql:lock-project-for-edit
  "SELECT p.id
     FROM project AS p
    WHERE p.id = ?
      AND p.deleted_at IS NULL
    FOR SHARE OF p")

(defn check-edition-permissions-under-lock!
  "Authorize an edit of `project-id` while holding the shared Project row
   lock the Team role writers and the Organization Project grant writers
   conflict with. Raises not-found when the Project is gone, and an
   authorization error when the caller has no edit authority under the fresh
   read. Callers that hold a Team row lock must already hold it, because the
   order Team -> Project must not invert."
  [cfg profile-id project-id]
  (when-not (db/exec-one! cfg [sql:lock-project-for-edit project-id])
    (ex/raise :type :not-found
              :code :object-not-found
              :hint "project not found"
              :project-id project-id))
  (check-edition-permissions! cfg profile-id project-id))

;; --- QUERY: Get projects

(def ^:private sql:projects
  "SELECT p.*,
          coalesce(tpp.is_pinned, false) as is_pinned,
          (SELECT count(*) FROM file AS f
            WHERE f.project_id = p.id
              AND f.deleted_at is null
              AND NOT EXISTS (SELECT 1 FROM logos_branch AS lb
                               WHERE lb.branch_file_id = f.id
                                 AND NOT lb.is_main)) AS count,
          (SELECT count(*) FROM file AS f
            WHERE f.project_id = p.id
              AND NOT EXISTS (SELECT 1 FROM logos_branch AS lb
                               WHERE lb.branch_file_id = f.id
                                 AND NOT lb.is_main)) AS total_count
     FROM project AS p
    INNER JOIN team AS t ON (t.id = p.team_id)
     LEFT JOIN team_project_profile_rel AS tpp
            ON (tpp.project_id = p.id AND
                tpp.team_id = p.team_id AND
                tpp.profile_id = ?)
    WHERE p.team_id = ?
      AND t.deleted_at is null
      AND (p.organization_id IS NULL OR
           (EXISTS (SELECT 1 FROM logos_organization AS o
                     WHERE o.id = p.organization_id AND o.status = 'active')))
    ORDER BY p.modified_at DESC")

(defn get-projects
  [conn profile-id team-id]
  (filter-project-rows-by-effective-read
   conn profile-id
   (db/exec! conn [sql:projects profile-id team-id])))

(def ^:private schema:get-projects
  [:map {:title "get-projects"}
   [:team-id ::sm/uuid]])

(sv/defmethod ::get-projects
  {::doc/added "1.18"
   ::doc/changes [["2.12" "This endpoint now return deleted but recoverable projects"]]
   ::sm/params schema:get-projects}
  [cfg {:keys [::rpc/profile-id team-id]}]
  (teams/check-read-permissions! cfg profile-id team-id)
  (get-projects cfg profile-id team-id))

;; --- QUERY: Get all projects

(declare get-all-projects)

(def ^:private schema:get-all-projects
  [:map {:title "get-all-projects"}])

(sv/defmethod ::get-all-projects
  {::doc/added "1.18"
   ::sm/params schema:get-all-projects}
  [{:keys [::db/pool]} {:keys [::rpc/profile-id]}]
  (dm/with-open [conn (db/open pool)]
    (get-all-projects conn profile-id)))

(def sql:all-projects
  "SELECT p.*, t.name AS team_name, t.is_default AS is_default_team
     FROM project AS p
     JOIN team AS t ON t.id = p.team_id
    WHERE t.deleted_at IS NULL AND p.deleted_at IS NULL
      AND ((p.organization_id IS NULL AND
             (EXISTS (SELECT 1 FROM team_profile_rel AS tpr
                       WHERE tpr.team_id = p.team_id
                         AND tpr.profile_id = ?
                         AND (tpr.can_edit OR tpr.is_owner OR tpr.is_admin))
              OR EXISTS (SELECT 1 FROM project_profile_rel AS ppr
                         JOIN team_profile_rel AS tpr
                           ON tpr.team_id = p.team_id
                          AND tpr.profile_id = ppr.profile_id
                        WHERE ppr.project_id = p.id
                          AND ppr.profile_id = ?
                          AND (ppr.can_edit OR ppr.is_owner OR ppr.is_admin))))
        OR (p.organization_id IS NOT NULL
            AND EXISTS (SELECT 1 FROM logos_organization AS o
                         WHERE o.id = p.organization_id AND o.status = 'active')
            ))
    ORDER BY team_name, p.name")

(defn get-all-projects
  [conn profile-id]
  (filter-project-rows-by-effective-read
   conn profile-id
   (db/exec! conn [sql:all-projects
                   profile-id profile-id])))

;; --- QUERY: Get project

(def ^:private schema:get-project
  [:map {:title "get-project"}
   [:id ::sm/uuid]])

(sv/defmethod ::get-project
  {::doc/added "1.18"
   ::rpc/id-type :project
   ::sm/params schema:get-project}
  [{:keys [::db/pool] :as cfg} {:keys [::rpc/profile-id id]}]
  (dm/with-open [conn (db/open pool)]
    (let [project (db/get-by-id conn :project id)]
      (check-read-permissions! cfg profile-id id)
      ;; Include the effective permissions so the Workspace can honor a
      ;; Project grant that allows editing even when the Team role is a
      ;; viewer (an external Organization Project grantee).
      (assoc project :permissions (get-read-permissions cfg profile-id id)))))



;; --- MUTATION: Create Project

(defn- create-project
  [{:keys [::db/conn] :as cfg} {:keys [::rpc/request-at profile-id team-id] :as params}]
  (assert (ct/inst? request-at) "expect request-at assigned")
  (let [params    (-> params
                      (assoc :created-at request-at)
                      (assoc :modified-at request-at))
        project   (if-let [organization-id (:organization-id params)]
                    (teams/create-project conn params organization-id)
                    (teams/create-project conn params))
        timestamp (::rpc/request-at params)]
    (teams/create-project-role conn profile-id (:id project) :owner)
    (db/insert! conn :team-project-profile-rel
                {:id (uuid/next)
                 :project-id (:id project)
                 :profile-id profile-id
                 :created-at timestamp
                 :modified-at timestamp
                 :team-id team-id
                 :is-pinned false})
    (assoc project :is-pinned false)))

(def ^:private schema:create-project
  [:map {:title "create-project" :closed true}
   [:team-id ::sm/uuid]
   [:name [:string {:max 250 :min 1}]]])

(sv/defmethod ::create-project
  {::doc/added "1.18"
   ::doc/changes [["2.19" "The optional :id param is rejected with a params-validation error; the server always generates the identifier"]]
   ::webhooks/event? true
   ::sm/params schema:create-project}
  [cfg {:keys [::rpc/profile-id team-id] :as params}]

  (teams/check-edition-permissions! cfg profile-id team-id)
  (quotes/check! cfg {::quotes/id ::quotes/projects-per-team
                      ::quotes/profile-id profile-id
                      ::quotes/team-id team-id})

  (let [params  (assoc params :profile-id profile-id)
        project (db/tx-run! cfg create-project params)]
    (rph/with-meta project {::audit/props {:id (:id project)}})))

;; --- MUTATION: Create Logos Organization Project

(def ^:private schema:create-organization-project
  [:map {:title "create-logos-organization-project" :closed true}
   [:organization-id ::sm/uuid]
   [:team-id ::sm/uuid]
   [:name [:string {:max 250 :min 1}]]])

(def ^:private sql:organization-project-governance
  "SELECT o.id FROM logos_organization AS o
     JOIN logos_organization_member AS m ON m.organization_id = o.id
    WHERE o.id = ? AND o.status = 'active'
      AND m.profile_id = ? AND m.membership_status = 'active'
      AND m.role IN ('organization-owner', 'organization-admin')
    FOR SHARE OF o, m")

(defn- create-organization-project
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id organization-id team-id] :as params}]
  (when-not (db/exec-one! conn [sql:organization-project-governance
                                organization-id profile-id])
    (ex/raise :type :not-found
              :code :object-not-found
              :hint "not found"))
  (teams/check-edition-permissions! conn profile-id team-id)
  (create-project cfg (assoc params :organization-id organization-id)))

(sv/defmethod ::create-logos-organization-project
  {::doc/added "2.19"
   ::webhooks/event? true
   ::sm/params schema:create-organization-project}
  [cfg {:keys [::rpc/profile-id team-id] :as params}]
  ;; This is separate from the Organization dashboard flag. It remains OFF
  ;; until all Project/File discovery and auxiliary routes are scope-aware.
  (when-not (and (contains? cf/flags :logos-organizations)
                 (contains? cf/flags :logos-organization-projects))
    (ex/raise :type :validation
              :code :feature-disabled
              :hint "organization project creation is disabled"))
  (quotes/check! cfg {::quotes/id ::quotes/projects-per-team
                      ::quotes/profile-id profile-id
                      ::quotes/team-id team-id})
  (let [project (db/tx-run! cfg create-organization-project
                            (assoc params :profile-id profile-id))]
    (rph/with-meta project {::audit/props {:id (:id project)}})))

;; --- QUERY: Get Logos Organization Projects

(defn- assert-organization-projects-enabled
  "The Organization Project surface stays off until both flags are on. The
   listing is part of that surface, so it fails closed the same way creation
   does."
  []
  (when-not (and (contains? cf/flags :logos-organizations)
                 (contains? cf/flags :logos-organization-projects))
    (ex/raise :type :validation
              :code :feature-disabled
              :hint "organization projects feature is disabled")))

(def ^:private sql:organization-projects-for-profile
  "SELECT p.id, p.name, p.organization_id, p.team_id, p.modified_at,
          o.name AS organization_name,
          (SELECT count(*) FROM file AS f
            WHERE f.project_id = p.id
              AND f.deleted_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM logos_branch AS lb
                               WHERE lb.branch_file_id = f.id
                                 AND NOT lb.is_main)) AS file_count
     FROM project AS p
     JOIN logos_organization AS o ON (o.id = p.organization_id)
    WHERE o.status = 'active'
      AND p.deleted_at IS NULL
    ORDER BY p.modified_at DESC, p.id")

(def ^:private schema:organization-project-summary
  [:map {:title "LogosOrganizationProject"}
   [:id ::sm/uuid]
   [:name ::sm/text]
   [:organization-id ::sm/uuid]
   [:organization-name ::sm/text]
   [:team-id ::sm/uuid]
   [:modified-at ct/schema:inst]
   [:file-count ::sm/int]
   [:is-owner :boolean]
   [:is-admin :boolean]
   [:can-edit :boolean]])

(def ^:private schema:get-organization-projects
  [:map {:title "get-logos-organization-projects" :closed true}])

(defn- organization-project-row->summary
  [row permissions]
  {:id                (:id row)
   :name              (:name row)
   :organization-id   (:organization-id row)
   :organization-name (:organization-name row)
   :team-id           (:team-id row)
   :modified-at       (:modified-at row)
   :file-count        (:file-count row)
   :is-owner          (boolean (:is-owner permissions))
   :is-admin          (boolean (:is-admin permissions))
   :can-edit          (boolean (:can-edit permissions))})

(sv/defmethod ::get-logos-organization-projects
  "List the Organization Projects the authenticated profile can reach through
  an explicit Project grant. Organization membership alone does not appear
  here; the grant is the only source of visibility."
  {::doc/added "2.19"
   ::sm/params schema:get-organization-projects
   ::sm/result [:vector schema:organization-project-summary]}
  [cfg {:keys [::rpc/profile-id]}]
  (assert-organization-projects-enabled)
  (db/run! cfg (fn [{:keys [::db/conn]}]
                 (let [rows (db/exec! conn [sql:organization-projects-for-profile])
                       permissions
                       (perms/get-organization-project-permissions-bulk
                        conn profile-id (map :id rows))]
                   (into []
                         (keep (fn [row]
                                 (when-let [effective (get permissions (:id row))]
                                   (organization-project-row->summary row effective))))
                         rows)))))

;; --- QUERY: Get Logos Organization Project Grants

(def ^:private sql:organization-project-admin-grant
  "SELECT 1
     FROM project AS p
     JOIN logos_organization AS o ON (o.id = p.organization_id)
     JOIN project_profile_rel AS ppr ON (ppr.project_id = p.id)
    WHERE p.id = ?
      AND o.status = 'active'
      AND p.deleted_at IS NULL
      AND ppr.profile_id = ?
      AND (ppr.is_owner OR ppr.is_admin)
    LIMIT 1")

(def ^:private sql:organization-project-grants
  "SELECT ppr.profile_id, ppr.is_owner, ppr.is_admin, ppr.can_edit,
          pr.fullname, pr.email
     FROM project_profile_rel AS ppr
     JOIN profile AS pr ON (pr.id = ppr.profile_id)
    WHERE ppr.project_id = ?
    ORDER BY ppr.created_at, ppr.profile_id")

(def ^:private schema:organization-project-grant
  [:map {:title "LogosOrganizationProjectGrant"}
   [:profile-id ::sm/uuid]
   [:fullname [:maybe ::sm/text]]
   [:email [:maybe ::sm/text]]
   [:role ::sm/text]
   [:is-owner :boolean]
   [:is-admin :boolean]
   [:can-edit :boolean]])

(def ^:private schema:get-organization-project-grants
  [:map {:title "get-logos-organization-project-grants" :closed true}
   [:project-id ::sm/uuid]])

(defn- grant-role
  [{:keys [is-owner is-admin can-edit]}]
  (cond
    is-owner  "project-owner"
    is-admin  "project-admin"
    can-edit  "project-editor"
    :else     "project-viewer"))

(sv/defmethod ::get-logos-organization-project-grants
  "List the explicit Project grants for an Organization Project. Only a
  Project owner or admin may read the list; Organization governance alone is
  not enough."
  {::doc/added "2.19"
   ::sm/params schema:get-organization-project-grants
   ::sm/result [:vector schema:organization-project-grant]}
  [cfg {:keys [::rpc/profile-id project-id]}]
  (assert-organization-projects-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (when-not (db/exec-one! conn [sql:organization-project-admin-grant
                                           project-id profile-id])
               (ex/raise :type :not-found
                         :code :object-not-found
                         :hint "not found"))
             (->> (db/exec! conn [sql:organization-project-grants project-id])
                  (mapv (fn [row]
                          {:profile-id (:profile-id row)
                           :fullname   (:fullname row)
                           :email      (:email row)
                           :role       (grant-role row)
                           :is-owner   (boolean (:is-owner row))
                           :is-admin   (boolean (or (:is-owner row) (:is-admin row)))
                           :can-edit   (boolean (or (:is-owner row) (:is-admin row) (:can-edit row)))}))))))

;; --- MUTATION: Update Logos Organization Project Grant

(def ^:private project-role-flags
  "The only Project roles a client may submit. Permission bits are derived
  here, never accepted from the request."
  {"project-owner"  {:is-owner true  :is-admin true  :can-edit true}
   "project-admin"  {:is-owner false :is-admin true  :can-edit true}
   "project-editor" {:is-owner false :is-admin false :can-edit true}
   "project-viewer" {:is-owner false :is-admin false :can-edit false}})

(def ^:private owner-delegable-roles
  (set (keys project-role-flags)))

(def ^:private admin-delegable-roles
  #{"project-editor" "project-viewer"})

(def ^:private schema:update-organization-project-grant
  [:map {:title "update-logos-organization-project-grant" :closed true}
   [:project-id ::sm/uuid]
   [:email [:string {:max 254 :min 3}]]
   [:role [:enum "project-owner" "project-admin" "project-editor" "project-viewer"]]])

(def ^:private schema:delete-organization-project-grant
  [:map {:title "delete-logos-organization-project-grant" :closed true}
   [:project-id ::sm/uuid]
   [:email [:string {:max 254 :min 3}]]])

(def ^:private sql:lock-organization-project
  "SELECT p.id, p.organization_id
     FROM project AS p
     JOIN logos_organization AS o ON (o.id = p.organization_id)
    WHERE p.id = ?
      AND p.deleted_at IS NULL
      AND o.status = 'active'
    FOR UPDATE OF p")

(def ^:private sql:lock-project-grant
  "SELECT is_owner, is_admin, can_edit
     FROM project_profile_rel
    WHERE project_id = ? AND profile_id = ?
    FOR UPDATE")

(def ^:private sql:active-profile-by-email
  "SELECT id FROM profile
    WHERE lower(email) = lower(?)
      AND deleted_at IS NULL")

(def ^:private sql:count-other-project-owners
  "SELECT count(*) AS n
     FROM project_profile_rel
    WHERE project_id = ?
      AND profile_id <> ?
      AND is_owner = true")

(def ^:private sql:upsert-project-grant
  "INSERT INTO project_profile_rel
     (project_id, profile_id, is_owner, is_admin, can_edit)
   VALUES (?, ?, ?, ?, ?)
   ON CONFLICT (project_id, profile_id)
   DO UPDATE SET is_owner    = excluded.is_owner,
                 is_admin    = excluded.is_admin,
                 can_edit    = excluded.can_edit,
                 modified_at = clock_timestamp()
   RETURNING is_owner, is_admin, can_edit")

(def ^:private sql:delete-project-grant
  "DELETE FROM project_profile_rel
    WHERE project_id = ? AND profile_id = ?")

(defn- lock-active-organization-project!
  "Lock the Project row and fail closed when it is standalone, deleted or
  belongs to an Organization that is not active. The Organization scope is
  read from the database, never from the request."
  [conn project-id]
  (or (db/exec-one! conn [sql:lock-organization-project project-id])
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found")))

(defn- check-grant-management!
  "Return the caller's direct Project grant when it allows management. Team
  membership, Organization governance and Organization membership are not
  enough. An unauthorized caller gets the same not-found result as a missing
  Project."
  [conn project-id profile-id]
  (lock-active-organization-project! conn project-id)
  (let [actor (db/exec-one! conn [sql:lock-project-grant project-id profile-id])]
    (when-not (and actor (or (:is-owner actor) (:is-admin actor)))
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found"))
    actor))

(defn- resolve-grant-target!
  [conn email]
  (let [email (str/trim email)]
    (when (str/blank? email)
      (ex/raise :type :validation
                :code :invalid-profile
                :hint "target profile not found"))
    (let [profile (db/exec-one! conn [sql:active-profile-by-email email])]
      (when (or (nil? profile) (= uuid/zero (:id profile)))
        (ex/raise :type :validation
                  :code :invalid-profile
                  :hint "target profile not found"))
      profile)))

(defn- check-role-authority!
  "An owner may delegate every Project role. An admin may delegate only the
  editor and viewer roles, so an admin cannot create or promote an owner or
  another admin."
  [actor role]
  (let [allowed (if (:is-owner actor) owner-delegable-roles admin-delegable-roles)]
    (when-not (contains? allowed role)
      (ex/raise :type :validation
                :code :insufficient-permissions
                :hint "role is above the caller's delegation authority"))))

(defn- check-target-authority!
  "An admin cannot change or revoke an owner or admin grant."
  [actor target]
  (when (and (not (:is-owner actor))
             (or (:is-owner target) (:is-admin target)))
    (ex/raise :type :validation
              :code :insufficient-permissions
              :hint "grant is above the caller's delegation authority")))

(defn- check-last-owner!
  "Refuse to remove the only remaining effective owner. The count runs inside
  the same transaction that holds the Project row lock."
  [conn project-id profile-id]
  (let [{:keys [n]} (db/exec-one! conn [sql:count-other-project-owners
                                        project-id profile-id])]
    (when (zero? n)
      (ex/raise :type :validation
                :code :last-owner
                :hint "the project must keep at least one owner"))))

(defn- update-organization-project-grant
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id project-id email role]}]
  (let [actor   (check-grant-management! conn project-id profile-id)
        target  (resolve-grant-target! conn email)
        current (db/exec-one! conn [sql:lock-project-grant project-id (:id target)])]
    (check-role-authority! actor role)
    (when (some? current)
      (check-target-authority! actor current))
    (when (and (:is-owner current) (not= "project-owner" role))
      (check-last-owner! conn project-id (:id target)))
    (let [flags (get project-role-flags role)
          row   (db/exec-one! conn [sql:upsert-project-grant
                                    project-id (:id target)
                                    (:is-owner flags)
                                    (:is-admin flags)
                                    (:can-edit flags)])]
      (rph/with-meta {:profile-id (:id target)
                      :role       (grant-role row)}
        {::audit/props {:project-id project-id
                        :profile-id (:id target)
                        :role       role}}))))

(sv/defmethod ::update-logos-organization-project-grant
  "Grant an Organization Project role to an active profile, or change an
  existing grant. The command is an idempotent upsert: repeating the same
  request leaves one grant row. Only a direct Project owner or admin may call
  it, and the role must stay within the caller's delegation authority."
  {::doc/added "2.19"
   ::webhooks/event? true
   ::sm/params schema:update-organization-project-grant}
  [cfg params]
  (assert-organization-projects-enabled)
  (db/tx-run! cfg update-organization-project-grant params))

(defn- delete-organization-project-grant
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id project-id email]}]
  (let [actor   (check-grant-management! conn project-id profile-id)
        target  (resolve-grant-target! conn email)
        current (db/exec-one! conn [sql:lock-project-grant project-id (:id target)])]
    (when (some? current)
      (check-target-authority! actor current)
      (when (:is-owner current)
        (check-last-owner! conn project-id (:id target)))
      (db/exec-one! conn [sql:delete-project-grant project-id (:id target)]))
    ;; A repeated revocation is a successful no-op.
    (rph/with-meta {:profile-id (:id target) :revoked true}
      {::audit/props {:project-id project-id
                      :profile-id (:id target)}})))

(sv/defmethod ::delete-logos-organization-project-grant
  "Revoke an explicit Organization Project grant. Only a direct Project owner
  or admin may call it. Revoking a grant that does not exist succeeds without
  writing. The last effective owner cannot be removed."
  {::doc/added "2.19"
   ::webhooks/event? true
   ::sm/params schema:delete-organization-project-grant}
  [cfg params]
  (assert-organization-projects-enabled)
  (db/tx-run! cfg delete-organization-project-grant params))

;; --- MUTATION: Toggle Project Pin

(def ^:private project-team-grant-roles
  (into #{} (map name) logos.roles/role-priority))

(def ^:private schema:organization-project-team-grant
  [:map {:title "LogosOrganizationProjectTeamGrant"}
   [:id ::sm/uuid]
   [:organization-id ::sm/uuid]
   [:project-id ::sm/uuid]
   [:team-id ::sm/uuid]
   [:role ::sm/text]
   [:status ::sm/text]
   [:created-by [:maybe ::sm/uuid]]
   [:modified-by [:maybe ::sm/uuid]]
   [:revoked-by [:maybe ::sm/uuid]]
   [:created-at ct/schema:inst]
   [:modified-at ct/schema:inst]
   [:revoked-at [:maybe ct/schema:inst]]])

(def ^:private sql:organization-project-team-grants
  "SELECT id, organization_id, project_id, team_id, role, status,
          created_by, modified_by, revoked_by, created_at, modified_at,
          revoked_at
     FROM logos_project_team_grant
    WHERE project_id = ?
    ORDER BY created_at, team_id, id")

(def ^:private sql:lock-team-grant-project
  "SELECT p.id, p.organization_id
     FROM project AS p
     JOIN logos_organization AS o ON (o.id = p.organization_id)
    WHERE p.id = ?
      AND p.deleted_at IS NULL
      AND o.status = 'active'
    FOR UPDATE OF p")

(def ^:private sql:lock-team-grant-team
  "SELECT id FROM team
    WHERE id = ? AND deleted_at IS NULL
    FOR KEY SHARE")

(def ^:private sql:upsert-organization-project-team-grant
  "INSERT INTO logos_project_team_grant
     (organization_id, project_id, team_id, role, status,
      created_by, modified_by)
   VALUES (?, ?, ?, ?, 'active', ?, ?)
   ON CONFLICT (project_id, team_id) WHERE status = 'active'
   DO UPDATE SET role = EXCLUDED.role,
                 modified_by = EXCLUDED.modified_by,
                 modified_at = clock_timestamp()
   RETURNING *")

(def ^:private sql:revoke-organization-project-team-grant
  "UPDATE logos_project_team_grant
      SET status = 'revoked',
          revoked_by = ?,
          revoked_at = clock_timestamp(),
          modified_by = ?,
          modified_at = clock_timestamp()
    WHERE project_id = ?
      AND team_id = ?
      AND status = 'active'
  RETURNING id")

(defn- lock-team-grant-project!
  [conn project-id]
  (or (db/exec-one! conn [sql:lock-team-grant-project project-id])
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found")))

(defn- check-team-grant-scope!
  [cfg conn profile-id organization-id team-id]
  (when-not (db/exec-one! conn [sql:lock-team-grant-team team-id])
    (ex/raise :type :not-found
              :code :object-not-found
              :hint "not found"))
  (let [team (try
               (nitrate/call cfg :get-team-organization
                             {::rpc/profile-id profile-id :team-id team-id})
               (catch Exception _ nil))]
    (when-not (= organization-id (get-in team [:organization :id]))
      (ex/raise :type :validation
                :code :invalid-team-organization-scope
                :hint "Team and Project must belong to the same active Organization"))))

(defn- get-organization-project-team-grants
  [cfg {:keys [::rpc/profile-id project-id]}]
  (assert-organization-projects-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (check-grant-management! conn project-id profile-id)
             (db/exec! conn [sql:organization-project-team-grants project-id]))))

(sv/defmethod ::get-logos-organization-project-team-grants
  "Return Team grant provenance only to a direct Project owner or admin."
  {::doc/added "2.20"
   ::sm/params schema:get-organization-project-grants
   ::sm/result [:vector schema:organization-project-team-grant]}
  [cfg params]
  (get-organization-project-team-grants cfg params))

(def ^:private schema:update-organization-project-team-grant
  [:map {:title "update-logos-organization-project-team-grant" :closed true}
   [:project-id ::sm/uuid]
   [:team-id ::sm/uuid]
   [:role [:enum "head-of-design" "ux-ui-designer" "developer"
           "ux-researcher" "project-viewer"]]])

(defn- update-organization-project-team-grant
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id project-id team-id role]}]
  (let [{:keys [organization-id]} (lock-team-grant-project! conn project-id)]
    (check-grant-management! conn project-id profile-id)
    (when-not (contains? project-team-grant-roles role)
      (ex/raise :type :validation
                :code :invalid-project-role
                :hint "unsupported Project role"))
    (check-team-grant-scope! cfg conn profile-id organization-id team-id)
    (let [row (db/exec-one! conn [sql:upsert-organization-project-team-grant
                                  organization-id project-id team-id role
                                  profile-id profile-id])]
      (rph/with-meta {:id (:id row)
                      :project-id project-id
                      :team-id team-id
                      :role role
                      :status (:status row)}
        {::audit/props {:project-id project-id
                        :team-id team-id
                        :role role}}))))

(sv/defmethod ::update-logos-organization-project-team-grant
  "Create or update one explicit Team-to-Project role grant. Organization
  scope is verified from Nitrate and the database; client flags are rejected."
  {::doc/added "2.20"
   ::webhooks/event? true
   ::sm/params schema:update-organization-project-team-grant}
  [cfg params]
  (assert-organization-projects-enabled)
  (db/tx-run! cfg update-organization-project-team-grant params))

(def ^:private schema:delete-organization-project-team-grant
  [:map {:title "delete-logos-organization-project-team-grant" :closed true}
   [:project-id ::sm/uuid]
   [:team-id ::sm/uuid]])

(defn- delete-organization-project-team-grant
  [{:keys [::db/conn]} {:keys [::rpc/profile-id project-id team-id]}]
  (lock-team-grant-project! conn project-id)
  (check-grant-management! conn project-id profile-id)
  (let [rows (db/exec! conn [sql:revoke-organization-project-team-grant
                             profile-id profile-id project-id team-id])]
    (rph/with-meta {:project-id project-id
                    :team-id team-id
                    :revoked (boolean (seq rows))}
      {::audit/props {:project-id project-id
                      :team-id team-id
                      :revoked (boolean (seq rows))}})))

(sv/defmethod ::delete-logos-organization-project-team-grant
  "Revoke an active Team-to-Project role grant. Revocation is serialized by
  the Project lock shared with protected content writes."
  {::doc/added "2.20"
   ::webhooks/event? true
   ::sm/params schema:delete-organization-project-team-grant}
  [cfg params]
  (assert-organization-projects-enabled)
  (db/tx-run! cfg delete-organization-project-team-grant params))

(def ^:private
  sql:update-project-pin
  "insert into team_project_profile_rel (team_id, project_id, profile_id, is_pinned)
   values (?, ?, ?, ?)
       on conflict (team_id, project_id, profile_id)
       do update set is_pinned=?")

(def ^:private schema:update-project-pin
  [:map {:title "update-project-pin"}
   [:team-id ::sm/uuid]
   [:is-pinned ::sm/boolean]
   [:id ::sm/uuid]])

(sv/defmethod ::update-project-pin
  {::doc/added "1.18"
   ::rpc/id-type :project
   ::sm/params schema:update-project-pin
   ::webhooks/batch-timeout (ct/duration "5s")
   ::webhooks/batch-key (webhooks/key-fn ::rpc/profile-id :id)
   ::webhooks/event? true
   ::db/transaction true}
  [{:keys [::db/conn] :as cfg} {:keys [::rpc/profile-id id team-id is-pinned] :as params}]
  (check-read-permissions! cfg profile-id id)
  (db/exec-one! conn [sql:update-project-pin team-id id profile-id is-pinned is-pinned])
  nil)

;; --- MUTATION: Rename Project

(declare rename-project)

(def ^:private schema:rename-project
  [:map {:title "rename-project"}
   [:name [:string {:max 250 :min 1}]]
   [:id ::sm/uuid]])

(sv/defmethod ::rename-project
  {::doc/added "1.18"
   ::rpc/id-type :project
   ::sm/params schema:rename-project
   ::webhooks/event? true
   ::db/transaction true}
  [{:keys [::db/conn]} {:keys [::rpc/profile-id id name] :as params}]
  (check-edition-permissions! conn profile-id id)
  (let [project (db/get-by-id conn :project id ::sql/for-update true)
        name    (d/normalize-string name)]
    (db/update! conn :project
                {:name name}
                {:id id})
    (rph/with-meta (rph/wrap)
      {::audit/props {:team-id (:team-id project)
                      :prev-name (:name project)}})))

;; --- MUTATION: Delete Project

(defn- delete-project
  [conn team project-id]
  (main-prot/assert-project-lifecycle-allowed! conn project-id :delete-project)
  (let [delay   (ldel/get-deletion-delay team)
        project (db/update! conn :project
                            {:deleted-at (ct/in-future delay)}
                            {:id project-id}
                            {::db/return-keys true})]

    (when (:is-default project)
      (ex/raise :type :validation
                :code :non-deletable-project
                :hint "impossible to delete default project"))

    (wrk/submit! {::db/conn conn
                  ::wrk/task :delete-object
                  ::wrk/params {:object :project
                                :deleted-at (:deleted-at project)
                                :id project-id}})

    project))

(def ^:private schema:delete-project
  [:map {:title "delete-project"}
   [:id ::sm/uuid]])

(sv/defmethod ::delete-project
  {::doc/added "1.18"
   ::rpc/id-type :project
   ::sm/params schema:delete-project
   ::webhooks/event? true
   ::db/transaction true}
  [{:keys [::db/conn]} {:keys [::rpc/profile-id id] :as params}]
  (check-edition-permissions! conn profile-id id)
  (let [team    (teams/get-team conn
                                :profile-id profile-id
                                :project-id id)
        project (delete-project conn team id)]
    (rph/with-meta (rph/wrap)
      {::audit/props {:team-id (:team-id project)
                      :name (:name project)
                      :created-at (:created-at project)
                      :modified-at (:modified-at project)}})))
