;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.commands.logos-organizations
  "Logos Organization vertical slice (P0-010B1).

   Creates and lists the new `logos_organization` domain. This is separate
   from the Nitrate/Enterprise organization integration and does not touch
   Team/Project authorization. Both commands are denied while the
   `:logos-organizations` server flag is disabled."
  (:require
   [app.common.data :as d]
   [app.common.exceptions :as ex]
   [app.common.logging :as l]
   [app.common.schema :as sm]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.loggers.audit :as-alias audit]
   [app.loggers.webhooks :as webhooks]
   [app.rpc :as-alias rpc]
   [app.rpc.doc :as-alias doc]
   [app.rpc.helpers :as rph]
   [app.util.services :as sv]
   [clojure.string :as str]))

(declare create-organization!)

(def ^:private static-role-owner
  "The only role the server assigns at creation. Clients can never send a
   role, an owner, or permission bits: the create schema is closed and the
   handler derives everything from the authenticated session."
  "organization-owner")

(def ^:private max-name-length 160)
(def ^:private max-description-length 2000)

(defn- assert-feature-enabled
  "Fail closed: the backend denies the new Organization operations while the
   feature is off, independently of any UI state."
  []
  (when-not (contains? cf/flags :logos-organizations)
    (ex/raise :type :validation
              :code :feature-disabled
              :hint "logos organizations feature is disabled")))

(defn- assert-valid-name!
  "Validate the name *after* normalization, so a whitespace-only value can
   never reach the database NOT NULL / check-constraint boundary. The raw
   parameter schema bounds the input size; this gate owns the domain rules."
  [name]
  (cond
    (or (not (string? name)) (str/blank? name))
    (ex/raise :type :validation
              :code :invalid-name
              :hint "organization name must not be blank")

    (> (count name) max-name-length)
    (ex/raise :type :validation
              :code :invalid-name
              :hint "organization name is too long")))

(defn- find-sql-exception
  "Walks the cause chain and returns the first java.sql.SQLException, if any.
   `db/tx-run!` may rethrow a wrapped cause, so read the chain, not just the
   top-level exception."
  [cause]
  (loop [current cause]
    (cond
      (nil? current)                nil
      (db/sql-exception? current)   current
      :else                         (recur (ex-cause current)))))

(defn- translate-db-error!
  "Turns an integrity-constraint failure into a controlled validation error so
   a client never receives a raw 500 for an input problem. Non-constraint
   failures are rethrown unchanged."
  [cause]
  (let [sql (find-sql-exception cause)
        state (some-> ^java.sql.SQLException sql .getSQLState)]
    (cond
      (and state (str/starts-with? state "23"))
      (ex/raise :type :validation
                :code :organization-constraint-violation
                :hint "organization could not be created; a database constraint rejected it"
                :cause cause)

      :else (throw cause))))

;; --- Schemas

(def ^:private schema:create-organization
  [:map {:title "create-logos-organization" :closed true}
   ;; The name is bounded here, but blank/invalid normalized values are judged
   ;; in the handler so the error is a controlled domain error. The description
   ;; accepts blank input and is normalized to NULL, matching "nullable".
   [:name [:string {:max max-name-length}]]
   [:description {:optional true} [:maybe [:string {:max max-description-length}]]]])

(def ^:private schema:get-organizations
  [:map {:title "get-logos-organizations" :closed true}])

(def ^:private schema:organization-with-membership
  "Organization summary plus the caller's membership, as returned by both
   commands. The membership fields describe the authenticated profile only."
  [:map {:title "LogosOrganizationWithMembership"}
   [:id ::sm/uuid]
   [:name ::sm/text]
   [:description [:maybe :string]]
   [:logo-id [:maybe ::sm/uuid]]
   [:created-by [:maybe ::sm/uuid]]
   [:status ::sm/text]
   [:created-at ct/schema:inst]
   [:modified-at ct/schema:inst]
   [:membership-role ::sm/text]
   [:membership-status ::sm/text]])

(def ^:private schema:get-organizations-result
  [:vector schema:organization-with-membership])

(def ^:private schema:create-organization-result
  schema:organization-with-membership)

;; --- SQL

(def ^:private sql:create-organization
  "INSERT INTO logos_organization (id, name, description, created_by, status,
                                   created_at, modified_at)
   VALUES (?, ?, ?, ?, 'active', ?, ?)
   RETURNING id, name, description, logo_id, created_by, status,
             created_at, modified_at")

