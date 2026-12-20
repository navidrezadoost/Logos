;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.commands.files
  (:require
   [app.binfile.common :as bfc]
   [app.common.data :as d]
   [app.common.data.macros :as dm]
   [app.common.exceptions :as ex]
   [app.common.features :as cfeat]
   [app.common.files.helpers :as cfh]
   [app.common.files.migrations :as fmg]
   [app.common.files.stats :as cfs]
   [app.common.files.tokens :as cfo]
   [app.common.logging :as l]
   [app.common.schema :as sm]
   [app.common.schema.desc-js-like :as-alias smdj]
   [app.common.time :as ct]
   [app.common.transit :as t]
   [app.common.types.components-list :as ctkl]
   [app.common.types.file :as ctf]
   [app.common.types.tokens-lib :as ctob]
   [app.common.uri :as uri]
   [app.config :as cf]
   [app.db :as db]
   [app.db.sql :as-alias sql]
   [app.features.fdata :as feat.fdata]
   [app.features.logical-deletion :as ldel]
   [app.features.logos-main-protection :as main-prot]
   [app.http.sse :as sse]
   [app.loggers.audit :as-alias audit]
   [app.loggers.webhooks :as-alias webhooks]
   [app.msgbus :as mbus]
   [app.redis :as rds]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.projects :as projects]
   [app.rpc.commands.teams :as teams]
   [app.rpc.cond :as-alias cond]
   [app.rpc.doc :as-alias doc]
   [app.rpc.helpers :as rph]
   [app.rpc.permissions :as perms]
   [app.util.blob :as blob]
   [app.util.events :as events]
   [app.util.pointer-map :as pmap]
   [app.util.services :as sv]
   [app.worker :as wrk]
   [cuerdas.core :as str]))

;; --- FEATURES

(defn resolve-public-uri
  [media-id]
  (when media-id
    (str (cf/get :public-uri) "/assets/by-id/" media-id)))

;; --- HELPERS

(def long-cache-duration
  (ct/duration {:days 7}))

