;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.permissions
  "A permission checking helper factories."
  (:require
   [app.binfile.common :as bfc]
   [app.common.exceptions :as ex]
   [app.common.logging :as l]
   [app.common.schema :as sm]
   [app.config :as cf]
   [app.db :as db]
   [app.nitrate :as nitrate]
   [app.rpc :as-alias rpc]
   [app.rpc.logos-project-roles :as logos.roles]))

(def schema:permissions
  [:map {:title "Permissions"}
   [:type {:gen/elements [:membership :share-link]} :keyword]
   [:is-owner ::sm/boolean]
   [:is-admin ::sm/boolean]
   [:can-edit ::sm/boolean]
   [:can-read ::sm/boolean]
   [:is-logged ::sm/boolean]])

(def valid-roles
  #{:admin :owner :editor :viewer})

(def ^:dynamic ^:no-doc *enable-team-project-grants-for-tests*
  "Test-only opt-in. Runtime configuration cannot enable Team-derived access."
  false)

(defn assign-role-flags
  [params role]
  (assert (contains? valid-roles role) "expected a valid role")
  (cond-> params
    (= role :owner)
    (assoc :is-owner true
           :is-admin true
           :can-edit true)

    (= role :admin)
    (assoc :is-owner false
           :is-admin true
           :can-edit true)

    (= role :editor)
    (assoc :is-owner false
           :is-admin false
           :can-edit true)

    (= role :viewer)
    (assoc :is-owner false
           :is-admin false
           :can-edit false)))

(defn make-admin-predicate-fn
  "A simple factory for admin permission predicate functions."
  [qfn]
  (assert (fn? qfn) "expected a function")
  (fn check
    ([perms] (:is-admin perms))
    ([conn & args] (check (apply qfn conn args)))))

(defn make-edition-predicate-fn
  "A simple factory for edition permission predicate functions."
  [qfn]
  (assert (fn? qfn) "expected a function")
  (fn check
    ([perms] (:can-edit perms))
    ([conn & args] (check (apply qfn conn args)))))

(defn make-read-predicate-fn
  "A simple factory for read permission predicate functions."
  [qfn]
  (assert (fn? qfn) "expected a function")
  (fn check
    ([perms] (:can-read perms))
    ([conn & args] (check (apply qfn conn args)))))

(defn make-comment-predicate-fn
  "A simple factory for comment permission predicate functions."
  [qfn]
  (assert (fn? qfn) "expected a function")
  (fn check
    ([perms]
     (and (:is-logged perms) (= (:who-comment perms) "all")))
    ([conn & args]
     (check (apply qfn conn args)))))

(defn make-check-fn
  "Helper that converts a predicate permission function to a check
  function (function that raises an exception)."
  [pred]
  (fn [& args]
    (when-not (apply pred args)
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found"))))

;; --- Organization owner (Nitrate) viewer access
;;
;; Read-permission helpers that augment normal Penpot membership with
;; Nitrate organization-owner viewer access. Edit/admin permission
;; providers intentionally stay membership-only.

(def viewer-role-flags
  "Role flags granted to a non-member organization owner: read-only.
  Shared so callers that build full team/file rows shape permissions the
  same way the permission lookups do."
  {:is-owner false
   :is-admin false
   :can-edit false})

(def ^:private sql:get-team-id-for-project
  "SELECT team_id FROM project WHERE id = ?")

(def ^:private sql:get-team-id-for-file
  "SELECT p.team_id
     FROM file AS f
     JOIN project AS p ON (p.id = f.project_id)
    WHERE f.id = ?")

(defn get-team-id-for-project
  [cfg project-id]
  (some-> (db/exec-one! cfg [sql:get-team-id-for-project project-id])
          (:team-id)))

(defn get-team-id-for-file
  [cfg file-id]
  (some-> (db/exec-one! cfg [sql:get-team-id-for-file file-id])
          (:team-id)))

(defn resolve-team-id
  [cfg {:keys [team-id project-id file-id]}]
  (cond
    (some? team-id)    team-id
    (some? project-id) (get-team-id-for-project cfg project-id)
    (some? file-id)    (get-team-id-for-file cfg file-id)))

(defn get-organization-owner-permissions
  "When `profile-id` is a non-member owner of the organization that owns
  the team/project/file referenced by `params`, returns read-only viewer
  permissions; otherwise nil."
  [cfg profile-id & {:as params}]
  (when-let [team-id (resolve-team-id cfg params)]
    (when (nitrate/organization-owner-of-team? cfg profile-id team-id)
      (assoc viewer-role-flags
             :can-read true
             :type :membership
             :is-logged (some? profile-id)))))

;; Project organization scope has one source of truth: a nullable
;; project.organization_id. No scope_kind column or second state machine is
;; needed. Until that additive column exists, native project rows lack the key
;; and continue down the standalone permission path.
(def ^:private sql:get-project-for-file
  "SELECT p.* FROM project AS p JOIN file AS f ON f.project_id = p.id
    WHERE f.id = ?")

(def ^:private sql:get-direct-project-role
  "SELECT is_owner, is_admin, can_edit FROM project_profile_rel
    WHERE project_id = ? AND profile_id = ?")

(def ^:private sql:get-organization-governance-role
  "SELECT m.role
     FROM logos_organization_member AS m
    WHERE m.organization_id = ?
      AND m.profile_id = ?
      AND m.membership_status = 'active'
      AND m.role IN ('organization-owner', 'organization-admin')")

(def ^:private sql:active-organization-project
  "SELECT p.id
     FROM project AS p
    WHERE p.id = ?
      AND p.organization_id = ?
      AND p.deleted_at IS NULL")

(def ^:private sql:active-organization-team-project-grants
  "SELECT g.id AS grant_id, g.team_id, g.role, g.status
     FROM logos_project_team_grant AS g
     JOIN team_profile_rel AS tpr
       ON (tpr.team_id = g.team_id AND tpr.profile_id = ?)
     JOIN team AS t ON (t.id = g.team_id)
     JOIN profile AS pr ON (pr.id = tpr.profile_id)
    WHERE g.project_id = ?
      AND g.organization_id = ?
      AND g.status = 'active'
      AND t.deleted_at IS NULL
      AND pr.deleted_at IS NULL
    ORDER BY g.team_id, g.id")

(defn- resolve-organization-team-grant
  [cfg profile-id project-id organization-id]
  (let [grants (db/exec! cfg [sql:active-organization-team-project-grants
                              profile-id project-id organization-id])]
    (when (seq grants)
      ;; Team-to-Organization scope is owned by Nitrate. If it is unavailable,
      ;; omits a Team, or returns a different scope, the grant is not effective.
      (let [teams (try
                    (nitrate/call cfg :get-teams-organizations
                                  {::rpc/profile-id profile-id
                                   :team-ids (mapv :team-id grants)})
                    (catch Exception cause
                      (l/warn :hint "unable to verify Team Project grant scope"
                              :project-id project-id
                              :cause cause)
                      nil))
            same-scope-team-ids
            (into #{}
                  (keep (fn [{:keys [id organization]}]
                          (when (= organization-id (:id organization)) id)))
                  teams)
            eligible (->> grants
                          (filter #(contains? same-scope-team-ids (:team-id %)))
                          (map #(update % :role keyword)))
            decision (logos.roles/resolve-role {:team-grants eligible})]
        (when decision
          (let [membership (try
                             (nitrate/call cfg :get-organization-membership
                                           {::rpc/profile-id profile-id
                                            :profile-id profile-id
                                            :organization-id organization-id})
                             (catch Exception cause
                               (l/warn :hint "unable to verify Team Project member"
                                       :project-id project-id
                                       :cause cause)
                               nil))]
            (when (:is-member membership)
              ;; Provenance stays inside the server resolver. Public
              ;; permission maps expose only established access booleans.
              (select-keys decision [:role :source :team-id :grant-id]))))))))

(def ^:private sql:organization-project-authorization-context
  "SELECT p.id, p.organization_id,
          ppr.is_owner, ppr.is_admin, ppr.can_edit,
          om.role AS organization_role,
          om.membership_status AS organization_membership_status
     FROM project AS p
     JOIN logos_organization AS o ON o.id = p.organization_id
     LEFT JOIN project_profile_rel AS ppr
       ON (ppr.project_id = p.id AND ppr.profile_id = ?)
     LEFT JOIN logos_organization_member AS om
       ON (om.organization_id = p.organization_id
           AND om.profile_id = ?
           AND om.membership_status = 'active')
    WHERE p.id = ANY(?::uuid[])
      AND p.deleted_at IS NULL
      AND o.status = 'active'")

(def ^:private sql:organization-project-team-grants-for-profile
  "SELECT g.id AS grant_id, g.project_id, g.organization_id,
          g.team_id, g.role, g.status
     FROM logos_project_team_grant AS g
     JOIN project AS p
       ON (p.id = g.project_id
           AND p.organization_id = g.organization_id)
     JOIN logos_organization AS o
       ON (o.id = p.organization_id AND o.status = 'active')
     JOIN team_profile_rel AS tpr
       ON (tpr.team_id = g.team_id AND tpr.profile_id = ?)
     JOIN team AS t ON (t.id = g.team_id AND t.deleted_at IS NULL)
     JOIN profile AS pr ON (pr.id = tpr.profile_id AND pr.deleted_at IS NULL)
    WHERE g.project_id = ANY(?::uuid[])
      AND g.status = 'active'
      AND p.deleted_at IS NULL
    ORDER BY g.project_id, g.team_id, g.id")

(defn- direct-project-permissions
  [{:keys [is-owner is-admin can-edit]}]
  {:type :membership
   :is-owner (boolean is-owner)
   :is-admin (boolean (or is-owner is-admin))
   :can-edit (boolean (or is-owner is-admin can-edit))
   :can-read true
   :is-logged true})

(defn- organization-governance-permissions
  [role]
  (when (#{"organization-owner" "organization-admin"} role)
    {:type :membership
     :is-owner false
     :is-admin false
     :can-edit true
     :can-read true
     :is-logged true}))

(defn- team-project-permissions
  [role]
  {:type :membership
   :is-owner false
   :is-admin false
   :can-edit (contains? (logos.roles/capabilities role) :content-edit)
   :can-read (contains? (logos.roles/capabilities role) :content-read)
   :is-logged true})

(defn- get-in-scope-team-ids
  [cfg profile-id team-ids]
  (->> team-ids
       (partition-all 100)
       (mapcat (fn [batch]
                 (try
                   (nitrate/call cfg :get-teams-organizations
                                 {::rpc/profile-id profile-id
                                  :team-ids (vec batch)})
                   (catch Exception cause
                     (l/warn :hint "unable to verify bulk Team Project scope"
                             :team-count (count batch)
                             :cause cause)
                     []))))
       (keep (fn [{:keys [id organization]}]
               (when (some? (:id organization))
                 [id (:id organization)])))
       (into {})))

(defn- get-active-organization-membership-ids
  [cfg profile-id organization-ids]
  (into #{}
        (keep (fn [organization-id]
                (try
                  (when (:is-member
                         (nitrate/call cfg :get-organization-membership
                                       {::rpc/profile-id profile-id
                                        :profile-id profile-id
                                        :organization-id organization-id}))
                    organization-id)
                  (catch Exception cause
                    (l/warn :hint "unable to verify bulk Project organization membership"
                            :organization-id organization-id
                            :cause cause)
                    nil))))
        organization-ids))

(defn get-organization-project-permissions-bulk
  "Return current read permissions for candidate Organization Project IDs.

  PostgreSQL reloads lifecycle, Organization state, direct grants, Team grants
  and local Team membership in bulk. Nitrate validates Team scope in batches
  of at most 100 Teams and Organization membership once per distinct candidate
  Organization. Direct grants take precedence, and Team role selection uses
  the same fixed resolver as the single-Project path. No result is cached.
  Callers must keep candidate rows internal and shape only returned IDs."
  [cfg profile-id project-ids]
  (let [project-ids (into [] (distinct) project-ids)]
    (if (or (empty? project-ids)
            (nil? profile-id)
            (not (contains? cf/flags :logos-organizations))
            (not (contains? cf/flags :logos-organization-projects)))
      {}
      (db/run! cfg (fn [{:keys [::db/conn] :as cfg}]
                     (let [id-array (db/create-array conn "uuid" project-ids)
                           projects (db/exec! conn [sql:organization-project-authorization-context
                                                    profile-id profile-id id-array])
                           direct (into {}
                                        (keep (fn [{:keys [id is-owner is-admin can-edit
                                                           organization-role]}]
                                                (when-let [permissions
                                                           (or (organization-governance-permissions
                                                                organization-role)
                                                               (when (some? is-owner)
                                                                 (direct-project-permissions
                                                                  {:is-owner is-owner
                                                                   :is-admin is-admin
                                                                   :can-edit can-edit})))]
                                                  [id permissions])))
                                        projects)
                           candidate-ids (into #{} (map :id) projects)
                           grants (if (and *enable-team-project-grants-for-tests*
                                           (contains? cf/flags :logos-project-team-grants)
                                           (seq candidate-ids))
                                    (db/exec! conn
                                              [sql:organization-project-team-grants-for-profile
                                               profile-id
                                               (db/create-array conn "uuid" candidate-ids)])
                                    [])
                           grants (remove #(contains? direct (:project-id %)) grants)
                           team-scopes (get-in-scope-team-ids
                                        cfg profile-id (into #{} (map :team-id) grants))
                           scoped-grants (filter (fn [{:keys [team-id organization-id]}]
                                                   (= organization-id (get team-scopes team-id)))
                                                 grants)
                           member-organization-ids
                           (get-active-organization-membership-ids
                            cfg profile-id (into #{} (map :organization-id) scoped-grants))
                           team-permissions
                           (reduce-kv
                            (fn [result project-id project-grants]
                              (let [organization-id (:organization-id (first project-grants))]
                                (if-not (contains? member-organization-ids organization-id)
                                  result
                                  (if-let [{:keys [role]}
                                           (logos.roles/resolve-role
                                            {:team-grants (map #(update % :role keyword)
                                                               project-grants)})]
                                    (assoc result project-id
                                           (team-project-permissions role))
                                    result))))
                            {}
                            (group-by :project-id scoped-grants))]
                       (merge direct team-permissions)))))))

(defn get-project-for-file
  [cfg file-id]
  (db/exec-one! cfg [sql:get-project-for-file file-id]))

(defn get-organization-project-permissions
  "Resolve content access for an active Logos Organization Project.

  Organization Owners and Admins receive content access from their active
  governance membership. Other profiles require a direct Project grant or an
  explicitly enabled Team grant."
  [cfg profile-id {:keys [id organization-id]}]
  (when (and profile-id organization-id
             (db/exec-one! cfg [sql:active-organization-project
                                id organization-id])
             (contains? cf/flags :logos-organizations)
             (contains? cf/flags :logos-organization-projects)
             (= "active" (:status (db/get cfg :logos-organization
                                          {:id organization-id}))))
    (if-let [governance-permissions
             (some-> (db/exec-one! cfg
                                   [sql:get-organization-governance-role
                                    organization-id profile-id])
                     :role
                     organization-governance-permissions)]
      governance-permissions
      (if-let [{:keys [is-owner is-admin can-edit]}
               (db/exec-one! cfg [sql:get-direct-project-role id profile-id])]
        {:type :membership
         :is-owner (boolean is-owner)
         :is-admin (boolean (or is-owner is-admin))
         :can-edit (boolean (or is-owner is-admin can-edit))
         :can-read true
         :is-logged true}
        (when (and *enable-team-project-grants-for-tests*
                   (contains? cf/flags :logos-project-team-grants))
          (when-let [{:keys [role]}
                     (resolve-organization-team-grant cfg profile-id id organization-id)]
            {:type :membership
             :is-owner false
             :is-admin false
             :can-edit (contains? (logos.roles/capabilities role) :content-edit)
             :can-read (contains? (logos.roles/capabilities role) :content-read)
             :is-logged true}))))))

(def ^:private sql:get-branch-for-working-file
  "SELECT id FROM logos_branch WHERE branch_file_id = ? AND NOT is_main")

(defn- branch-access-enabled?
  [cfg file-id]
  (or (nil? (db/exec-one! cfg [sql:get-branch-for-working-file file-id]))
      (contains? cf/flags :logos-branches)))

(def ^:private sql:get-organization-projects-for-team
  "SELECT p.id, p.organization_id
     FROM project AS p
     JOIN logos_organization AS o ON o.id = p.organization_id
    WHERE p.team_id = ?
      AND o.status = 'active'")

(defn has-team-asset-read-permissions?
  "Team fonts have no Project provenance. When a Team contains scoped
  Projects, expose its shared font assets through a Team-only route only to
  a profile with a current grant to at least one of those Projects. Team
  membership alone is not enough. Teams without scoped Projects keep the
  native Team behavior."
  [cfg profile-id team-id]
  (let [projects (db/exec! cfg [sql:get-organization-projects-for-team team-id])]
    (or (empty? projects)
        (some #(get-organization-project-permissions cfg profile-id %) projects))))

(defn check-team-asset-read-permissions!
  [cfg profile-id team-id]
  (when-not (has-team-asset-read-permissions? cfg profile-id team-id)
    (ex/raise :type :not-found
              :code :object-not-found
              :hint "not found")))

(defn get-file-content-permissions
  "Use native edit grants for standalone files. Logos organization content
  instead requires an explicit project grant."
  [cfg profile-id file-id]
  (when (branch-access-enabled? cfg file-id)
    (let [project (get-project-for-file cfg file-id)]
      (if (:organization-id project)
        (get-organization-project-permissions cfg profile-id project)
        (bfc/get-file-permissions cfg profile-id file-id)))))

(defn get-main-merge-permissions
  "Return edit permissions that are valid for an approved Main merge.

  Organization Projects require a direct Project grant. Team-derived content
  access is intentionally insufficient until a separate Merge capability and
  delegation policy are approved. Standalone Projects keep native behavior."
  [cfg profile-id file-id]
  (when-let [project (get-project-for-file cfg file-id)]
    (if (:organization-id project)
      (let [perms  (get-organization-project-permissions cfg profile-id project)
            direct (db/exec-one! cfg [sql:get-direct-project-role
                                      (:id project) profile-id])]
        (when (and direct
                   (or (:is-owner direct)
                       (:is-admin direct)
                       (:can-edit direct))
                   (:can-edit perms))
          perms))
      (get-file-content-permissions cfg profile-id file-id))))

(defn get-file-read-permissions
  ([cfg profile-id file-id]
   (when (branch-access-enabled? cfg file-id)
     (let [project (get-project-for-file cfg file-id)]
       (if (:organization-id project)
         (get-organization-project-permissions cfg profile-id project)
         (or (bfc/get-file-permissions cfg profile-id file-id)
             (get-organization-owner-permissions cfg profile-id :file-id file-id))))))

  ([cfg profile-id file-id share-id]
   (when (branch-access-enabled? cfg file-id)
     (let [project (get-project-for-file cfg file-id)]
       (if (:organization-id project)
         (get-organization-project-permissions cfg profile-id project)
         (or (bfc/get-file-permissions cfg profile-id file-id share-id)
             (get-organization-owner-permissions cfg profile-id :file-id file-id)))))))