(def ^:private sql:create-owner-membership
  "INSERT INTO logos_organization_member (id, organization_id, profile_id,
                                          role, membership_status,
                                          created_at, modified_at)
   VALUES (?, ?, ?, ?, 'active', ?, ?)
   RETURNING id, organization_id, profile_id, role, membership_status,
             created_at, modified_at")

(def ^:private sql:get-organizations
  "SELECT o.id, o.name, o.description, o.logo_id, o.created_by, o.status,
          o.created_at, o.modified_at,
          m.role AS membership_role,
          m.membership_status AS membership_status
     FROM logos_organization AS o
     JOIN logos_organization_member AS m ON (m.organization_id = o.id)
    WHERE m.profile_id = ?
      AND m.membership_status = 'active'
      AND o.status = 'active'
    ORDER BY o.created_at DESC, o.id")

;; --- Helpers

(defn- organization-row->result
  "Shapes a joined organization/membership row into the public summary. Only
   fields the domain contract exposes are returned; nothing about other
   members or other organizations leaks through. Keys are always present (the
   optional-column builder drops nil columns, so read them with `get`)."
  [row]
  {:id                (:id row)
   :name              (:name row)
   :description       (:description row)
   :logo-id           (:logo-id row)
   :created-by        (:created-by row)
   :status            (or (:status row) "active")
   :created-at        (:created-at row)
   :modified-at       (:modified-at row)
   :membership-role   (:membership-role row)
   :membership-status (or (:membership-status row) "active")})

(defn- create-organization!
  "Inserts the organization and its creator's active owner membership in one
   transaction. Any failure rolls the whole operation back, so an ownerless
   organization can never be committed."
  [{:keys [::db/conn] :as cfg} {:keys [profile-id name description]}]
  (assert (db/connection-map? cfg) "expected cfg with valid connection")
  (let [now    (ct/now)
        org-id (uuid/next)
        org    (db/exec-one! conn [sql:create-organization
                                   org-id name description profile-id now now])
        _      (db/exec-one! conn [sql:create-owner-membership
                                   (uuid/next) org-id profile-id
                                   static-role-owner now now])]
    (organization-row->result
     (assoc org
            :membership-role static-role-owner
            :membership-status "active"))))

;; --- Command: Create Logos Organization

(sv/defmethod ::create-logos-organization
  {::doc/added "2.19"
   ::doc/changes [["2.19" "New command; rejected while :logos-organizations is off"]]
   ::sm/params schema:create-organization
   ::sm/result schema:create-organization-result}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (assert-feature-enabled)
  (let [name        (d/normalize-string (:name params))
        description (some-> (:description params) d/normalize-string not-empty)
        _           (assert-valid-name! name)
        result      (try
                      (db/tx-run! cfg create-organization!
                                  {:profile-id profile-id
                                   :name name
                                   :description description})
                      (catch Exception cause
                        (translate-db-error! cause)))]
    (l/debug :hint "logos organization created"
             :profile-id profile-id
             :organization-id (:id result))
    result))

;; --- Command: Get Logos Organizations

(sv/defmethod ::get-logos-organizations
  {::doc/added "2.19"
   ::sm/params schema:get-organizations
   ::sm/result schema:get-organizations-result}
  [cfg {:keys [::rpc/profile-id]}]
  (assert-feature-enabled)
  (db/run! cfg (fn [{:keys [::db/conn]}]
                 (->> (db/exec! conn [sql:get-organizations profile-id])
                      (mapv organization-row->result)))))

;; --- Organization membership
;;
;; The membership directory is the Organization's own roster. It is separate
;; from Project content grants: adding a profile here never grants access to
;; any Project or File, and a Project grant never creates a membership. Only
;; an active Organization owner or admin may change the roster, and the last
;; active owner can never be demoted or removed.

(def ^:private organization-roles
  #{"organization-owner" "organization-admin" "organization-member"})

(def ^:private owner-delegable-roles organization-roles)
(def ^:private admin-delegable-roles #{"organization-member"})

(def ^:private schema:organization-role
  [:enum "organization-owner" "organization-admin" "organization-member"])

(def ^:private schema:get-members
  [:map {:title "get-logos-organization-members" :closed true}
   [:organization-id ::sm/uuid]])

(def ^:private schema:create-member
  [:map {:title "create-logos-organization-member" :closed true}
   [:organization-id ::sm/uuid]
   [:email [:string {:max 254 :min 3}]]
   [:role schema:organization-role]])

(def ^:private schema:update-member-role
  [:map {:title "update-logos-organization-member-role" :closed true}
   [:organization-id ::sm/uuid]
   [:profile-id ::sm/uuid]
   [:role schema:organization-role]])

(def ^:private schema:delete-member
  [:map {:title "delete-logos-organization-member" :closed true}
   [:organization-id ::sm/uuid]
   [:profile-id ::sm/uuid]])

(def ^:private schema:organization-member
  [:map {:title "LogosOrganizationMember"}
   [:profile-id ::sm/uuid]
   [:fullname [:maybe ::sm/text]]
   [:email [:maybe ::sm/text]]
   [:role ::sm/text]
   [:status ::sm/text]])

(def ^:private schema:get-members-result
  [:vector schema:organization-member])

(def ^:private sql:lock-active-organization
  "SELECT id FROM logos_organization
    WHERE id = ? AND status = 'active'
    FOR UPDATE")

(def ^:private sql:active-organization
  "SELECT id FROM logos_organization
    WHERE id = ? AND status = 'active'")

(def ^:private sql:caller-membership
  "SELECT role, membership_status FROM logos_organization_member
    WHERE organization_id = ? AND profile_id = ?")

(def ^:private sql:lock-target-membership
  "SELECT profile_id, role, membership_status FROM logos_organization_member
    WHERE organization_id = ? AND profile_id = ?
    FOR UPDATE")

(def ^:private sql:organization-members
  "SELECT m.profile_id, m.role, m.membership_status, pr.fullname, pr.email
     FROM logos_organization_member AS m
     JOIN profile AS pr ON (pr.id = m.profile_id)
    WHERE m.organization_id = ?
    ORDER BY m.created_at, m.profile_id")

(def ^:private sql:count-other-active-owners
  "SELECT count(*) AS n FROM logos_organization_member
    WHERE organization_id = ?
      AND profile_id <> ?
      AND role = 'organization-owner'
      AND membership_status = 'active'")

(def ^:private sql:active-profile-by-email
  "SELECT id, fullname, email FROM profile
    WHERE lower(email) = lower(?)
      AND deleted_at IS NULL")

(def ^:private sql:insert-membership
  "INSERT INTO logos_organization_member
     (id, organization_id, profile_id, role, membership_status,
      created_at, modified_at)
   VALUES (?, ?, ?, ?, 'active', ?, ?)
   ON CONFLICT (organization_id, profile_id)
   DO UPDATE SET role              = excluded.role,
                 membership_status = 'active',
                 modified_at       = clock_timestamp()
   RETURNING profile_id, role, membership_status")

(def ^:private sql:update-membership-role
  "UPDATE logos_organization_member
      SET role = ?, modified_at = clock_timestamp()
    WHERE organization_id = ?
      AND profile_id = ?
      AND membership_status = 'active'
    RETURNING profile_id, role, membership_status")

(def ^:private sql:demote-active-owners
  "UPDATE logos_organization_member
      SET role = 'organization-admin', modified_at = clock_timestamp()
    WHERE organization_id = ?
      AND profile_id <> ?
      AND role = 'organization-owner'
      AND membership_status = 'active'
    RETURNING profile_id")

(def ^:private sql:remove-membership
  "UPDATE logos_organization_member
      SET membership_status = 'removed', modified_at = clock_timestamp()
    WHERE organization_id = ?
      AND profile_id = ?
      AND membership_status = 'active'
    RETURNING profile_id, role, membership_status")

(defn- member-row->result
  [row]
  {:profile-id (:profile-id row)
   :fullname   (:fullname row)
   :email      (:email row)
   :role       (:role row)
   :status     (or (:membership-status row) "active")})

(defn- lock-active-organization!
  "Lock the Organization row and fail closed when it is missing or not
  active. A disabled or archived Organization denies every membership
  operation, including reads."
  [conn organization-id]
  (or (db/exec-one! conn [sql:lock-active-organization organization-id])
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found")))

(defn- assert-active-organization!
  [conn organization-id]
  (or (db/exec-one! conn [sql:active-organization organization-id])
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found")))

(defn- check-directory-read!
  "Any active member may read the roster. Everyone else gets the same
  not-found result as a missing Organization."
  [conn organization-id profile-id]
  (assert-active-organization! conn organization-id)
  (let [membership (db/exec-one! conn [sql:caller-membership
                                       organization-id profile-id])]
    (when-not (and membership
                   (= "active" (:membership-status membership)))
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found"))
    membership))

(defn- check-member-management!
  "Only an active Organization owner or admin may change the roster."
  [conn organization-id profile-id]
  (lock-active-organization! conn organization-id)
  (let [membership (db/exec-one! conn [sql:caller-membership
                                       organization-id profile-id])]
    (when-not (and membership
                   (= "active" (:membership-status membership)))
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found"))
    (when-not (contains? #{"organization-owner" "organization-admin"}
                         (:role membership))
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found"))
    membership))

(defn- check-role-authority!
  "An owner may assign any Organization role. An admin may assign only the
  plain member role, so an admin cannot create another admin or owner."
  [actor role]
  (let [allowed (if (= "organization-owner" (:role actor))
                  owner-delegable-roles
                  admin-delegable-roles)]
    (when-not (contains? allowed role)
      (ex/raise :type :validation
                :code :insufficient-permissions
                :hint "role is above the caller's delegation authority"))))

(defn- check-target-authority!
  "An admin cannot change or remove an owner or another admin."
  [actor target]
  (when (and (not= "organization-owner" (:role actor))
             (contains? #{"organization-owner" "organization-admin"}
                        (:role target)))
    (ex/raise :type :validation
              :code :insufficient-permissions
              :hint "member is above the caller's delegation authority")))

(defn- check-last-owner!
  "Refuse to remove the only remaining active owner. The count runs inside
  the transaction that holds the Organization and membership locks."
  [conn organization-id profile-id]
  (let [{:keys [n]} (db/exec-one! conn [sql:count-other-active-owners
                                        organization-id profile-id])]
    (when (zero? n)
      (ex/raise :type :validation
                :code :last-owner
                :hint "the organization must keep at least one active owner"))))

(defn- resolve-member-profile!
  "Resolve an active registered profile by email. Unknown, deleted and system
  profiles are rejected with a controlled validation error."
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

(defn- translate-owner-conflict!
  "The partial unique index allows one active owner per Organization. A
  second owner is a controlled validation error, never a raw 500."
  [cause]
  (let [sql (find-sql-exception cause)
        state (some-> ^java.sql.SQLException sql .getSQLState)]
    (if (and state (str/starts-with? state "23"))
      (ex/raise :type :validation
                :code :organization-owner-exists
                :hint "the organization already has an active owner"
                :cause cause)
      (throw cause))))

;; --- Command: Get Logos Organization Members

(sv/defmethod ::get-logos-organization-members
  "List the roster of an active Organization. Any active member may read it;
  everyone else gets not-found. Membership never implies Project access."
  {::doc/added "2.19"
   ::sm/params schema:get-members
   ::sm/result schema:get-members-result}
  [cfg {:keys [::rpc/profile-id organization-id]}]
  (assert-feature-enabled)
  (db/run! cfg (fn [{:keys [::db/conn]}]
                 (check-directory-read! conn organization-id profile-id)
                 (->> (db/exec! conn [sql:organization-members organization-id])
                      (mapv member-row->result)))))

;; --- Command: Create Logos Organization Member

(defn- create-member
  [{:keys [::db/conn]} {:keys [profile-id organization-id email role]}]
  (let [actor   (check-member-management! conn organization-id profile-id)
        target  (resolve-member-profile! conn email)
        current (db/exec-one! conn [sql:lock-target-membership
                                    organization-id (:id target)])]
    (when (some? current)
      (check-target-authority! actor current))
    (if (and current (= "active" (:membership-status current)))
      ;; Adding an active member again is an idempotent no-op: the existing
      ;; role is returned unchanged, so a repeated add cannot escalate.
      (assoc (member-row->result current)
             :fullname (:fullname target)
             :email    (:email target))
      (do
        (check-role-authority! actor role)
        (let [now (ct/now)
              row (try
                    (db/exec-one! conn [sql:insert-membership
                                        (uuid/next) organization-id
                                        (:id target) role now now])
                    (catch Exception cause
                      (translate-owner-conflict! cause)))]
          (assoc (member-row->result row)
                 :fullname (:fullname target)
                 :email    (:email target)))))))

(sv/defmethod ::create-logos-organization-member
  "Add an existing registered profile to an active Organization by email, or
  reactivate a removed membership. Only an active Organization owner or admin
  may call it, and an admin may add plain members only. Adding a member never
  grants Project or File access and never creates Team membership."
  {::doc/added "2.19"
   ::webhooks/event? true
   ::sm/params schema:create-member
   ::sm/result schema:organization-member}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (assert-feature-enabled)
  (let [result (db/tx-run! cfg create-member (assoc params :profile-id profile-id))]
    (rph/with-meta result
      {::audit/props {:organization-id (:organization-id params)
                      :profile-id      (:profile-id result)
                      :role            (:role result)}})))

;; --- Command: Update Logos Organization Member Role

(defn- update-member-role
  [{:keys [::db/conn]}
   {:keys [profile-id organization-id target-id role]}]
  (let [actor  (check-member-management! conn organization-id profile-id)
        target (db/exec-one! conn [sql:lock-target-membership
                                   organization-id target-id])]
    (when-not (and target (= "active" (:membership-status target)))
      (ex/raise :type :not-found
                :code :member-not-found
                :hint "member not found"))
    (check-target-authority! actor target)
    (check-role-authority! actor role)
    (when (and (= "organization-owner" (:role target))
               (not= "organization-owner" role))
      (check-last-owner! conn organization-id target-id))
    ;; The partial unique index allows one active owner. Promoting a new
    ;; owner therefore transfers ownership: the previous owner is demoted in
    ;; the same transaction, so the Organization never has two owners and
    ;; never has zero. This mirrors `update-team-member-role`.
    (let [prev-owner-id (when (and (= "organization-owner" role)
                                   (not= "organization-owner" (:role target)))
                          (some-> (db/exec-one! conn [sql:demote-active-owners
                                                      organization-id target-id])
                                  :profile-id))
          row           (try
                          (db/exec-one! conn [sql:update-membership-role
                                              role organization-id target-id])
                          (catch Exception cause
                            (translate-owner-conflict! cause)))]
      {:result        (member-row->result row)
       :prev-owner-id prev-owner-id})))

(sv/defmethod ::update-logos-organization-member-role
  "Change the role of an active Organization member. Only an active owner or
  admin may call it. An admin may only manage plain members, and the last
  active owner cannot be demoted."
  {::doc/added "2.19"
   ::webhooks/event? true
   ::sm/params schema:update-member-role
   ::sm/result schema:organization-member}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (assert-feature-enabled)
  (let [{:keys [result prev-owner-id]}
        (db/tx-run! cfg update-member-role
                    (assoc params
                           :profile-id profile-id
                           :target-id (:profile-id params)))]
    (rph/with-meta result
      {::audit/props (cond-> {:organization-id (:organization-id params)
                              :profile-id      (:profile-id result)
                              :role            (:role result)}
                       (some? prev-owner-id)
                       (assoc :prev-owner-id prev-owner-id))})))

;; --- Command: Delete Logos Organization Member

(defn- delete-member
  [{:keys [::db/conn]} {:keys [profile-id organization-id target-id]}]
  (let [actor  (check-member-management! conn organization-id profile-id)
        target (db/exec-one! conn [sql:lock-target-membership
                                   organization-id target-id])]
    (when-not (some? target)
      (ex/raise :type :not-found
                :code :member-not-found
                :hint "member not found"))
    ;; A repeated removal is a successful no-op.
    (if (= "removed" (:membership-status target))
      (member-row->result target)
      (do
        (when (= target-id profile-id)
          (ex/raise :type :validation
                    :code :cant-remove-yourself
                    :hint "you cannot remove your own membership"))
        (check-target-authority! actor target)
        (when (= "organization-owner" (:role target))
          (check-last-owner! conn organization-id target-id))
        (member-row->result
         (db/exec-one! conn [sql:remove-membership organization-id target-id]))))))

(sv/defmethod ::delete-logos-organization-member
  "Remove an Organization membership by marking it removed. Only an active
  owner or admin may call it. An admin cannot remove an owner or another
  admin, a member cannot remove itself, and the last active owner cannot be
  removed. A repeated removal succeeds without writing."
  {::doc/added "2.19"
   ::webhooks/event? true
   ::sm/params schema:delete-member
   ::sm/result schema:organization-member}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (assert-feature-enabled)
  (let [result (db/tx-run! cfg delete-member
                           (assoc params
                                  :profile-id profile-id
                                  :target-id (:profile-id params)))]
    (rph/with-meta result
      {::audit/props {:organization-id (:organization-id params)
                      :profile-id      (:profile-id result)}})))