(defn decode-row
  [{:keys [features] :as row}]
  (when row
    (cond-> row
      (db/pgarray? features) (assoc :features (db/decode-pgarray features #{})))))

(defn check-version!
  [file]
  (let [version (:version file)]
    (when (> version fmg/version)
      (ex/raise :type :restriction
                :code :file-version-not-supported
                :hint "file version is greated that the maximum"
                :file-version version
                :max-version fmg/version))
    file))


;; --- FILE DATA

;; --- FILE PERMISSIONS

(def has-edit-permissions?
  (perms/make-edition-predicate-fn perms/get-file-content-permissions))

(def has-main-merge-permissions?
  (perms/make-edition-predicate-fn perms/get-main-merge-permissions))

(def has-read-permissions?
  (perms/make-read-predicate-fn perms/get-file-read-permissions))

(def has-comment-permissions?
  (perms/make-comment-predicate-fn perms/get-file-read-permissions))

(def check-edition-permissions!
  (perms/make-check-fn has-edit-permissions?))

(def check-main-merge-permissions!
  (perms/make-check-fn has-main-merge-permissions?))

(def check-read-permissions!
  (perms/make-check-fn has-read-permissions?))

;; --- FILE EDIT AUTHORIZATION LEASE
;;
;; P0-018B1-CF7-F2. A mutation RPC reads the File, decides edit authority
;; through `check-edition-permissions!`, and only then writes. Nothing ties
;; that decision to the write, so a Team role demotion or a Project grant
;; revocation that commits in between leaves the write authorized by
;; authority that no longer exists. `check-file-edit-under-lock!` closes that
;; window for every File mutation:
;;
;; 1. It takes a transaction-scoped `FOR NO KEY UPDATE` lock on the Project
;;    row the File lives in.
;; 2. It re-runs the permission check while the lock is held.
;;
;; The lock is taken before the check, and the check runs after the lock is
;; granted, so a revocation that committed before the lock is seen, and one
;; that tries to commit after waits for this transaction to finish.
;;
;; The Project lease is `FOR NO KEY UPDATE` (P0-018B1-CF7-F3-A2). An earlier
;; F3 candidate used `FOR KEY SHARE`; that is wrong and was caught by the A2
;; qualification. PostgreSQL's row-lock compatibility (verified empirically,
;; see the F3-A2 appendix) is: `FOR KEY SHARE` does NOT conflict with
;; `FOR NO KEY UPDATE`. So a `FOR KEY SHARE` lease let the Team-role demotion
;; writer (`FOR NO KEY UPDATE`) commit straight through an in-flight edit's
;; authorization window: the edit rechecked before the demotion committed and
;; then persisted under revoked authority. `FOR NO KEY UPDATE` conflicts with
;; the Team writer (NO KEY UPDATE vs NO KEY UPDATE), so the demotion now
;; waits for the edit to finish.
;;
;; Which writers this blocks, and why `FOR NO KEY UPDATE` is the right mode:
;;
;; - Team role and membership writers (`update-team-member-role`,
;;   `leave-team`, `delete-team-member`) take `FOR NO KEY UPDATE` on every
;;   live Project of the Team (`teams.clj sql:lock-team-project-rows-for-cleanup`).
;;   `FOR NO KEY UPDATE` vs `FOR NO KEY UPDATE` conflicts, so the demotion
;;   waits for this edit. (`FOR KEY SHARE` did not, which is the A2 defect.)
;; - The Organization Project grant writers take `FOR UPDATE OF p` on the
;;   Project row; `FOR NO KEY UPDATE` conflicts with `FOR UPDATE`.
;; - Merge and Publish hold the same Project rows `FOR SHARE`. `FOR SHARE`
;;   conflicts with `FOR NO KEY UPDATE`, so an edit and a Merge/Publish
;;   recheck serialize on the Project row. That is the intended CF7 behavior:
;;   a merge recheck never races a content edit's authorization. They share
;;   the File advisory lock first (both take File -> Project), so the shared
;;   advisory lock already serializes the two on the same File; the Project
;;   conflict only removes an interleave, it does not create one.
;; - The `move-files` foreign-key check on `file.project_id` takes `FOR KEY
;;   SHARE` on the destination Project. `FOR KEY SHARE` does NOT conflict with
;;   `FOR NO KEY UPDATE`, so an edit's lease lets the move's FK check through:
;;   the edit and the move never wait on each other through the Project row.
;;   This is the mode that removes the original `update-file`/`move-files`
;;   cycle while restoring Team-demotion protection.
;;
;; Lock order. Every protected path takes the File row before the Project row,
;; so the File -> Project order never inverts against `move-files` (File row,
;; then Project `FOR SHARE`), `merge-logos-branch`, or `update-file`:
;;
;; - `rename-file` and `delete-file` take no File advisory lock; they take the
;;   File row `FOR NO KEY UPDATE`, then the Project `FOR NO KEY UPDATE`, then
;;   re-check.
;; - `update-file` and `create-logos-branch` take the File advisory lock
;;   (`db/xact-lock!`) first, then the File row and Project `FOR NO KEY
;;   UPDATE` (the lease), then re-check.
;; - `create-file` already takes the Team row `FOR UPDATE` (for its
;;   feature-flag read-modify-write) before the Project lock, so its order is
;;   Team -> Project. It takes no File advisory lock.
;;
;; The File row is locked `FOR NO KEY UPDATE` before the Project row
;; (P0-018B1-CF7-F3-A3). An earlier A2 candidate took only the Project row, in
;; the order Project -> File-write. `move-files` takes the File row
;; `FOR NO KEY UPDATE` first and the Project `FOR SHARE` second, so the edit
;; (Project `FOR NO KEY UPDATE`, then the File write) and the move (File, then
;; Project `FOR SHARE`) inverted: the edit held the Project `FOR NO KEY UPDATE`
;; the move's `FOR SHARE` needed, and waited on the File the move held. That
;; is a `40P01` deadlock. Taking the File row first, in the same order as
;; `move-files`, removes the inversion: both paths now block on the File
;; before either asks for the Project, so neither can hold one and wait for
;; the other. This was reproduced against PostgreSQL (the OLD order deadlocks
;; in the A3 lock-order discriminator; the NEW order does not).
;;
;; `create-file` must keep Team `FOR UPDATE` *before* Project
;; `FOR NO KEY UPDATE`. The Team writers hold Team `FOR NO KEY UPDATE` and
;; then write every Project row, so the reverse order (Project
;; `FOR NO KEY UPDATE` then Team `FOR UPDATE`) forms a cycle and PostgreSQL
;; raises `40P01` (deadlock detected). This was reproduced against PostgreSQL before the
;; code was written. Taking the two locks in the same order as the writer
;; never forms a cycle.
;;
;; The Project lease is `FOR NO KEY UPDATE`, not `FOR SHARE` and not
;; `FOR KEY SHARE` (P0-018B1-CF7-F3 / F3-A2). Two wrong modes were ruled out
;; against the `move-files` foreign-key check:
;;
;; - `FOR SHARE` conflicts with the `FOR KEY SHARE` the FK check needs, so a
;;   move that held the File row waited on it and closed the original cycle:
;;
;;     update-file : UPDATE file SET revn          waits for move-files' File row
;;     move-files  : UPDATE file SET project_id    waits for update-file's
;;                                                    Project `FOR SHARE`
;;                                                  (as the FK check's
;;                                                    `FOR KEY SHARE`)
;;
;; - `FOR KEY SHARE` removes that cycle but does not conflict with the Team
;;   role writer's `FOR NO KEY UPDATE`, so it reopens the authorization window
;;   (the A2 defect described above).
;;
;; `FOR NO KEY UPDATE` satisfies both at once: it does NOT conflict with the
;; FK check's `FOR KEY SHARE`, so an edit never parks a Project lock the move
;; needs before it writes the File row; and it DOES conflict with the Team
;; writers' `FOR NO KEY UPDATE` and the grant writers' `FOR UPDATE`, so a
;; demotion or revocation that commits before the lock is seen and one that
;; tries to commit after waits.
;;
;; `persist-file!` must then not write the Project row. `UPDATE project SET
;; modified-at = ? WHERE id = ?` takes `FOR NO KEY UPDATE`. Under a
;; `FOR NO KEY UPDATE` lease that write would no longer conflict (same mode),
;; but it is still removed: it is not needed, because nothing reads
;; `project.modified_at` to sort or filter Files (every listing sorts by
;; `file.modified_at`), and `move-files` already sets it when a File arrives.

(def ^:private sql:lock-file-row-for-edit
  "Lock the File row itself, `FOR NO KEY UPDATE`, before the Project lease.
   This is the ordering fix from P0-018B1-CF7-F3-A3: `move-files` takes the
   File row `FOR NO KEY UPDATE` first and the Project `FOR SHARE` second, so
   the edit path must also take the File row before the Project, or the two
   invert and deadlock (edit holds Project `FOR NO KEY UPDATE` and waits on
   the File the move holds; move holds the File and waits on the Project
   `FOR SHARE` the edit holds). Returns the File id, or `nil` when it is gone."
  "SELECT f.id
     FROM file AS f
    WHERE f.id = ?
    FOR NO KEY UPDATE OF f")

(def ^:private sql:lock-file-project-for-edit
  "Then take the Project lease, `FOR NO KEY UPDATE OF p`, joined from the File
   row already locked by `sql:lock-file-row-for-edit`. Returns the Project id."
  "SELECT p.id
     FROM file AS f
     JOIN project AS p ON (p.id = f.project_id)
    WHERE f.id = ?
    FOR NO KEY UPDATE OF p")

(defn lock-file-project-for-edit!
  "Take the File row `FOR NO KEY UPDATE` and then the Project row
   `FOR NO KEY UPDATE` for the File, in that order, so the order matches
   `move-files` (File row, then Project). Returns the locked Project row, or
   `nil` when the File does not exist. Call this before the permission check,
   not after."
  [conn file-id]
  (when (db/exec-one! conn [sql:lock-file-row-for-edit file-id])
    (db/exec-one! conn [sql:lock-file-project-for-edit file-id])))

(defn check-file-edit-under-lock!
  "Authorize an edit of `file-id` while holding the File row and Project row
   locks taken by `lock-file-project-for-edit!` (File row `FOR NO KEY UPDATE`,
   then Project `FOR NO KEY UPDATE`; the File-first order matches
   `move-files`, so the two never deadlock). Re-reads the File's current
   Project under the lock so a File moved while this transaction waited cannot
   be authorized against a stale Project, then re-runs the native permission
   check. Raises not-found when the File or its Project is gone, and an
   authorization error when the caller has no edit authority under the fresh
   read. Callers that also take a File advisory lock must take it before this
   call (order advisory -> File -> Project)."
  [cfg profile-id file-id]
  (let [project (lock-file-project-for-edit! cfg file-id)]
    (when-not project
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "file not found"
                :file-id file-id))
    (check-edition-permissions! cfg profile-id file-id)
    project))

;; A user has comment permissions if:
;; - For :membership type: they have read permissions OR explicit comment permissions
;; - For :share-link type: they must have explicit comment permissions (who-comment=all)
;;   This prevents share-link holders with who-comment=team from bypassing the restriction

(defn check-comment-permissions!
  [cfg profile-id file-id share-id]
  (let [perms    (perms/get-file-read-permissions cfg profile-id file-id share-id)
        allowed? (if (= :share-link (:type perms))
                   (has-comment-permissions? perms)
                   (or (has-read-permissions? perms)
                       (has-comment-permissions? perms)))]
    (when-not allowed?
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "not found"))
    perms))

(def ^:private sql:team-projects-for-discovery
  "SELECT p.id, p.organization_id
     FROM project AS p
    WHERE p.team_id = ?
      AND (p.deleted_at IS NULL OR (? AND p.deleted_at > ?))")

(defn- get-team-discoverable-project-ids
  [cfg profile-id team-id include-deleted?]
  (let [projects (db/exec! cfg [sql:team-projects-for-discovery
                                team-id include-deleted? (ct/now)])
        organization-project-ids
        (into [] (comp (filter :organization-id) (map :id)) projects)
        authorized
        (perms/get-organization-project-permissions-bulk
         cfg profile-id organization-project-ids)]
    (into #{}
          (keep (fn [{:keys [id organization-id]}]
                  (when (or (nil? organization-id)
                            (contains? authorized id))
                    id)))
          projects)))

(def ^:private sql:library-file-authorization-context
  "SELECT f.id,
          p.id AS project_id,
          p.organization_id,
          EXISTS (SELECT 1 FROM team_profile_rel AS tpr
                   WHERE tpr.team_id = p.team_id AND tpr.profile_id = ?) AS native_team_member
     FROM file AS f
     JOIN project AS p ON p.id = f.project_id
    WHERE f.id = ANY(?::uuid[])
      AND f.deleted_at IS NULL
      AND p.deleted_at IS NULL")

(defn- get-authorized-library-file-ids
  [cfg profile-id file-ids]
  (let [file-ids (into #{} file-ids)]
    (if (empty? file-ids)
      #{}
      (db/run! cfg
               (fn [{:keys [::db/conn]}]
                 (let [rows (db/exec! conn [sql:library-file-authorization-context
                                            profile-id
                                            (db/create-array conn "uuid" file-ids)])
                       project-ids (into [] (comp (filter :organization-id)
                                                  (map :project-id)) rows)
                       allowed (perms/get-organization-project-permissions-bulk
                                cfg profile-id project-ids)]
                   (into #{}
                         (keep (fn [{:keys [id project-id organization-id native-team-member]}]
                                 (when (if organization-id
                                         (contains? allowed project-id)
                                         native-team-member)
                                   id)))
                         rows)))))))

;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;
;; QUERY COMMANDS
;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;

;; --- COMMAND QUERY: get-file (by id)

(def schema:file
  [:map {:title "File"}
   [:id ::sm/uuid]
   [:features ::cfeat/features]
   [:has-media-trimmed ::sm/boolean]
   [:comment-thread-seqn [::sm/int {:min 0}]]
   [:name [:string {:max 250}]]
   [:revn [::sm/int {:min 0}]]
   [:vern [::sm/int {:min 0}]]
   [:modified-at ::ct/inst]
   [:is-shared ::sm/boolean]
   [:project-id ::sm/uuid]
   [:created-at ::ct/inst]
   [:data {:optional true} ::sm/any]])

(def schema:permissions-mixin
  [:map {:title "PermissionsMixin"}
   [:permissions perms/schema:permissions]
   [:protected-main {:optional true} ::sm/boolean]])

(def schema:file-with-permissions
  [:merge {:title "FileWithPermissions"}
   schema:file
   schema:permissions-mixin])

(def ^:private
  schema:get-file
  [:map {:title "get-file"}
   [:features {:optional true} ::cfeat/features]
   [:id ::sm/uuid]])

(defn get-minimal-file
  [cfg id & {:as opts}]
  (let [opts (assoc opts ::sql/columns [:id :modified-at :deleted-at :revn :vern])]
    (db/get cfg :file {:id id} opts)))

(defn- get-minimal-file-with-perms
  [cfg {:keys [:id ::rpc/profile-id]}]
  (let [mfile (get-minimal-file cfg id)
        perms (perms/get-file-read-permissions cfg profile-id id)
        protected-main? (main-prot/protected-main? cfg id)]
    (assoc mfile :permissions perms :protected-main protected-main?)))

(defn get-file-etag
  [{:keys [::rpc/profile-id]} {:keys [modified-at revn vern deleted-at permissions protected-main?]}]
  (str profile-id "/" revn "/" vern "/" (hash fmg/available-migrations) "/"
       (ct/format-inst modified-at :iso)
       "/"
       (uri/map->query-string permissions)
       "/protected-main=" protected-main?
       "/"
       (some-> deleted-at (ct/format-inst :iso))))

(sv/defmethod ::get-file
  "Retrieve a file by its ID. Only authenticated users."
  {::doc/added "1.17"
   ::rpc/id-type :file
   ::cond/get-object #(get-minimal-file-with-perms %1 %2)
   ::cond/key-fn get-file-etag
   ::sm/params schema:get-file
   ::sm/result schema:file-with-permissions
   ::db/transaction true}
  [cfg {:keys [::rpc/profile-id id project-id] :as params}]
  ;; The COND middleware makes initial request for a file and
  ;; permissions when the incoming request comes with an
  ;; ETAG. When ETAG does not matches, the request is resolved
  ;; and this code is executed, in this case the permissions
  ;; will be already prefetched and we just reuse them instead
  ;; of making an additional database queries.
  (let [cached     (::cond/object params)
        perms      (or (:permissions cached)
                       (perms/get-file-read-permissions cfg profile-id id))
        protected? (if (contains? cached :protected-main)
                     (:protected-main cached)
                     (main-prot/protected-main? cfg id))]
    (check-read-permissions! perms)

    ;; The File read permission above is authoritative and independent of
    ;; Team membership: an explicit Organization Project grant authorizes
    ;; this read even when the caller is not a member of the owning Team.
    ;; The Team row is only needed for its feature flags, so resolve it
    ;; without re-applying Team-membership authorization when the
    ;; membership-aware lookup denies access.
    (let [team (try
                 (teams/get-team cfg
                                 :profile-id profile-id
                                 :project-id project-id
                                 :file-id id)
                 (catch clojure.lang.ExceptionInfo cause
                   (if (= :not-found (:type (ex-data cause)))
                     (teams/get-team-for-file cfg id)
                     (throw cause))))

          file (-> (bfc/get-file cfg id
                                 :project-id project-id)
                   (assoc :permissions perms)
                   (assoc :protected-main protected?)
                   (check-version!))]

      (-> (cfeat/get-team-enabled-features cf/flags team)
          (cfeat/check-client-features! (:features params))
          (cfeat/check-file-features! (:features file)))

      (as-> file file
        ;; This operation is needed for backward comapatibility with
        ;; frontends that does not support pointer-map resolution
        ;; mechanism; this just resolves the pointers on backend and
        ;; return a complete file
        (if (and (contains? (:features file) "fdata/pointer-map")
                 (not (contains? (:features params) "fdata/pointer-map")))
          (feat.fdata/realize-pointers cfg file)
          file)

        ;; This operation is needed for backward comapatibility with
        ;; frontends that does not support objects-map mechanism; this
        ;; just converts all objects map instaces to plain maps
        (if (and (contains? (:features file) "fdata/objects-map")
                 (not (contains? (:features params) "fdata/objects-map")))
          (feat.fdata/realize-objects cfg file)
          file)))))

;; --- COMMAND QUERY: get-file-fragment (by id)

(def schema:file-fragment
  [:map {:title "FileFragment"}
   [:id ::sm/uuid]
   [:file-id ::sm/uuid]
   [:created-at ::ct/inst]
   [:content ::sm/any]])

(def schema:get-file-fragment
  [:map {:title "get-file-fragment"}
   [:file-id ::sm/uuid]
   [:fragment-id ::sm/uuid]
   [:share-id {:optional true} ::sm/uuid]])

(defn- get-file-fragment
  [cfg file-id fragment-id]
  (some-> (db/get cfg :file-data {:file-id file-id :id fragment-id :type "fragment"})
          (update :data blob/decode)))

(defn- check-fragment-scope!
  "Checks that the fragment is reachable from the pages authorized by
  the share-link. Raises a :not-found exception if the fragment is not reachable."
  [cfg file-id fragment-id pages]
  (let [fdata (-> (bfc/get-file cfg file-id :read-only? true)
                  (get :data)
                  (update :pages-index select-keys pages))]
    (when-not (contains? (feat.fdata/get-used-pointer-ids fdata) fragment-id)
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "object not found"))))

(sv/defmethod ::get-file-fragment
  "Retrieve a file fragment by its ID. Only authenticated users."
  {::doc/added "1.17"
   ::rpc/auth false
   ::sm/params schema:get-file-fragment
   ::sm/result schema:file-fragment}
  [cfg {:keys [::rpc/profile-id file-id fragment-id share-id]}]
  (db/run! cfg (fn [cfg]
                 (let [perms (perms/get-file-read-permissions cfg profile-id file-id share-id)]
                   (check-read-permissions! perms)
                   (when (= :share-link (:type perms))
                     (check-fragment-scope! cfg file-id fragment-id (:pages perms)))
                   (-> (get-file-fragment cfg file-id fragment-id)
                       (rph/with-http-cache long-cache-duration))))))

;; --- COMMAND QUERY: get-project-files

(def ^:private sql:project-files
  "select f.id,
          f.project_id,
          f.created_at,
          f.modified_at,
          f.name,
          f.revn,
          f.vern,
          f.is_shared,
          ft.media_id AS thumbnail_id,
          p.team_id
     from file as f
     inner join project as p on (p.id = f.project_id)
     left join file_thumbnail as ft on (ft.file_id = f.id
                                        and ft.revn = f.revn
                                        and ft.deleted_at is null)
    where f.project_id = ?
      and f.deleted_at is null
      and not exists (select 1 from logos_branch as lb
                       where lb.branch_file_id = f.id
                         and not lb.is_main)
    order by f.modified_at desc")

(defn get-project-files
  [conn project-id]
  (db/exec! conn [sql:project-files project-id]))

(def schema:get-project-files
  [:map {:title "get-project-files"}
   [:project-id ::sm/uuid]])

(def schema:files
  [:vector schema:file])

(sv/defmethod ::get-project-files
  "Get all files for the specified project."
  {::doc/added "1.17"
   ::sm/params schema:get-project-files
   ::sm/result schema:files}
  [{:keys [::db/pool] :as cfg} {:keys [::rpc/profile-id project-id]}]
  (projects/check-read-permissions! cfg profile-id project-id)
  (get-project-files pool project-id))

;; --- COMMAND QUERY: has-file-libraries

(declare get-has-file-libraries)

(def schema:has-file-libraries
  [:map {:title "has-file-libraries"}
   [:file-id ::sm/uuid]])

(sv/defmethod ::has-file-libraries
  "Checks if the file has readable libraries. Returns a boolean."
  {::doc/added "1.15.1"
   ::sm/params schema:has-file-libraries
   ::sm/result ::sm/boolean}
  [cfg {:keys [::rpc/profile-id file-id]}]
  (check-read-permissions! cfg profile-id file-id)
  (get-has-file-libraries cfg profile-id file-id))

(defn- get-has-file-libraries
  [cfg profile-id file-id]
  (let [library-ids (map :id (bfc/get-file-libraries cfg file-id))
        authorized (get-authorized-library-file-ids cfg profile-id library-ids)]
    (boolean (seq authorized))))


;; --- COMMAND QUERY: get-library-usage


(declare get-library-usage)

(def schema:get-library-usage
  [:map {:title "get-library-usage"}
   [:file-id ::sm/uuid]])
:sample
(sv/defmethod ::get-library-usage
  "Gets the number of files that use the specified library."
  {::doc/added "2.10.0"
   ::sm/params schema:get-library-usage
   ::sm/result ::sm/int}
  [cfg {:keys [::rpc/profile-id file-id]}]
  (check-read-permissions! cfg profile-id file-id)
  (get-library-usage cfg profile-id file-id))

(def ^:private sql:get-library-usage
  "SELECT flr.file_id
     FROM file_library_rel AS flr
     JOIN file AS f ON (flr.file_id = f.id)
     JOIN project AS p ON (p.id = f.project_id)
    WHERE flr.library_file_id = ?::uuid
      AND (f.deleted_at IS NULL OR f.deleted_at > now())
      AND p.deleted_at IS NULL")

(defn- get-library-usage
  [cfg profile-id file-id]
  (let [rows       (db/exec! cfg [sql:get-library-usage file-id])
        file-ids   (map :file-id rows)
        authorized (get-authorized-library-file-ids cfg profile-id file-ids)]
    {:used-in (count authorized)}))


;; --- QUERY COMMAND: get-page

(defn- prune-objects
  "Given the page data and the object-id returns the page data with all
  other not needed objects removed from the `:objects` data
  structure."
  [page id-or-ids]
  (update page :objects (fn [objects]
                          (reduce (fn [result object-id]
                                    (->> (cfh/get-children-with-self objects object-id)
                                         (filter some?)
                                         (d/index-by :id)
                                         (merge result)))
                                  {}
                                  (if (uuid? id-or-ids)
                                    [id-or-ids]
                                    id-or-ids)))))

(defn- prune-thumbnails
  "Given the page data, removes the `:thumbnail` prop from all
  shapes."
  [page]
  (update page :objects update-vals #(dissoc % :thumbnail)))

(defn get-page
  [{:keys [::db/conn] :as cfg} {:keys [profile-id file-id page-id object-id share-id] :as params}]

  (when (and (uuid? object-id)
             (not (uuid? page-id)))
    (ex/raise :type :validation
              :code :params-validation
              :hint "page-id is required when object-id is provided"))

  (let [perms (perms/get-file-read-permissions cfg profile-id file-id share-id)
        file  (bfc/get-file cfg file-id :read-only? true)

        resolved-page-id (or page-id (-> file :data :pages first))

        _ (when (and (= :share-link (:type perms))
                     (not (contains? (:pages perms) resolved-page-id)))
            (ex/raise :type :not-found
                      :code :object-not-found
                      :hint "object not found"))

        proj  (db/get conn :project {:id (:project-id file)})

        team  (-> (db/get conn :team {:id (:team-id proj)})
                  (teams/decode-row))

        _     (-> (cfeat/get-team-enabled-features cf/flags team)
                  (cfeat/check-client-features! (:features params))
                  (cfeat/check-file-features! (:features file)))

        page  (binding [pmap/*load-fn* (partial feat.fdata/load-pointer cfg file-id)]
                (let [page (dm/get-in file [:data :pages-index resolved-page-id])]
                  (if (pmap/pointer-map? page)
                    (deref page)
                    page)))]

    (when-not perms
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "object not found"))

    (cond-> (prune-thumbnails page)
      (some? object-id)
      (prune-objects object-id))))

(def schema:get-page
  [:map {:title "get-page"}
   [:file-id ::sm/uuid]
   [:page-id {:optional true} ::sm/uuid]
   [:share-id {:optional true} ::sm/uuid]
   [:object-id {:optional true} [:or ::sm/uuid [::sm/set ::sm/uuid]]]
   [:features {:optional true} ::cfeat/features]])

(sv/defmethod ::get-page
  "Retrieves the page data from file and returns it. If no page-id is
  specified, the first page will be returned. If object-id is
  specified, only that object and its children will be returned in the
  page objects data structure.

  If you specify the object-id, the page-id parameter becomes
  mandatory.

  Mainly used for rendering purposes on the exporter. It does not
  accepts client features."
  {::doc/added "1.17"
   ::sm/params schema:get-page}
  [cfg {:keys [::rpc/profile-id file-id share-id] :as params}]
  (db/tx-run! cfg
              (fn [cfg]
                (check-read-permissions! cfg profile-id file-id share-id)
                (get-page cfg (assoc params :profile-id profile-id)))))

;; --- COMMAND QUERY: get-team-shared-files

(defn- get-components-with-variants
  "Return a set with all the variant-ids, and a list of components, but
  with only one component by variant.

  Returns a vector of unique components and a set of all variant ids"
  [fdata]
  (loop [variant-ids #{}
         components' []
         components  (ctkl/components-seq fdata)]
    (if-let [{:keys [variant-id] :as component} (first components)]
      (cond
        (nil? variant-id)
        (recur variant-ids
               (conj components' component)
               (rest components))

        (contains? variant-ids variant-id)
        (recur variant-ids
               components'
               (rest components))

        :else
        (recur (conj variant-ids variant-id)
               (conj components' component)
               (rest components)))

      [(d/index-by :id components') variant-ids])))

(defn- sample-assets
  [assets limit]
  (let [assets (into [] (map val) assets)]
    {:count (count assets)
     :sample (->> assets
                  (sort-by #(str/lower (:name %)))
                  (into [] (take limit)))}))

(defn- calculate-library-summary
  "Calculate the file library summary (counters and samples)"
  [{:keys [data] :as file}]
  (let [load-objects
        (fn [sample]
          (mapv #(ctf/load-component-objects data %) sample))

        [components variant-ids]
        (get-components-with-variants data)

        components-sample
        (-> (sample-assets components 4)
            (update :sample load-objects))

        tokens-lib         (cfo/get-tokens-lib data)
        tokens-count       (if (some? tokens-lib) (count (ctob/get-all-tokens tokens-lib)) 0)
        token-sets-count   (if (some? tokens-lib) (count (ctob/get-sets tokens-lib)) 0)
        token-themes-count (if (some? tokens-lib) (count (ctob/get-themes-no-hidden tokens-lib)) 0)]

    {:components components-sample
     :variants {:count (count variant-ids)}
     :colors (sample-assets (:colors data) 3)
     :typographies (sample-assets (:typographies data) 3)
     :tokens-count tokens-count
     :token-sets-count token-sets-count
     :token-themes-count token-themes-count}))

(def ^:private file-summary-cache-key-ttl
  (ct/duration {:days 30}))

(defn file-summary-cache-key
  "Build the redis cache key for the file library summary. The tenant is
   included to prevent key collisions between tenants sharing a redis instance"
  [id]
  (str "penpot.library-summary." (cf/get :tenant) "." id))

(defn- get-file-with-summary
  "Get a file without data with a summary of its local library content"
  [cfg id]
  (let [get-from-cache
        (fn [{:keys [::rds/conn]} cache-key]
          (when-let [result (rds/get conn cache-key)]
            (let [file    (bfc/get-file cfg id :load-data? false)
                  summary (t/decode-str result)]
              (-> (assoc file :library-summary summary)
                  (dissoc :data)))))

        calculate-from-db
        (fn []
          (let [file   (bfc/get-file cfg id)
                result (binding [pmap/*load-fn* (partial feat.fdata/load-pointer cfg id)]
                         (calculate-library-summary file))]
            (-> file
                (assoc :library-summary result)
                (dissoc :legacy-data)
                (dissoc :data))))

        persist-to-cache
        (fn [{:keys [::rds/conn]} data cache-key]
          (rds/set conn cache-key (t/encode-str data)
                   (rds/build-set-args {:ex file-summary-cache-key-ttl})))]

    (if (contains? cf/flags :redis-cache)
      (let [cache-key (file-summary-cache-key id)]
        (or (rds/run! cfg get-from-cache cache-key)
            (let [file (calculate-from-db)]
              (rds/run! cfg persist-to-cache (:library-summary file) cache-key)
              file)))
      (calculate-from-db))))

(def ^:private sql:team-shared-files
  "WITH file_library_agg AS (
      SELECT flr.file_id,
             coalesce(array_agg(flr.library_file_id) filter (WHERE flr.library_file_id IS NOT NULL), '{}') AS library_file_ids
        FROM file_library_rel flr
       GROUP BY flr.file_id
   )

   SELECT f.id,
          fla.library_file_ids,
          ft.media_id AS thumbnail_id
     FROM file AS f
    INNER JOIN project AS p ON (p.id = f.project_id)
     LEFT JOIN file_thumbnail AS ft ON (ft.file_id = f.id AND ft.revn = f.revn AND ft.deleted_at IS NULL)
     LEFT JOIN file_library_agg AS fla ON (fla.file_id = f.id)
    WHERE f.is_shared = true
      AND f.deleted_at IS NULL
      AND p.deleted_at IS NULL
      AND p.team_id = ?
      AND p.id = ANY(?::uuid[])
    ORDER BY f.modified_at DESC")

(defn- get-team-shared-files
  [{:keys [::db/conn] :as cfg} {:keys [team-id profile-id]}]
  (teams/check-read-permissions! cfg profile-id team-id)

  (let [project-ids (get-team-discoverable-project-ids
                     cfg profile-id team-id false)
        rows (db/exec! conn [sql:team-shared-files
                             team-id (db/create-array conn "uuid" project-ids)])
        authorized-library-ids
        (get-authorized-library-file-ids
         cfg profile-id (mapcat #(db/decode-pgarray (:library-file-ids %) #{}) rows))
        process-row
        (fn [{:keys [id library-file-ids]}]
          ;; One shared file that fails to load (for example, a migration
          ;; error on old data) must not break the whole list; skip it
          ;; and report it with its id.
          (try
            (let [file (get-file-with-summary cfg id)]
              (assoc file :library-file-ids
                     (into #{} (filter authorized-library-ids)
                           (db/decode-pgarray library-file-ids #{}))))
            (catch Exception cause
              (l/error :hint "unable to load shared file"
                       :file-id (str id)
                       :team-id (str team-id)
                       :cause cause)
              nil)))

        xform (keep process-row)]
    (into #{} xform rows)))

(def ^:private schema:get-team-shared-files
  [:map {:title "get-team-shared-files"}
   [:team-id ::sm/uuid]])

(sv/defmethod ::get-team-shared-files
  "Get all file (libraries) for the specified team."
  {::doc/added "1.17"
   ::sm/params schema:get-team-shared-files}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (db/tx-run! cfg get-team-shared-files (assoc params :profile-id profile-id)))

;; --- COMMAND QUERY: get-file-summary

(defn- get-file-summary
  [cfg id]
  (let [file (get-file-with-summary cfg id)]
    (-> (:library-summary file)
        (assoc :name (:name file)))))

(def ^:private
  schema:get-file-summary
  [:map {:title "get-file-summary"}
   [:id ::sm/uuid]])

(sv/defmethod ::get-file-summary
  "Retrieve a file summary by its ID. Only authenticated users."
  {::doc/added "1.20"
   ::rpc/id-type :file
   ::sm/params schema:get-file-summary}
  [cfg {:keys [::rpc/profile-id id] :as params}]
  (check-read-permissions! cfg profile-id id)
  (get-file-summary cfg id))


;; --- COMMAND QUERY: get-file-stats

(def ^:private sql:file-stats-library-ids
  "SELECT flr.file_id,
          flr.library_file_id
     FROM file_library_rel AS flr
     JOIN file AS source_file ON (source_file.id = flr.file_id)
     JOIN file AS library_file ON (library_file.id = flr.library_file_id)
     JOIN project AS source_project ON (source_project.id = source_file.project_id)
     JOIN project AS library_project ON (library_project.id = library_file.project_id)
    WHERE (flr.file_id = ?::uuid OR flr.library_file_id = ?::uuid)
      AND (source_file.deleted_at IS NULL OR source_file.deleted_at > now())
      AND (library_file.deleted_at IS NULL OR library_file.deleted_at > now())
      AND source_project.deleted_at IS NULL
      AND library_project.deleted_at IS NULL")

(defn- get-file-stats-library-counts
  [cfg profile-id file-id]
  (let [rows         (db/exec! cfg [sql:file-stats-library-ids file-id file-id])
        library-ids  (into #{} (comp (filter #(= file-id (:file-id %)))
                                     (map :library-file-id)) rows)
        reference-ids (into #{} (comp (filter #(= file-id (:library-file-id %)))
                                      (map :file-id)) rows)
        authorized   (get-authorized-library-file-ids
                      cfg profile-id (into library-ids reference-ids))]
    {:library-count       (count (filter authorized library-ids))
     :referenced-by-count (count (filter authorized reference-ids))}))

(defn- get-file-stats
  [cfg profile-id file-id]
  (let [file    (bfc/get-file cfg file-id)
        base    (binding [pmap/*load-fn* (partial feat.fdata/load-pointer cfg file-id)]
                  (cfs/calc-file-stats (:data file)))
        lib-cnt (get-file-stats-library-counts cfg profile-id file-id)]
    (-> base
        (merge lib-cnt)
        (assoc :file-id    file-id
               :revn       (:revn file)
               :updated-at (:modified-at file)))))

(def ^:private schema:shape-counts
  [:map {:title "FileStatsShapeCounts"}
   [:total [::sm/int {:min 0}]]
   [:by-type [:map-of :keyword [::sm/int {:min 0}]]]])

(def ^:private schema:get-file-stats-result
  [:map {:title "FileStats"}
   [:file-id ::sm/uuid]
   [:page-count [::sm/int {:min 0}]]
   [:shape-counts schema:shape-counts]
   [:component-count [::sm/int {:min 0}]]
   [:deleted-component-count [::sm/int {:min 0}]]
   [:color-count [::sm/int {:min 0}]]
   [:typography-count [::sm/int {:min 0}]]
   [:library-count [::sm/int {:min 0}]]
   [:referenced-by-count [::sm/int {:min 0}]]
   [:revn [::sm/int {:min 0}]]
   [:updated-at ::ct/inst]])

(def ^:private schema:get-file-stats
  [:map {:title "get-file-stats"}
   [:id ::sm/uuid]])

(sv/defmethod ::get-file-stats
  "Return aggregate statistics for a single file: page count, shape
   counts by type, component/color/typography counts, and inbound and
   outbound library reference counts. Cheap alternative to `get-file`
   when only metrics are needed."
  {::doc/added "2.17"
   ::rpc/id-type :file
   ::sm/params schema:get-file-stats
   ::sm/result schema:get-file-stats-result
   ::db/transaction true}
  [cfg {:keys [::rpc/profile-id id]}]
  (check-read-permissions! cfg profile-id id)
  (get-file-stats cfg profile-id id))


;; --- COMMAND QUERY: get-file-libraries

(def ^:private schema:get-file-libraries
  [:map {:title "get-file-libraries"}
   [:file-id ::sm/uuid]])

(sv/defmethod ::get-file-libraries
  "Get libraries used by the specified file."
  {::doc/added "1.17"
   ::sm/params schema:get-file-libraries}
  [cfg {:keys [::rpc/profile-id file-id]}]
  (bfc/check-file-exists cfg file-id)
  (check-read-permissions! cfg profile-id file-id)
  (let [libraries (bfc/get-file-libraries cfg file-id)
        authorized (get-authorized-library-file-ids
                    cfg profile-id (map :id libraries))]
    (filterv #(contains? authorized (:id %)) libraries)))

;; --- COMMAND QUERY: Files that use this File library

(def ^:private sql:library-using-files
  "SELECT f.id,
          f.name,
          p.id AS project_id,
          p.organization_id,
          EXISTS (SELECT 1 FROM team_profile_rel AS tpr
                   WHERE tpr.team_id = p.team_id AND tpr.profile_id = ?) AS native_team_member
     FROM file_library_rel AS flr
     JOIN file AS f ON (f.id = flr.file_id)
    JOIN project AS p ON p.id = f.project_id
    WHERE flr.library_file_id = ?
      AND (f.deleted_at IS NULL OR f.deleted_at > now())
      AND p.deleted_at IS NULL
      AND ((p.organization_id IS NULL
            AND EXISTS (SELECT 1 FROM team_profile_rel AS native_tpr
                         WHERE native_tpr.team_id = p.team_id
                           AND native_tpr.profile_id = ?))
           OR (p.organization_id IS NOT NULL
               AND EXISTS (SELECT 1 FROM logos_organization AS o
                            WHERE o.id = p.organization_id AND o.status = 'active')
               AND (EXISTS (SELECT 1 FROM project_profile_rel AS ppr
                             WHERE ppr.project_id = p.id AND ppr.profile_id = ?)
                    OR EXISTS (SELECT 1 FROM logos_project_team_grant AS g
                                 JOIN team_profile_rel AS tpr
                                   ON (tpr.team_id = g.team_id AND tpr.profile_id = ?)
                                WHERE g.project_id = p.id
                                  AND g.organization_id = p.organization_id
                                  AND g.status = 'active'))))")

(defn get-library-file-references
  [conn profile-id file-id]
  (let [rows (db/exec! conn [sql:library-using-files
                             profile-id file-id profile-id profile-id profile-id])
        project-ids (into [] (comp (filter :project-id) (map :project-id)) rows)
        allowed (perms/get-organization-project-permissions-bulk
                 conn profile-id project-ids)]
    (->> rows
         (filter (fn [{:keys [organization-id project-id native-team-member]}]
                   (if organization-id
                     (contains? allowed project-id)
                     native-team-member)))
         (mapv #(dissoc % :project-id :organization-id)))))

(def ^:private schema:get-library-file-references
  [:map {:title "get-library-file-references"}
   [:file-id ::sm/uuid]])

(sv/defmethod ::get-library-file-references
  "Returns all the file references that use specified file (library) id."
  {::doc/added "1.17"
   ::sm/params schema:get-library-file-references}
  [{:keys [::db/pool] :as cfg} {:keys [::rpc/profile-id file-id] :as params}]
  (dm/with-open [conn (db/open pool)]
    (check-read-permissions! cfg profile-id file-id)
    (get-library-file-references conn profile-id file-id)))

;; --- COMMAND QUERY: get-team-recent-files

(def sql:team-recent-files
  "with recent_files as (
     select f.id,
            f.revn,
            f.vern,
            f.project_id,
            f.created_at,
            f.modified_at,
            f.name,
            f.is_shared,
            ft.media_id AS thumbnail_id,
            row_number() over w as row_num,
            p.team_id
       from file as f
      inner join project as p on (p.id = f.project_id)
       left join file_thumbnail as ft on (ft.file_id = f.id
                                          and ft.revn = f.revn
                                          and ft.deleted_at is null)
      where p.team_id = ?
        and p.id = ANY(?::uuid[])
        and p.deleted_at is null
        and f.deleted_at is null
     window w as (partition by f.project_id order by f.modified_at desc)
      order by f.modified_at desc
   )
   select * from recent_files where row_num <= 10;")

(defn get-team-recent-files
  [conn profile-id team-id]
  (let [project-ids (get-team-discoverable-project-ids
                     conn profile-id team-id false)]
    (db/exec! conn [sql:team-recent-files
                    team-id (db/create-array conn "uuid" project-ids)])))

(def ^:private schema:get-team-recent-files
  [:map {:title "get-team-recent-files"}
   [:team-id ::sm/uuid]])

(sv/defmethod ::get-team-recent-files
  {::doc/added "1.17"
   ::sm/params schema:get-team-recent-files}
  [{:keys [::db/pool] :as cfg} {:keys [::rpc/profile-id team-id]}]
  (dm/with-open [conn (db/open pool)]
    (teams/check-read-permissions! cfg profile-id team-id)
    (get-team-recent-files conn profile-id team-id)))


;; --- COMMAND QUERY: get-team-deleted-files

(def sql:team-deleted-files
  "WITH deleted_files AS (
     SELECT f.id,
            f.revn,
            f.vern,
            f.project_id,
            f.created_at,
            f.modified_at,
            f.name,
            f.deleted_at AS will_be_deleted_at,
            ft.media_id AS thumbnail_id,
            row_number() OVER w AS row_num,
            p.team_id
       FROM file AS f
      INNER JOIN project AS p ON (p.id = f.project_id)
       LEFT JOIN file_thumbnail AS ft on (ft.file_id = f.id
                                          AND ft.revn = f.revn)
       WHERE p.team_id = ?
        AND p.id = ANY(?::uuid[])
        AND (p.deleted_at > ?::timestamptz OR
             f.deleted_at > ?::timestamptz)
     WINDOW w AS (PARTITION BY f.project_id
                      ORDER BY f.modified_at DESC)
      ORDER BY f.modified_at DESC
   )
   SELECT * FROM deleted_files")

(defn get-team-deleted-files
  [conn profile-id team-id]
  (let [now (ct/now)
        project-ids (get-team-discoverable-project-ids
                     conn profile-id team-id true)]
    (db/exec! conn [sql:team-deleted-files team-id
                    (db/create-array conn "uuid" project-ids) now now])))

(def ^:private schema:get-team-deleted-files
  [:map {:title "get-team-deleted-files"}
   [:team-id ::sm/uuid]])

(sv/defmethod ::get-team-deleted-files
  {::doc/added "2.12"
   ::sm/params schema:get-team-deleted-files}
  [cfg {:keys [::rpc/profile-id team-id]}]
  (db/run! cfg (fn [{:keys [::db/conn] :as cfg}]
                 (teams/check-read-permissions! cfg profile-id team-id)
                 (get-team-deleted-files conn profile-id team-id))))

;; --- COMMAND QUERY: get-file-info


(defn- get-file-info
  [{:keys [::db/conn] :as cfg} {:keys [id] :as params}]
  ;; The anonymous bootstrap route has no content identity to authorize.
  ;; Until scoped public sharing is defined, return no scoped file metadata.
  (db/exec-one! conn ["SELECT f.id, f.deleted_at FROM file AS f
                        JOIN project AS p ON p.id = f.project_id
                       WHERE f.id = ? AND p.organization_id IS NULL" id]))

(sv/defmethod ::get-file-info
  "Retrieve minimal file info by its ID."
  {::rpc/auth false
   ::doc/added "2.2.0"
   ::sm/params schema:get-file}
  [cfg params]
  (db/tx-run! cfg get-file-info params))

;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;
;; MUTATION COMMANDS
;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;

;; --- MUTATION COMMAND: rename-file

(defn rename-file
  [conn {:keys [id name]}]
  (db/update! conn :file
              {:name name
               :modified-at (ct/now)}
              {:id id}
              {::db/return-keys true}))

(sv/defmethod ::rename-file
  {::doc/added "1.17"
   ::rpc/id-type :file
   ::webhooks/event? true

   ::sm/webhook
   [:map {:title "RenameFileEvent"}
    [:id ::sm/uuid]
    [:project-id ::sm/uuid]
    [:name [:string {:max 250}]]
    [:created-at ::ct/inst]
    [:modified-at ::ct/inst]]

   ::sm/params
   [:map {:title "RenameFileParams"}
    [:name [:string {:min 1 :max 250}]]
    [:id ::sm/uuid]]

   ::sm/result
   [:map {:title "SimplifiedFile"}
    [:id ::sm/uuid]
    [:name [:string {:max 250}]]
    [:created-at ::ct/inst]
    [:modified-at ::ct/inst]]

   ::db/transaction true}
  [{:keys [::db/conn] :as cfg} {:keys [::rpc/profile-id id] :as params}]
  (check-file-edit-under-lock! cfg profile-id id)
  (let [file (rename-file conn params)]
    (rph/with-meta
      (select-keys file [:id :name :created-at :modified-at])
      {::audit/props {:project-id (:project-id file)
                      :created-at (:created-at file)
                      :modified-at (:modified-at file)}})))

;; --- MUTATION COMMAND: set-file-shared

(def ^:private sql:get-referenced-files
  "SELECT f.id
     FROM file_library_rel AS flr
    INNER JOIN file AS f ON (f.id = flr.file_id)
    WHERE flr.library_file_id = ?
      AND (f.deleted_at IS NULL OR f.deleted_at > now())
    ORDER BY f.created_at ASC;")

(defn- absorb-library-by-file
  [cfg ldata file-id]

  (assert (db/connection-map? cfg)
          "expected cfg with valid connection")

  (binding [pmap/*load-fn* (partial feat.fdata/load-pointer cfg file-id)
            pmap/*tracked* (pmap/create-tracked)]
    (let [file (-> (bfc/get-file cfg file-id
                                 :include-deleted? true
                                 :lock-for-update? true)
                   (update :data ctf/absorb-assets ldata)
                   (update :data (fn [data]
                                   (cond-> data
                                     (cfo/effective-tokens-source? data (:id ldata))
                                     (cfo/absorb-tokens-lib ldata)))))]

      (l/trc :hint "library absorbed"
             :library-id (str (:id ldata))
             :file-id (str file-id))

      (bfc/update-file! cfg {:id file-id
                             :features (:features file)
                             :migrations (:migrations file)
                             :revn (inc (:revn file))
                             :data (:data file)
                             :modified-at (ct/now)
                             :has-media-trimmed false}))))

(defn- get-referenced-files
  [cfg library-id]
  (->> (db/exec! cfg [sql:get-referenced-files library-id])
       (into [] bfc/xf-map-id)))

(defn- absorb-library*
  "Absorb all library assets, and its tokens lib if it is their tokens
  source, into the local libraries of the files that use it. The files
  are the given file-ids, or the ones linked to the library if nil."
  [cfg {:keys [id data] :as library} file-ids]

  (assert (db/connection-map? cfg)
          "expected cfg with valid connection")

  (let [ids (or file-ids (get-referenced-files cfg id))]

    (l/trc :hint "absorbing library"
           :library-id (str id)
           :files (str/join "," (map str ids)))

    (run! (partial absorb-library-by-file cfg data) ids)
    library))

(defn absorb-library
  "Absorb the library into the files that use it. The files are the given
  file-ids, or the ones linked to the library if omitted."
  [{:keys [::db/conn] :as cfg} id & {:keys [file-ids]}]
  (let [file (-> (bfc/get-file cfg id
                               :realize? true
                               :lock-for-update? true
                               :include-deleted? true)
                 (check-version!))

        proj (db/get* conn :project {:id (:project-id file)}
                      {::db/remove-deleted false})
        team (-> (db/get* conn :team {:id (:team-id proj)}
                          {::db/remove-deleted false})
                 (teams/decode-row))]

    (-> (cfeat/get-team-enabled-features cf/flags team)
        (cfeat/check-file-features! (:features file)))

    (absorb-library* cfg file file-ids)))

(defn- set-file-shared
  [{:keys [::db/conn] :as cfg} {:keys [profile-id id] :as params}]
  (check-edition-permissions! conn profile-id id)
  (let [file (db/get-by-id conn :file id {:columns [:id :name :is-shared]})
        file (cond
               (and (true? (:is-shared file))
                    (false? (:is-shared params)))
               ;; When we disable shared flag on an already shared
               ;; file, we need to perform more complex operation,
               ;; so in this case we retrieve the complete file and
               ;; perform all required validations.
               (let [file (-> (absorb-library cfg id)
                              (assoc :is-shared false))]
                 (db/delete! conn :file-library-rel {:library-file-id id})
                 (db/update! conn :file
                             {:is-shared false
                              :modified-at (ct/now)}
                             {:id id})
                 file)

               (and (false? (:is-shared file))
                    (true? (:is-shared params)))
               (let [file (assoc file :is-shared true)]
                 (db/update! conn :file
                             {:is-shared true
                              :modified-at (ct/now)}
                             {:id id})
                 file)

               (= (:is-shared file) (:is-shared params))
               ;; File is already in the desired state (idempotent);
               ;; this can happen when the frontend sends a duplicate
               ;; request due to optimistic updates or race conditions.
               file

               :else
               (ex/raise :type :validation
                         :code :invalid-shared-state
                         :hint "unexpected state found"
                         :params-is-shared (:is-shared params)
                         :file-is-shared (:is-shared file)))]

    (rph/with-meta
      (select-keys file [:id :name :is-shared])
      {::audit/props {:name (:name file)
                      :project-id (:project-id file)
                      :is-shared (:is-shared file)}})))

(def ^:private
  schema:set-file-shared
  [:map {:title "set-file-shared"}
   [:id ::sm/uuid]
   [:is-shared ::sm/boolean]])

(sv/defmethod ::set-file-shared
  {::doc/added "1.17"
   ::rpc/id-type :file
   ::webhooks/event? true
   ::sm/params schema:set-file-shared}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (db/tx-run! cfg set-file-shared (assoc params :profile-id profile-id)))

;; --- MUTATION COMMAND: delete-file

(defn- mark-file-deleted
  [conn team file-id]
  (main-prot/assert-not-destroyed! conn file-id :delete-file)
  (main-prot/assert-file-lifecycle-allowed! conn file-id :delete-file)
  (let [delay    (ldel/get-deletion-delay team)
        file     (db/update! conn :file
                             {:deleted-at (ct/in-future delay)}
                             {:id file-id}
                             {::db/return-keys [:id :name :is-shared :deleted-at
                                                :project-id :created-at :modified-at]})
        ;; Files using the library, captured before their relations are removed
        file-ids (when (:is-shared file)
                   (get-referenced-files conn file-id))]

    ;; Remove all possible relations for that file
    (db/delete! conn :file-library-rel
                {:library-file-id file-id})

    (wrk/submit! {::db/conn conn
                  ::wrk/task :delete-object
                  ::wrk/params (cond-> {:object :file
                                        :deleted-at (:deleted-at file)
                                        :id file-id}
                                 (some? file-ids)
                                 (assoc :file-ids file-ids))})
    file))

(def ^:private
  schema:delete-file
  [:map {:title "delete-file"}
   [:id ::sm/uuid]])

(defn- delete-file
  [{:keys [::db/conn] :as cfg} {:keys [profile-id id] :as params}]
  (check-file-edit-under-lock! cfg profile-id id)
  (let [team (teams/get-team conn
                             :profile-id profile-id
                             :file-id id)
        file (mark-file-deleted conn team id)
        msgbus (::mbus/msgbus cfg)]

    (mbus/pub! msgbus
               :topic id
               :message {:type :file-deleted
                         :file-id id
                         :profile-id profile-id})

    (rph/with-meta (rph/wrap)
      {::audit/props {:project-id (:project-id file)
                      :name (:name file)
                      :created-at (:created-at file)
                      :modified-at (:modified-at file)
                      :deleted-at (:deleted-at file)
                      :team-id (:id team)}})))

(sv/defmethod ::delete-file
  {::doc/added "1.17"
   ::rpc/id-type :file
   ::webhooks/event? true
   ::sm/params schema:delete-file}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (db/tx-run! cfg delete-file (assoc params :profile-id profile-id)))

;; --- Library relation helpers

(defn- check-library-team-ownership!
  "Verify that file and library belong to the same team.
  Prevents cross-team library relation injection."
  [conn file-id library-id]
  (let [sql "SELECT EXISTS (
               SELECT 1 FROM file AS f
               JOIN project AS fp ON (fp.id = f.project_id)
               JOIN file AS l ON (l.id = ?)
               JOIN project AS lp ON (lp.id = l.project_id)
               WHERE f.id = ? AND fp.team_id = lp.team_id
             ) AS ok"
        row (db/exec-one! conn [sql library-id file-id])]
    (when-not (:ok row)
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "file and library must belong to the same team"))))

;; --- MUTATION COMMAND: link-file-to-library

(def sql:link-file-to-library
  "insert into file_library_rel (file_id, library_file_id)
   values (?, ?)
       on conflict do nothing;")

(defn link-file-to-library
  [conn {:keys [file-id library-id] :as params}]
  (db/exec-one! conn [sql:link-file-to-library file-id library-id])
  (bfc/upsert-file-library-sync! conn {:file-id file-id
                                       :library-file-id library-id
                                       :synced-at (ct/now)}))

(def ^:private
  schema:link-file-to-library
  [:map {:title "link-file-to-library"}
   [:file-id ::sm/uuid]
   [:library-id ::sm/uuid]])

(sv/defmethod ::link-file-to-library
  "Link a file to a library. Returns the recursive list of libraries used by that library"
  {::doc/added "1.17"
   ::webhooks/event? true
   ::sm/params schema:link-file-to-library
   ::db/transaction true}
  [{:keys [::db/conn] :as cfg} {:keys [::rpc/profile-id file-id library-id] :as params}]

  (when (= file-id library-id)
    (ex/raise :type :validation
              :code :invalid-library
              :hint "A file cannot be linked to itself"))

  (check-edition-permissions! conn profile-id file-id)
  (check-edition-permissions! conn profile-id library-id)
  (check-library-team-ownership! conn file-id library-id)

  (let [transitive-deps (bfc/get-libraries cfg [library-id])]
    (when (contains? transitive-deps file-id)
      (ex/raise :type :validation
                :code :circular-library-reference
                :hint "linking this library would create a circular dependency")))

  (link-file-to-library conn params)
  (bfc/get-libraries cfg [library-id]))

;; --- MUTATION COMMAND: unlink-file-from-library

(defn unlink-file-from-library
  [conn {:keys [file-id library-id]}]
  (db/delete! conn :file-library-rel
              {:file-id file-id
               :library-file-id library-id}))

(def ^:private schema:unlink-file-to-library
  [:map {:title "unlink-file-to-library"}
   [:file-id ::sm/uuid]
   [:library-id ::sm/uuid]])

(sv/defmethod ::unlink-file-from-library
  {::doc/added "1.17"
   ::webhooks/event? true
   ::sm/params schema:unlink-file-to-library
   ::db/transaction true}
  [{:keys [::db/conn] :as cfg} {:keys [::rpc/profile-id file-id library-id] :as params}]
  (check-edition-permissions! conn profile-id file-id)
  (check-edition-permissions! conn profile-id library-id)
  (check-library-team-ownership! conn file-id library-id)
  (unlink-file-from-library conn params)
  nil)

;; --- MUTATION COMMAND: update-sync

(defn update-sync
  [conn {:keys [file-id library-id] :as params}]
  (bfc/upsert-file-library-sync! conn {:file-id file-id
                                       :library-file-id library-id
                                       :synced-at (ct/now)}))

(def ^:private schema:update-file-library-sync-status
  [:map {:title "update-file-library-sync-status"}
   [:file-id ::sm/uuid]
   [:library-id ::sm/uuid]])

(sv/defmethod ::update-file-library-sync-status
  "Update the synchronization status of a file->library link"
  {::doc/added "1.17"
   ::sm/params schema:update-file-library-sync-status
   ::db/transaction true}
  [{:keys [::db/conn]} {:keys [::rpc/profile-id file-id library-id] :as params}]
  (check-edition-permissions! conn profile-id file-id)
  (check-edition-permissions! conn profile-id library-id)
  (check-library-team-ownership! conn file-id library-id)
  (update-sync conn params))

;; --- MUTATION COMMAND: ignore-sync

(defn ignore-sync
  [conn {:keys [file-id date] :as params}]
  (db/update! conn :file
              {:ignore-sync-until date
               :modified-at (ct/now)}
              {:id file-id}
              {::db/return-keys true}))

(def ^:private schema:ignore-file-library-sync-status
  [:map {:title "ignore-file-library-sync-status"}
   [:file-id ::sm/uuid]
   [:date ::ct/inst]])

;; TODO: improve naming
(sv/defmethod ::ignore-file-library-sync-status
  "Ignore updates in linked files"
  {::doc/added "1.17"
   ::sm/params schema:ignore-file-library-sync-status
   ::db/transaction true}
  [{:keys [::db/conn]} {:keys [::rpc/profile-id file-id] :as params}]
  (check-edition-permissions! conn profile-id file-id)
  (->  (ignore-sync conn params)
       (update :features db/decode-pgarray #{})))

;; --- MUTATION COMMAND: delete-files-immediatelly

(def ^:private sql:get-delete-team-files-candidates
  "SELECT f.id
    FROM file AS f
    JOIN project AS p ON (p.id = f.project_id)
    JOIN team AS t ON (t.id = p.team_id)
   WHERE t.deleted_at IS NULL
     AND t.id = ?
     AND f.id = ANY(?::uuid[])
     AND p.organization_id IS NULL")

(def ^:private schema:permanently-delete-team-files
  [:map {:title "permanently-delete-team-files"}
   [:team-id ::sm/uuid]
   [:ids [::sm/set ::sm/uuid]]])

(defn- permanently-delete-team-files
  [{:keys [::db/conn]} {:keys [::rpc/request-at team-id ids]}]
  (let [ids (into #{}
                  d/xf:map-id
                  (db/exec! conn [sql:get-delete-team-files-candidates team-id
                                  (db/create-array conn "uuid" ids)]))]

    (reduce (fn [acc id]
              (main-prot/assert-not-destroyed! conn id :permanently-delete-file)
              (main-prot/assert-file-lifecycle-allowed! conn id
                                                        :permanently-delete-file)
              (events/tap :progress {:file-id id :index (inc (count acc)) :total (count ids)})
              (db/update! conn :file
                          {:deleted-at request-at}
                          {:id id}
                          {::db/return-keys false})
              (wrk/submit! {::db/conn conn
                            ::wrk/task :delete-object
                            ::wrk/params {:object :file
                                          :deleted-at request-at
                                          :id id}})
              (conj acc id))
            #{}
            ids)))

(sv/defmethod ::permanently-delete-team-files
  "Mark the specified files to be deleted immediatelly on the
  specified team. The team-id on params will be used to filter and
  check writable permissons on team."

  {::doc/added "2.13"
   ::sm/params schema:permanently-delete-team-files}

  [{:keys [::db/pool] :as cfg} {:keys [::rpc/profile-id team-id] :as params}]
  (teams/check-edition-permissions! pool profile-id team-id)
  (sse/response #(db/tx-run! cfg permanently-delete-team-files params)))

;; --- MUTATION COMMAND: restore-files-immediatelly

(def ^:private sql:resolve-editable-files
  "SELECT f.id, f.project_id
     FROM file AS f
     JOIN project AS p ON (p.id = f.project_id)
     JOIN team AS t ON (t.id = p.team_id)
    WHERE t.deleted_at IS NULL
      AND t.id = ?
      AND f.id = ANY(?::uuid[])
      AND p.organization_id IS NULL")

(def ^:private sql:restore-files
  "UPDATE file SET deleted_at = null, has_media_trimmed = false
    WHERE id = ANY(?::uuid[])")

(def ^:private sql:restore-file-media-objects
  "UPDATE file_media_object SET deleted_at = null
    WHERE file_id = ANY(?::uuid[])")

(def ^:private sql:restore-file-changes
  ;; Only durable history comes back: a snapshot, the rows that carry `label`.
  ;; Everything else is deliberately left alone. Revisions are born already
  ;; scheduled for deletion one hour later, and the collector only looks at
  ;; rows that carry a date, so unmarking one here would keep it in the table
  ;; for ever. Rows that still carry a legacy payload without a label are
  ;; garbage that no read path reaches; 0157-migrate-legacy-file-data deletes
  ;; them, so they must keep their date and go with the collector.
  "UPDATE file_change SET deleted_at = null
    WHERE file_id = ANY(?::uuid[])
      AND label IS NOT NULL")

(def ^:private sql:restore-file-data
  "UPDATE file_data SET deleted_at = null
    WHERE file_id = ANY(?::uuid[])")

(def ^:private sql:restore-file-thumbnails
  "UPDATE file_thumbnail SET deleted_at = null
    WHERE file_id = ANY(?::uuid[])")

(def ^:private sql:restore-file-tagged-object-thumbnails
  "UPDATE file_tagged_object_thumbnail SET deleted_at = null
    WHERE file_id = ANY(?::uuid[])")

(def ^:private sql:restore-storage-objects
  ;; Collect referenced storage ids first (UUID set), then join by PK.
  ;; Casting `storage_object.id` to text (or OR-ing that with `id IN`) forces
  ;; a scan of deleted rows; cast the JSON side instead.
  "WITH ids AS (SELECT unnest(?::uuid[]) AS file_id),
        refs AS (
          SELECT fmo.media_id AS id
            FROM file_media_object AS fmo
            JOIN ids ON (ids.file_id = fmo.file_id)
           WHERE fmo.deleted_at IS NULL
             AND fmo.media_id IS NOT NULL
          UNION
          SELECT fmo.thumbnail_id
            FROM file_media_object AS fmo
            JOIN ids ON (ids.file_id = fmo.file_id)
           WHERE fmo.deleted_at IS NULL
             AND fmo.thumbnail_id IS NOT NULL
          UNION
          SELECT ft.media_id
            FROM file_thumbnail AS ft
            JOIN ids ON (ids.file_id = ft.file_id)
           WHERE ft.deleted_at IS NULL
             AND ft.media_id IS NOT NULL
          UNION
          SELECT fot.media_id
            FROM file_tagged_object_thumbnail AS fot
            JOIN ids ON (ids.file_id = fot.file_id)
           WHERE fot.deleted_at IS NULL
             AND fot.media_id IS NOT NULL
          UNION
          SELECT (fd.metadata->>'storage-ref-id')::uuid
            FROM file_data AS fd
            JOIN ids ON (ids.file_id = fd.file_id)
           WHERE fd.deleted_at IS NULL
             AND (fd.metadata->>'storage-ref-id') IS NOT NULL
        )
   UPDATE storage_object AS so
      SET deleted_at = null
     FROM refs
    WHERE so.id = refs.id
      AND so.deleted_at IS NOT NULL")

(defn- restore-files
  [conn file-ids]
  (let [file-ids (db/create-array conn "uuid" file-ids)]
    (db/exec-one! conn [sql:restore-files file-ids])
    (db/exec-one! conn [sql:restore-file-media-objects file-ids])
    (db/exec-one! conn [sql:restore-file-changes file-ids])
    (db/exec-one! conn [sql:restore-file-data file-ids])
    (db/exec-one! conn [sql:restore-file-thumbnails file-ids])
    (db/exec-one! conn [sql:restore-file-tagged-object-thumbnails file-ids])

    ;; NOTE: the storage objects referenced by the rows we just brought back
    ;; must stop being marked for deletion. The storage GC cannot delete an
    ;; object that a live row references (those foreign keys are `NO ACTION`),
    ;; so a marked object that comes back to life is skipped forever otherwise.
    (db/exec-one! conn [sql:restore-storage-objects file-ids])))

(def ^:private sql:restore-projects
  "UPDATE project SET deleted_at = null WHERE id = ANY(?::uuid[])")

(defn- restore-projects
  [conn project-ids]
  (let [project-ids (db/create-array conn "uuid" project-ids)]
    (->> (db/exec-one! conn [sql:restore-projects project-ids])
         (db/get-update-count))))

(defn- restore-deleted-team-files
  [{:keys [::db/conn]} {:keys [::rpc/profile-id team-id ids]}]
  (teams/check-edition-permissions! conn profile-id team-id)
  (let [total-files
        (count ids)

        {:keys [files projects]}
        (reduce (fn [result {:keys [id project-id]}]
                  (let [index (-> result :files count)]
                    (events/tap :progress {:file-id id :index (inc index) :total total-files})
                    (-> result
                        (update :files conj id)
                        (update :projects conj project-id))))
                {:files #{} :projects #{}}
                (db/plan conn [sql:resolve-editable-files team-id
                               (db/create-array conn "uuid" ids)]))]

    (when (seq files)
      (restore-files conn files))

    (when (seq projects)
      (restore-projects conn projects))

    files))

(def ^:private schema:restore-deleted-team-files
  [:map {:title "restore-deleted-team-files"}
   [:team-id ::sm/uuid]
   [:ids [::sm/set ::sm/uuid]]])

(sv/defmethod ::restore-deleted-team-files
  "Removes the deletion mark from the specified files (and respective
  projects) on the specified team."
  {::doc/added "2.13"
   ::sse/stream? true
   ::sm/params schema:restore-deleted-team-files}
  [cfg params]
  (sse/response #(db/tx-run! cfg restore-deleted-team-files params)))
