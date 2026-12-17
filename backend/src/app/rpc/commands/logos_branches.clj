;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.commands.logos-branches
  "Native File-scoped Logos Branch domain (P0-012A, P0-012B).

   Branch scope is the native File, not the Project. The primitives that
   carry a mutable head (file.revn, file_change, file_data,
   file_media_object, file_profile_rel) are all keyed by file id, so an
   independent branch head needs its own native file row. Branch creation
   copies the source file through the existing binfile copy path
   (`bfc/get-file`, `bfc/process-file`, `bfc/insert-file!`) and never
   writes to the source file.

   Main is represented by one row whose branch id and working file id both
   equal the source file id. Additional branches get a fresh branch id and a
   fresh working file id, and record their source branch and revision.

   Every branch records a durable fork-point snapshot of its source file at
   creation time. The snapshot is stored through the native snapshot
   primitives with `created_by = 'branch'`: it has no deletion date, it is
   not listed as a user or system version, and the snapshot RPCs cannot
   update, lock or delete it. A merge base is only reported when that
   recorded content still exists.

   Authorization is the native File permission: a branch is readable when
   the caller can read its source file and writable when the caller can edit
   it. For an Organization Project that resolves to an explicit Project
   grant; Team membership alone never grants it. Every command fails closed
   while `:logos-branches` is disabled."
  (:require
   [app.binfile.common :as bfc]
   [app.common.data :as d]
   [app.common.exceptions :as ex]
   [app.common.files.changes :as cpc]
   [app.common.files.helpers :as cfh]
   [app.common.files.validate :as val]
   [app.common.path-names :as cpn]
   [app.common.schema :as sm]
   [app.common.time :as ct]
   [app.common.types.token :as cto]
   [app.common.types.tokens-lib :as ctob]
   [app.common.types.tokens-status :as ctos]
   [app.common.types.variant :as ctv]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.file-snapshots :as fsnap]
   [app.features.logos-main-protection :as mp]
   [app.loggers.audit :as-alias audit]
   [app.msgbus :as mbus]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.files :as files]
   [app.rpc.commands.files-update :as fu]
   [app.rpc.doc :as-alias doc]
   [app.rpc.helpers :as rph]
   [app.rpc.permissions :as perms]
   [app.util.blob :as blob]
   [app.util.services :as sv]
   [clojure.datafy :refer [datafy]]
   [clojure.set :as set]
   [clojure.string :as str]))

(def ^:private max-name-length 120)
(def ^:private main-branch-name "main")

(defn assert-feature-enabled
  "Fail closed: the backend denies every Branch operation while the feature
   is off, independently of any UI state."
  []
  (when-not (contains? cf/flags :logos-branches)
    (ex/raise :type :validation
              :code :feature-disabled
              :hint "logos branches feature is disabled")))

(defn not-found!
  []
  (ex/raise :type :not-found
            :code :object-not-found
            :hint "not found"))

(defn- validate-name!
  "Validate the name after normalization. Main is reserved: the canonical
   Main branch is the source file itself and can never be recreated as a
   named branch."
  [name]
  (cond
    (str/blank? name)
    (ex/raise :type :validation
              :code :invalid-name
              :hint "branch name must not be blank")

    (> (count name) max-name-length)
    (ex/raise :type :validation
              :code :invalid-name
              :hint "branch name is too long")

    (= main-branch-name (str/lower-case name))
    (ex/raise :type :validation
              :code :invalid-name
              :hint "branch name is reserved")))

;; --- SQL

(def ^:private sql:get-source-file
  "SELECT f.id, f.project_id, f.name, f.revn, f.created_at, f.modified_at
     FROM file AS f
    WHERE f.id = ?
      AND f.deleted_at IS NULL")

(def ^:private sql:get-working-branch
  "SELECT b.id
     FROM logos_branch AS b
    WHERE b.branch_file_id = ?
      AND NOT b.is_main")

(def ^:private sql:get-branch-parent
  "SELECT b.id, b.file_id, b.branch_file_id, b.source_branch_id, b.status
     FROM logos_branch AS b
    WHERE b.id = ?")

(def ^:private sql:get-branch-state
  "SELECT b.id, b.file_id, b.branch_file_id, b.name, b.is_main, b.status,
          b.source_branch_id, b.source_revn, b.source_snapshot_id,
          f.revn AS working_revn,
          sf.deleted_at AS source_deleted_at,
          f.deleted_at AS working_deleted_at
     FROM logos_branch AS b
     JOIN file AS sf ON (sf.id = b.file_id)
     JOIN file AS f ON (f.id = b.branch_file_id)
    WHERE b.id = ?")

(def ^:private sql:get-fork-snapshot
  "SELECT c.id, c.file_id, c.revn, c.label, c.created_by, c.deleted_at,
          fd.id AS data_id, fd.backend, fd.deleted_at AS data_deleted_at
     FROM file_change AS c
     LEFT JOIN file_data AS fd ON (fd.file_id = c.file_id
                                   AND fd.id = c.id
                                   AND fd.type = 'snapshot')
    WHERE c.id = ?
      AND c.file_id = ?")

(def ^:private sql:latest-pair-merge
  "The most recent successful merge of a branch pair in either direction. Its
   checkpoint is the last shared state of the pair, so it is the merge base
   for the next merge of the pair regardless of direction. The ledger, not a
   snapshot label, is the authoritative history."
  "SELECT id, file_id, source_branch_id, target_branch_id, source_file_id,
          target_file_id, source_revn, target_revn, base_revn, base_kind,
          base_merge_id, base_snapshot_id, checkpoint_snapshot_id,
          new_target_revn, kind, created_by, created_at
     FROM logos_branch_merge
    WHERE file_id = ?
      AND ((source_branch_id = ? AND target_branch_id = ?)
        OR (source_branch_id = ? AND target_branch_id = ?))
    ORDER BY created_at DESC, id DESC
    LIMIT 1")

(def ^:private sql:branch-merge-count
  "How many ledger rows involve a branch, in either direction. Used to decide
   whether an absent direct pair history hides an indirect merge path that
   moved the pair's common ancestor away from the fork point."
  "SELECT count(*) AS n
     FROM logos_branch_merge
    WHERE file_id = ?
      AND (source_branch_id = ? OR target_branch_id = ?)")

(def ^:private sql:get-branch
  "SELECT b.id, b.file_id, b.branch_file_id, b.name, b.is_main, b.created_by,
          b.source_branch_id, b.source_revn, b.source_snapshot_id, b.status,
          b.created_at, b.modified_at,
          f.revn AS working_revn
     FROM logos_branch AS b
     JOIN file AS sf ON (sf.id = b.file_id)
     JOIN file AS f ON (f.id = b.branch_file_id)
    WHERE b.id = ?
      AND sf.deleted_at IS NULL
      AND f.deleted_at IS NULL")

(def ^:private sql:get-branches
  "SELECT b.id, b.file_id, b.branch_file_id, b.name, b.is_main, b.created_by,
          b.source_branch_id, b.source_revn, b.source_snapshot_id, b.status,
          b.created_at, b.modified_at,
          f.revn AS working_revn
     FROM logos_branch AS b
     JOIN file AS f ON (f.id = b.branch_file_id)
    WHERE b.file_id = ?
      AND f.deleted_at IS NULL
    ORDER BY b.is_main DESC, b.created_at ASC, b.id ASC")

(def ^:private sql:insert-main-branch
  "INSERT INTO logos_branch (id, file_id, branch_file_id, name, is_main,
                             source_revn, status, created_at, modified_at)
   VALUES (?, ?, ?, 'main', true, ?, 'active', ?, ?)
   ON CONFLICT (file_id) WHERE is_main DO NOTHING")

(def ^:private sql:insert-branch
  "INSERT INTO logos_branch (id, file_id, branch_file_id, name, is_main,
                             created_by, source_branch_id, source_revn,
                             source_snapshot_id, status, created_at,
                             modified_at)
   VALUES (?, ?, ?, ?, false, ?, ?, ?, ?, 'active', ?, ?)
   RETURNING id")

;; --- Schemas

(def ^:private schema:branch
  [:map {:title "LogosBranch"}
   [:id ::sm/uuid]
   [:file-id ::sm/uuid]
   [:branch-file-id ::sm/uuid]
   [:name ::sm/text]
   [:is-main :boolean]
   [:created-by [:maybe ::sm/uuid]]
   [:source-branch-id [:maybe ::sm/uuid]]
   [:source-revn ::sm/int]
   [:source-snapshot-id [:maybe ::sm/uuid]]
   [:status ::sm/text]
   [:created-at ct/schema:inst]
   [:modified-at ct/schema:inst]
   [:working-revn ::sm/int]
   [:is-protected {:optional true} :boolean]])

(def ^:private schema:create-branch
  [:map {:title "create-logos-branch" :closed true}
   [:file-id ::sm/uuid]
   [:name [:string {:max max-name-length}]]
   [:source-branch-id {:optional true} [:maybe ::sm/uuid]]])

(def ^:private schema:get-branches
  [:map {:title "get-logos-branches" :closed true}
   [:file-id ::sm/uuid]])

(def ^:private schema:get-branch
  [:map {:title "get-logos-branch" :closed true}
   [:branch-id ::sm/uuid]])

(def ^:private schema:switch-branch
  [:map {:title "switch-logos-branch" :closed true}
   [:branch-id ::sm/uuid]])

(def ^:private schema:branch-context
  [:map {:title "LogosBranchContext"}
   [:branch-id ::sm/uuid]
   [:file-id ::sm/uuid]
   [:branch-file-id ::sm/uuid]
   [:name ::sm/text]
   [:is-main :boolean]
   [:status ::sm/text]
   [:working-revn ::sm/int]
   [:permissions ::perms/schema:permissions]])

(def ^:private schema:merge-base
  [:map {:title "get-logos-branch-merge-base" :closed true}
   [:branch-a-id ::sm/uuid]
   [:branch-b-id ::sm/uuid]])

(def ^:private schema:merge-base-result
  [:map {:title "LogosBranchMergeBase"}
   [:status [:enum "ok" "same-branch" "unrelated" "missing-history"
             "unsafe-base" "inactive" "unavailable"]]
   [:branch-a-id ::sm/uuid]
   [:branch-b-id ::sm/uuid]
   [:inactive-branch-id {:optional true} [:maybe ::sm/uuid]]
   [:common-ancestor-branch-id {:optional true} [:maybe ::sm/uuid]]
   [:fork-branch-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-base-file-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-base-snapshot-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-base-revn {:optional true} [:maybe ::sm/int]]])

;; --- Helpers

(defn- branch-row->summary
  [row]
  {:id                 (:id row)
   :file-id            (:file-id row)
   :branch-file-id     (:branch-file-id row)
   :name               (:name row)
   :is-main            (boolean (:is-main row))
   ;; A persisted Main row is the durable marker of a protected Main; a
   ;; branch working file is never protected.
   :is-protected       (boolean (:is-main row))
   :created-by         (:created-by row)
   :source-branch-id   (:source-branch-id row)
   :source-revn        (:source-revn row)
   :source-snapshot-id (:source-snapshot-id row)
   :status             (:status row)
   :created-at         (:created-at row)
   :modified-at        (:modified-at row)
   :working-revn       (:working-revn row)})

(defn- main-summary
  "Virtual Main entry used before the first branch row exists. Its identity
   is the source file id, so it stays stable once the persisted row appears."
  [file]
  {:id                 (:id file)
   :file-id            (:id file)
   :branch-file-id     (:id file)
   :name               main-branch-name
   :is-main            true
   ;; No lineage row exists yet, so native editing is still allowed.
   :is-protected       false
   :created-by         nil
   :source-branch-id   nil
   :source-revn        (:revn file)
   :source-snapshot-id nil
   :status             "active"
   :created-at         (:created-at file)
   :modified-at        (:modified-at file)
   :working-revn       (:revn file)})

(defn- get-source-file
  [conn file-id]
  (db/exec-one! conn [sql:get-source-file file-id]))

(defn- get-branch-row
  [conn branch-id]
  (db/exec-one! conn [sql:get-branch branch-id]))

(defn get-branch-state
  "Read the branch row together with its source and working file deletion
   state. Public for the Review domain, which must resolve the same branch
   identity without duplicating the query."
  [conn branch-id]
  (db/exec-one! conn [sql:get-branch-state branch-id]))

(defn- ensure-main-branch!
  "Insert the persisted Main row for a source file. Concurrent calls are safe:
   the partial unique index keeps exactly one Main row."
  [conn file timestamp]
  (db/exec-one! conn [sql:insert-main-branch
                      (:id file) (:id file) (:id file)
                      (:revn file) timestamp timestamp]))

(defn- copy-media!
  "Copy the source file's media relations into the branch working file. The
   storage objects are shared; only the file-scoped relation rows are new.
   `fmeds` already carries remapped ids from `bfc/lookup-index`."
  [conn timestamp fmeds]
  (doseq [params fmeds]
    (db/insert! conn :file-media-object
                (-> params
                    (bfc/remap-id :id)
                    (bfc/remap-id :file-id)
                    (assoc :created-at timestamp)
                    (assoc :deleted-at nil))
                {::db/return-keys false})))

(defn- copy-library-rels!
  [conn timestamp flibs]
  (doseq [params flibs]
    (let [rel-params (-> params
                         (bfc/remap-id :file-id)
                         (bfc/remap-id :library-file-id)
                         (assoc :created-at timestamp)
                         (dissoc :synced-at))]
      (db/insert! conn :file-library-rel rel-params {::db/return-keys false})
      (bfc/upsert-file-library-sync! conn {:file-id (:file-id rel-params)
                                           :library-file-id (:library-file-id rel-params)
                                           :synced-at (or (:synced-at params) timestamp)}))))

(defn- create-working-file!
  "Realize a native copy of the already decoded source file as the branch
   working file. `bfc/process-file` applies pending migrations in memory and
   the copy is persisted under a fresh file id; the source map is never
   written back."
  [{:keys [::db/conn] :as cfg} {:keys [source profile-id name]}]
  (let [source-id      (:id source)
        branch-file-id (uuid/next)
        timestamp      (ct/now)]
    (binding [bfc/*state* (volatile! {:index {source-id branch-file-id}})]
      (let [fmeds  (bfc/get-file-media cfg source)
            flibs  (bfc/get-files-rels cfg #{source-id})]

        ;; Media ids are remapped so the branch owns its own relation rows
        ;; while sharing the deduplicated storage objects.
        (vswap! bfc/*state* update :index bfc/update-index fmeds :id)

        (let [copy (-> source
                       (assoc :id branch-file-id)
                       (assoc :name name)
                       (assoc :is-shared false)
                       (assoc :deleted-at nil)
                       (assoc :ignore-sync-until nil)
                       (assoc :created-at timestamp)
                       (assoc :modified-at timestamp))
              copy (bfc/process-file cfg copy)]

          (bfc/insert-file! cfg copy)

          (db/insert! conn :file-profile-rel
                      {:file-id branch-file-id
                       :profile-id profile-id
                       :is-owner true
                       :is-admin true
                       :can-edit true}
                      {::db/return-keys false})

          (copy-media! conn timestamp fmeds)
          (copy-library-rels! conn timestamp flibs)

          branch-file-id)))))

(defn- find-sql-exception
  [cause]
  (loop [current cause]
    (cond
      (nil? current)              nil
      (db/sql-exception? current) current
      :else                       (recur (ex-cause current)))))

(defn- translate-constraint-error!
  "A duplicate branch name is a client error, not a server failure."
  [cause]
  (if (db/duplicate-key-error? (find-sql-exception cause))
    (ex/raise :type :validation
              :code :branch-name-conflict
              :hint "a branch with that name already exists"
              :cause cause)
    (throw cause)))

(def ^:private max-ancestry-depth 1000)

(defn- get-branch-parent
  [conn branch-id]
  (db/exec-one! conn [sql:get-branch-parent branch-id]))

(defn- ancestry-chain
  "Return the branch rows from `branch` up to Main. The chain must stay in
   one lineage root and must not revisit a branch."
  [conn branch]
  (loop [chain   [branch]
         seen    #{(:id branch)}
         current branch]
    (if-let [parent-id (:source-branch-id current)]
      (let [parent (get-branch-parent conn parent-id)]
        (cond
          (nil? parent)
          (ex/raise :type :validation
                    :code :branch-ancestry-invalid
                    :hint "the branch ancestry references a missing parent")

          (contains? seen (:id parent))
          (ex/raise :type :validation
                    :code :branch-ancestry-cycle
                    :hint "the branch ancestry contains a cycle")

          (not= (:file-id parent) (:file-id branch))
          (ex/raise :type :validation
                    :code :branch-ancestry-invalid
                    :hint "the branch ancestry crosses a lineage root")

          (>= (count chain) max-ancestry-depth)
          (ex/raise :type :validation
                    :code :branch-ancestry-invalid
                    :hint "the branch ancestry is too deep")

          :else
          (recur (conj chain parent) (conj seen (:id parent)) parent)))
      chain)))

(defn- resolve-branch-source
  "Resolve the native file row a new branch is copied from and its parent
   branch. Without `source-branch-id` the source is the main file identified
   by `file-id`; with it the source is the parent branch's working file, and
   the lineage root must match `file-id`."
  [conn {:keys [file-id source-branch-id]}]
  (let [root (get-source-file conn file-id)]
    (when-not root
      (not-found!))
    (if source-branch-id
      (let [parent (get-branch-row conn source-branch-id)]
        (when-not parent
          (not-found!))
        (when (not= (:file-id parent) file-id)
          (not-found!))
        (when (not= "active" (:status parent))
          (ex/raise :type :validation
                    :code :branch-archived
                    :hint "the source branch is not active"))
        (let [source (get-source-file conn (:branch-file-id parent))]
          (when-not source
            (not-found!))
          {:root root :parent parent :source source}))
      (do
        ;; A branch working file is only a valid source through its branch.
        (when (db/exec-one! conn [sql:get-working-branch file-id])
          (not-found!))
        {:root root :parent nil :source root}))))

(defn- create-fork-snapshot!
  "Persist the immutable fork-point content through the native snapshot
   primitives. `created_by = 'branch'` keeps the row out of user and system
   version lists, gives it no deletion date, and makes the snapshot RPCs
   refuse to update, lock or delete it."
  [cfg {:keys [source profile-id branch-id]}]
  (fsnap/create! cfg source
                 {:profile-id profile-id
                  :created-by "branch"
                  :label (str "branch/fork/" branch-id)}))

;; --- Command: Create Branch

(sv/defmethod ::create-logos-branch
  "Create a named branch from an authorized main file or active branch. The
  source is read only: the branch owns a copied native working file and a
  durable fork-point snapshot of the exact source revision."
  {::doc/added "2.19"
   ::sm/params schema:create-branch
   ::sm/result schema:branch
   ::db/transaction true}
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id file-id name source-branch-id]}]
  (assert-feature-enabled)
  (let [name (str/trim name)]
    (validate-name! name)
    (let [{:keys [root parent source]}
          (resolve-branch-source conn {:file-id file-id
                                       :source-branch-id source-branch-id})]
      (let [authorized-file-id (if parent (:branch-file-id parent) file-id)]
        (files/check-edition-permissions! cfg profile-id authorized-file-id)
        (when parent
          (ancestry-chain conn parent))
        (let [timestamp (ct/now)]
          (ensure-main-branch! conn root timestamp)
          ;; Serialize with `update-file`, which takes the same advisory lock on
          ;; the file id. This keeps the decoded source, the fork snapshot and
          ;; the copied working file on one logical revision even when the
          ;; source is edited concurrently.
          (db/xact-lock! conn (:id source))
          ;; Re-check the caller's edit authority over the branch file while
          ;; holding the shared Project row lock the Team role writers and the
          ;; Organization Project grant writers conflict with. The advisory
          ;; lock is taken first to keep the order File -> Project, matching
          ;; `update-file` and `merge-logos-branch`; a demotion that committed
          ;; while this call waited is seen, and one that tries to commit after
          ;; waits for this transaction.
          (files/check-file-edit-under-lock! cfg profile-id authorized-file-id)
          (let [branch-id      (uuid/next)
                decoded        (bfc/get-file cfg (:id source)
                                             :migrate? false
                                             :realize? true)
                source-revn    (:revn decoded)
                fork           (create-fork-snapshot! cfg {:source decoded
                                                           :profile-id profile-id
                                                           :branch-id branch-id})
                branch-file-id (create-working-file! cfg {:source decoded
                                                          :profile-id profile-id
                                                          :name name})
                branch
                (try
                  (db/exec-one! conn [sql:insert-branch
                                      branch-id
                                      file-id
                                      branch-file-id
                                      name
                                      profile-id
                                      (or (:id parent) file-id)
                                      source-revn
                                      (:id fork)
                                      timestamp
                                      timestamp])
                  (catch java.sql.SQLException cause
                    (translate-constraint-error! cause)))]
            (-> (get-branch-row conn (:id branch))
                (branch-row->summary)
                (rph/with-meta {::audit/props
                                {:id branch-id
                                 :file-id file-id
                                 :project-id (:project-id root)
                                 :branch-file-id branch-file-id
                                 :source-branch-id (or (:id parent) file-id)
                                 :source-revn source-revn
                                 :fork-snapshot-id (:id fork)
                                 :name name}}))))))))

;; --- Command: Get Branches

(sv/defmethod ::get-logos-branches
  "List the branches of a source file the caller can read. Main is always
  present, even before the first branch row is persisted."
  {::doc/added "2.19"
   ::sm/params schema:get-branches
   ::sm/result [:vector schema:branch]}
  [cfg {:keys [::rpc/profile-id file-id]}]
  (assert-feature-enabled)
  (db/run! cfg (fn [{:keys [::db/conn]}]
                 (let [file (get-source-file conn file-id)]
                   (when-not file
                     (not-found!))
                   (files/check-read-permissions! cfg profile-id file-id)
                   (let [rows (db/exec! conn [sql:get-branches file-id])
                         rows (mapv branch-row->summary rows)]
                     (if (some :is-main rows)
                       rows
                       (into [(main-summary file)] rows)))))))

;; --- Command: Get Branch

(sv/defmethod ::get-logos-branch
  "Read one branch's metadata. A branch id from another Project, Team or
  Organization resolves to not-found through the source file permission."
  {::doc/added "2.19"
   ::sm/params schema:get-branch
   ::sm/result schema:branch}
  [cfg {:keys [::rpc/profile-id branch-id]}]
  (assert-feature-enabled)
  (db/run! cfg (fn [{:keys [::db/conn]}]
                 (let [branch (get-branch-row conn branch-id)]
                   (when-not branch
                     (not-found!))
                   (files/check-read-permissions! cfg profile-id (:file-id branch))
                   (branch-row->summary branch)))))

;; --- Command: Switch Branch

(sv/defmethod ::switch-logos-branch
  "Resolve the effective branch context for the caller. Switching is
  stateless in this slice: it validates access and returns the working file
  id, revision and permissions the caller must use for subsequent
  branch-scoped requests."
  {::doc/added "2.19"
   ::sm/params schema:switch-branch
   ::sm/result schema:branch-context}
  [cfg {:keys [::rpc/profile-id branch-id]}]
  (assert-feature-enabled)
  (db/run! cfg (fn [{:keys [::db/conn]}]
                 (let [branch (get-branch-row conn branch-id)]
                   (when-not branch
                     (not-found!))
                   (files/check-read-permissions! cfg profile-id (:file-id branch))
                   (let [permissions (perms/get-file-read-permissions
                                      cfg profile-id (:file-id branch))]
                     {:branch-id      (:id branch)
                      :file-id        (:file-id branch)
                      :branch-file-id (:branch-file-id branch)
                      :name           (:name branch)
                      :is-main        (boolean (:is-main branch))
                      :status         (:status branch)
                      :working-revn   (:working-revn branch)
                      :permissions    permissions})))))

;; --- Command: Merge Base

(defn- common-ancestor
  "The closest branch shared by both chains. Chain order is branch first,
  parent next, so the first match is the nearest common ancestor."
  [chain-a chain-b]
  (let [ids-b (into #{} (map :id) chain-b)]
    (some (fn [branch]
            (when (contains? ids-b (:id branch)) branch))
          chain-a)))

(defn- child-of
  "The branch directly below `ancestor-id` on `chain`."
  [chain ancestor-id]
  (let [idx (first (keep-indexed (fn [i branch]
                                   (when (= (:id branch) ancestor-id) i))
                                 chain))]
    (when (and (some? idx) (pos? idx))
      (nth chain (dec idx)))))

(defn- select-fork
  "Pick the child of the common ancestor whose fork snapshot holds the older
  shared content. The parent revision history is linear, so the lower source
  revision is reachable from both branches."
  [chain-a chain-b ancestor]
  (let [child-a (child-of chain-a (:id ancestor))
        child-b (child-of chain-b (:id ancestor))]
    (cond
      (nil? child-a) child-b
      (nil? child-b) child-a
      :else
      (let [revn-a (:source-revn child-a)
            revn-b (:source-revn child-b)]
        (cond
          (< revn-a revn-b) child-a
          (> revn-a revn-b) child-b
          (neg? (compare (str (:id child-a)) (str (:id child-b)))) child-a
          :else child-b)))))

(defn- fork-content-available?
  "A merge base exists only when the recorded fork snapshot still has its
  native payload and matches the recorded source revision."
  [conn ancestor fork]
  (when-let [snapshot-id (:source-snapshot-id fork)]
    (let [row (db/exec-one! conn [sql:get-fork-snapshot
                                  snapshot-id
                                  (:branch-file-id ancestor)])]
      (and (some? row)
           (some? (:label row))
           (nil? (:deleted-at row))
           (some? (:data-id row))
           (nil? (:data-deleted-at row))
           (= (:revn row) (:source-revn fork))))))

(defn- latest-pair-merge
  "The latest successful merge of a branch pair in either direction, or nil
   when the pair has never been merged. Its checkpoint is the pair's last
   shared state, so it is the base for the next merge in either direction."
  [conn file-id source-branch-id target-branch-id]
  (db/exec-one! conn [sql:latest-pair-merge
                      file-id source-branch-id target-branch-id
                      target-branch-id source-branch-id]))

(defn- branch-merge-count
  [conn file-id branch-id]
  (:n (db/exec-one! conn [sql:branch-merge-count file-id branch-id branch-id])))

(defn- load-durable-base
  "Resolve the recoverable content for the base of a directed merge.

   A pair that has merged before uses the checkpoint of its most recent merge
   in either direction. That checkpoint is the pair's last shared state, so a
   reverse merge cannot silently overwrite a later revert: the revert shows up
   as a target-only change against the checkpoint.

   When the pair has never merged, the original fork snapshot is the base only
   if it is still the pair's common ancestor. If both branches have merge
   history with other branches the correct base cannot be proven from the
   ledger, so the merge is blocked instead of guessing.

   Returns a base map, `{:blocked \"unsafe-base\"}`, or nil when the selected
   content is unavailable."
  [cfg conn ancestor fork s t]
  (if-let [history (latest-pair-merge conn (:file-id s) (:id s) (:id t))]
    (let [checkpoint (fsnap/get-merge-checkpoint cfg
                                                 (:source-file-id history)
                                                 (:checkpoint-snapshot-id history))]
      (when (and checkpoint
                 (= (:revn checkpoint) (:source-revn history)))
        {:kind "merge"
         :history-id (:id history)
         :base-file checkpoint
         :base-file-id (:source-file-id history)
         :base-revn (:revn checkpoint)
         :base-snapshot-id (:checkpoint-snapshot-id history)}))
    (if (and (pos? (branch-merge-count conn (:file-id s) (:id s)))
             (pos? (branch-merge-count conn (:file-id s) (:id t))))
      {:blocked "unsafe-base"}
      (when (fork-content-available? conn ancestor fork)
        {:kind "fork"
         :history-id nil
         :base-file (fsnap/get-branch-snapshot cfg
                                               (:branch-file-id ancestor)
                                               (:source-snapshot-id fork))
         :base-file-id (:branch-file-id ancestor)
         :base-revn (:source-revn fork)
         :base-snapshot-id (:source-snapshot-id fork)}))))

(defn- merge-base-result
  [base ancestor fork available?]
  (assoc base
         :status (if available? "ok" "missing-history")
         :common-ancestor-branch-id (:id ancestor)
         :fork-branch-id (:id fork)
         :merge-base-file-id (:branch-file-id ancestor)
         :merge-base-snapshot-id (:source-snapshot-id fork)
         :merge-base-revn (:source-revn fork)))

(sv/defmethod ::get-logos-branch-merge-base
  "Resolve the common ancestor and durable fork point of two related
  branches. Read-only: it never modifies either branch. A caller without
  read access gets the same `unavailable` answer as a missing branch, so the
  query cannot be used to probe branch existence."
  {::doc/added "2.19"
   ::sm/params schema:merge-base
   ::sm/result schema:merge-base-result}
  [cfg {:keys [::rpc/profile-id branch-a-id branch-b-id]}]
  (assert-feature-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (let [a    (db/exec-one! conn [sql:get-branch-state branch-a-id])
                   b    (db/exec-one! conn [sql:get-branch-state branch-b-id])
                   base {:branch-a-id branch-a-id
                         :branch-b-id branch-b-id}]
               (cond
                 (or (nil? a) (nil? b)
                     (some? (:source-deleted-at a))
                     (some? (:working-deleted-at a))
                     (some? (:source-deleted-at b))
                     (some? (:working-deleted-at b)))
                 (assoc base :status "unavailable")

                 (not (and (files/has-read-permissions? cfg profile-id (:file-id a))
                           (files/has-read-permissions? cfg profile-id (:file-id b))))
                 (assoc base :status "unavailable")

                 (or (not= "active" (:status a))
                     (not= "active" (:status b)))
                 (assoc base :status "inactive"
                        :inactive-branch-id (if (not= "active" (:status a))
                                              (:id a)
                                              (:id b)))

                 (= (:id a) (:id b))
                 (assoc base :status "same-branch")

                 (not= (:file-id a) (:file-id b))
                 (assoc base :status "unrelated")

                 :else
                 (let [chain-a  (ancestry-chain conn a)
                       chain-b  (ancestry-chain conn b)
                       ancestor (common-ancestor chain-a chain-b)]
                   (if (nil? ancestor)
                     (assoc base :status "unrelated")
                     (let [fork (select-fork chain-a chain-b ancestor)]
                       (merge-base-result base ancestor fork
                                          (fork-content-available? conn ancestor fork))))))))))

;; --- Command: Read-only merge preview

(def ^:private max-change-entries 500)
(def ^:private max-keys-per-entry 100)

(def ^:private ignored-object-keys
  "Internal bookkeeping that changes on any edit and carries no content."
  #{:touched})

(def ^:private unsupported-object-keys
  "Object attributes that reference external entities or carry semantics this
   preview cannot merge safely. A difference here is reported, never merged.

   `:component-file` is a per-branch file pointer (each branch working file
   has its own id), so it differs on every component main-instance by
   construction and is never a meaningful change. It is ignored, not
   reported; `component-merge-ops` rebinds it to the target file on add.

   `:variant-id`, `:variant-name` and `:variant-properties` are content
   (Stage C): a variant set merges as a unit and these fields are applied, so
   they are not in this set."
  #{:component-id :component-root :shape-ref :main-instance
    :remote-synced :applied-tokens :interactions :plugin-data})

(def ^:private reference-value-keys
  "Attributes whose nested values may carry a library or token reference."
  #{:fills :strokes :shadow :blur :background-blur :exports})

(def ^:private ignored-page-keys
  "Derived or separately compared page attributes."
  #{:index :id :objects})

(def ^:private ignored-file-data-keys
  "Page data is compared structurally; page order is not a content change.
   `:id` is the identity of each branch working file, not content, so it
   always differs between branches and must not be treated as a change.
   The mergeable library maps are compared per asset by `compare-library`,
   not as one opaque file-data change."
  #{:pages :pages-index :id :colors :typographies})

(def ^:private mergeable-library-keys
  "Library asset maps whose contents merge per asset. Each entry maps the
   file-data key to a stable name used in change entries."
  {:colors "color"
   :typographies "typography"})

(def ^:private opaque-library-keys
  "Library data that is a single composite object and cannot be merged part
   by part. Any change to it outside the base is reported as unsupported, so
   it fails closed rather than overwriting competing Main work."
  #{:components :tokens-lib :tokens-source :tokens-status :own-tokens-status})

(defn- classify-key
  "Classify one attribute across base, source and target."
  [b s t]
  (let [source-changed? (not= s b)
        target-changed? (not= t b)]
    (cond
      (and (not source-changed?) (not target-changed?)) :none
      (and source-changed? (not target-changed?))      :source-only
      (and (not source-changed?) target-changed?)      :target-only
      (= s t)                                          :identical
      :else                                            :conflict)))

(defn- bounded-keys
  "Sort and bound a key collection so one object cannot flood the response."
  [ks]
  (let [sorted (vec (sort-by name ks))]
    (if (> (count sorted) max-keys-per-entry)
      (subvec sorted 0 max-keys-per-entry)
      sorted)))

(defn- keys-truncated?
  "True when any bounded key list in a change entry hit the per-entry cap,
   which means the entry carried more keys than the preview can report."
  [change]
  (boolean
   (some (fn [k]
           (let [ks (get change k)]
             (and (vector? ks) (>= (count ks) max-keys-per-entry))))
         [:changed-keys :conflict-keys :unsupported-keys])))

(defn- reference-key?
  [k]
  (let [n (name k)]
    (or (str/ends-with? n "-ref-id")
        (str/ends-with? n "-ref-file")
        (= n "token-name")
        (= n "token-id"))))

(defn- contains-reference?
  "Recursively detect a library or token reference inside a property value."
  [v]
  (cond
    (map? v)  (boolean (some (fn [[k val]]
                               (or (reference-key? k)
                                   (contains-reference? val)))
                             v))
    (coll? v) (boolean (some contains-reference? v))
    :else     false))

(defn- object-view
  [obj]
  (when obj
    (apply dissoc obj ignored-object-keys)))

(defn- children-reordered?
  "True when the children shared by `base` and `other` appear in a different
   relative order in `other`. Added or removed children do not count; only a
   change in the order of children both sides still have does."
  [base other]
  (and (vector? base) (vector? other)
       (let [common (into #{} (filter (set other)) base)]
         (not= (filterv common base)
               (filterv common other)))))

(defn- compare-present-object
  "Compare one object present in base, source and target.

   `:shapes` is a derived container attribute: child additions and deletions
   are compared through the child objects themselves, so comparing the raw
   vector would turn two independent additions into a false conflict. A pure
   reorder of shared children is reported instead, because applying it is not
   in the supported merge subset."
  [b s t]
  (let [ks (into #{} (concat (keys b) (keys s) (keys t)))
        source-reorder? (children-reordered? (:shapes b) (:shapes s))
        target-reorder? (children-reordered? (:shapes b) (:shapes t))
        ref-keys (into #{}
                       (filter (fn [k]
                                 (and (contains? reference-value-keys k)
                                      (or (contains-reference? (get b k))
                                          (contains-reference? (get s k))
                                          (contains-reference? (get t k))))))
                       ks)
        unsupported (into (set (filter #(contains? unsupported-object-keys %) ks))
                          ref-keys)
        unsupported-changed (filter (fn [k]
                                      (or (not= (get b k) (get s k))
                                          (not= (get b k) (get t k))))
                                    unsupported)
        ;; `:shapes` is derived from child existence; it is excluded from the
        ;; attribute comparison and handled by add/del object changes.
        ;; `:component-file` is a per-branch file pointer that differs on every
        ;; main-instance by construction; it is never content, so it is
        ;; excluded from the comparison and rebound explicitly on add.
        supported (remove (conj unsupported :shapes :component-file) ks)
        classes (into {}
                      (map (fn [k] [k (classify-key (get b k) (get s k) (get t k))]))
                      supported)
        changed (into [] (comp (filter (fn [[_ c]] (not= c :none))) (map first)) classes)
        conflict-keys (into [] (comp (filter (fn [[_ c]] (= c :conflict))) (map first)) classes)
        identical-keys (into [] (comp (filter (fn [[_ c]] (= c :identical))) (map first)) classes)
        source-changed? (boolean (some (fn [[_ c]]
                                         (contains? #{:source-only :identical :conflict} c))
                                       classes))
        target-changed? (boolean (some (fn [[_ c]]
                                         (contains? #{:target-only :identical :conflict} c))
                                       classes))
        unsupported-keys (bounded-keys unsupported-changed)]
    (cond
      (and source-reorder? target-reorder?)
      {:kind "conflict" :op "modified"
       :conflict-keys [:shapes] :changed-keys [:shapes]}

      source-reorder?
      {:kind "unsupported" :op "modified"
       :unsupported-keys [:shapes] :changed-keys [:shapes]}

      (seq conflict-keys)
      (cond-> {:kind "conflict"
               :op "modified"
               :conflict-keys (bounded-keys conflict-keys)
               :changed-keys (bounded-keys changed)}
        (seq unsupported-keys)
        (assoc :unsupported-keys unsupported-keys))

      (seq unsupported-keys)
      {:kind "unsupported"
       :op "modified"
       :unsupported-keys unsupported-keys
       :changed-keys (bounded-keys changed)}

      (empty? changed)
      nil

      (not source-changed?)
      {:kind "target-only" :op "modified" :changed-keys (bounded-keys changed)}

      (not target-changed?)
      {:kind "source-only" :op "modified" :changed-keys (bounded-keys changed)}

      (= (set changed) (set identical-keys))
      {:kind "identical" :op "modified" :changed-keys (bounded-keys changed)}

      :else
      {:kind "compatible" :op "modified" :changed-keys (bounded-keys changed)})))

(defn- compare-object
  "Compare one object across base, source and target. Returns nil when the
   object is unchanged, or a change map otherwise."
  [b s t]
  (let [b (object-view b)
        s (object-view s)
        t (object-view t)]
    (cond
      (and (nil? b) (nil? s) (nil? t))
      nil

      (nil? b)
      (cond
        (and (some? s) (nil? t)) {:kind "source-only" :op "added"}
        (and (nil? s) (some? t)) {:kind "target-only" :op "added"}
        (= s t)                  {:kind "identical" :op "added"}
        :else                    {:kind "conflict" :op "added-different"})

      (nil? s)
      (cond
        (nil? t)    {:kind "identical" :op "deleted"}
        (= t b)     {:kind "source-only" :op "deleted"}
        :else       {:kind "conflict" :op "delete-edit"})

      (nil? t)
      (if (= s b)
        {:kind "target-only" :op "deleted"}
        {:kind "conflict" :op "edit-delete"})

      :else
      (compare-present-object b s t))))

(defn- compare-page-objects
  [page-id b-page s-page t-page]
  (let [b-obj (or (:objects b-page) {})
        s-obj (or (:objects s-page) {})
        t-obj (or (:objects t-page) {})
        ids (sort-by str (into #{} (concat (keys b-obj) (keys s-obj) (keys t-obj))))]
    (keep (fn [oid]
            (when-let [change (compare-object (get b-obj oid)
                                              (get s-obj oid)
                                              (get t-obj oid))]
              (assoc change :scope "object" :page-id page-id :object-id oid)))
          ids)))

(defn- page-view
  [page]
  (when page
    (apply dissoc page ignored-page-keys)))

(defn- compare-page
  "Compare one page's existence and name. Object content is compared
   separately by `compare-page-objects`."
  [page-id b s t]
  (let [bv (page-view b)
        sv (page-view s)
        tv (page-view t)]
    (cond
      (and (nil? b) (nil? s) (nil? t))
      nil

      (nil? b)
      [(cond
         (and (some? s) (nil? t)) {:scope "page" :page-id page-id
                                   :kind "source-only" :op "added"}
         (and (nil? s) (some? t)) {:scope "page" :page-id page-id
                                   :kind "target-only" :op "added"}
         (= sv tv)                {:scope "page" :page-id page-id
                                   :kind "identical" :op "added"}
         :else                    {:scope "page" :page-id page-id
                                   :kind "conflict" :op "added-different"})]

      (nil? s)
      [(cond
         (nil? t)     {:scope "page" :page-id page-id
                       :kind "identical" :op "deleted"}
         (= tv bv)    {:scope "page" :page-id page-id
                       :kind "source-only" :op "deleted"}
         :else        {:scope "page" :page-id page-id
                       :kind "conflict" :op "delete-edit"})]

      (nil? t)
      [(if (= sv bv)
         {:scope "page" :page-id page-id :kind "target-only" :op "deleted"}
         {:scope "page" :page-id page-id :kind "conflict" :op "edit-delete"})]

      :else
      (let [name-class (classify-key (:name bv) (:name sv) (:name tv))
            other-keys (remove #{:name}
                               (into #{} (concat (keys bv) (keys sv) (keys tv))))
            unsupported-changed (filter (fn [k]
                                          (or (not= (get bv k) (get sv k))
                                              (not= (get bv k) (get tv k))))
                                        other-keys)]
        (cond
          (seq unsupported-changed)
          [{:scope "page" :page-id page-id :kind "unsupported"
            :op "page-attribute"
            :unsupported-keys (bounded-keys unsupported-changed)}]

          (= name-class :none)
          nil

          :else
          [{:scope "page" :page-id page-id
            :kind (name name-class) :op "renamed"
            :changed-keys [:name]}])))))

(def ^:private opaque-component-key
  "The composite key that holds the whole `:components` map. It is opaque on
   its own, but `compare-components` supersedes it with a richer per-component
   entry whenever there is at least one component change."
  :components)

(defn- compare-file-data
  "Any remaining top-level file data change outside pages and library maps is
   reported as unsupported. Mergeable library maps are compared per asset by
   `compare-library`. Opaque library data (`opaque-library-keys`: components,
   tokens) and every other unmerged key are reported here as unsupported, so
   they fail closed rather than overwriting competing Main work.

   `superseded-keys` drops the opaque entries a richer per-id classifier
   already covers: `:components` when `compare-components` classified every
   change per id, and `:tokens-lib`/`:tokens-status` when `compare-tokens-lib`
   decomposed them, so the preview carries one authoritative entry per asset
   instead of a duplicate opaque file-data entry. The decomposed token entries
   are still `:unsupported` in Stage D, so the fail-closed weight moves onto
   them, not away."
  [b s t superseded-keys]
  (let [ks (remove ignored-file-data-keys
                   (into #{} (concat (keys b) (keys s) (keys t))))]
    (keep (fn [k]
            (when (and (not= :none (classify-key (get b k) (get s k) (get t k)))
                       (not (contains? superseded-keys k)))
              (cond-> {:scope "file" :key k :kind "unsupported" :op "file-data"}
                (contains? opaque-library-keys k)
                (assoc :opaque true))))
          (sort-by name ks))))

(defn- compare-library-asset
  "Three-way compare one library asset id across base, source and target.
   Returns nil when the asset is unchanged, or a change entry otherwise.

   The classification mirrors `compare-object` but is limited to whole-asset
   add / modify / delete, because a single library asset (a colour or a
   typography) is an atomic value that the native change log replaces as a
   unit. A source change and a competing target change to the same asset are
   a conflict."
  [scope asset-id b s t]
  (cond
    (and (nil? b) (nil? s) (nil? t))
    nil

    (nil? b)
    (cond
      (and (some? s) (nil? t)) {:scope scope :asset-id asset-id
                                :kind "source-only" :op "added"}
      (and (nil? s) (some? t)) {:scope scope :asset-id asset-id
                                :kind "target-only" :op "added"}
      (= s t)                  {:scope scope :asset-id asset-id
                                :kind "identical" :op "added"}
      :else                    {:scope scope :asset-id asset-id
                                :kind "conflict" :op "added-different"})

    (nil? s)
    (cond
      (nil? t)  {:scope scope :asset-id asset-id :kind "identical" :op "deleted"}
      (= t b)   {:scope scope :asset-id asset-id :kind "source-only" :op "deleted"}
      :else     {:scope scope :asset-id asset-id :kind "conflict" :op "delete-edit"})

    (nil? t)
    (if (= s b)
      {:scope scope :asset-id asset-id :kind "target-only" :op "deleted"}
      {:scope scope :asset-id asset-id :kind "conflict" :op "edit-delete"})

    :else
    (let [c (classify-key b s t)]
      (case c
        :none       nil
        :target-only {:scope scope :asset-id asset-id :kind "target-only" :op "modified"}
        :source-only {:scope scope :asset-id asset-id :kind "source-only" :op "modified"}
        :identical   {:scope scope :asset-id asset-id :kind "identical" :op "modified"}
        :conflict    {:scope scope :asset-id asset-id :kind "conflict" :op "modified"}))))

(defn- compare-library
  "Compare each mergeable library asset map (`:colors`, `:typographies`) per
   asset id. Returns a seq of change entries scoped by the asset map name."
  [b-data s-data t-data]
  (mapcat (fn [[k scope]]
            (let [b-map (or (get b-data k) {})
                  s-map (or (get s-data k) {})
                  t-map (or (get t-data k) {})
                  ids   (sort-by str (into #{} (concat (keys b-map)
                                                       (keys s-map)
                                                       (keys t-map))))]
              (keep (fn [aid]
                      (compare-library-asset scope aid
                                             (get b-map aid)
                                             (get s-map aid)
                                             (get t-map aid)))
                    ids)))
          mergeable-library-keys))

;; --- Components (P0-018B1-A classification, P0-018B1-B apply)
;;
;; Components are classified per id here instead of as one opaque composite
;; value. When every changed component is `source-only` the opaque
;; `:components` file-data entry is superseded and `component-merge-ops`
;; applies the changes with native `:add-obj`/`:mod-obj`/`:del-obj` plus
;; `:add-component`/`:mod-component`/`:del-component` ops. Any `conflict` or
;; `unsupported` component entry keeps the merge fail closed.

(def ^:private component-bookkeeping-keys
  "Component attributes that are bookkeeping, not content. `:modified-at`
   changes on any meaningful edit, and `:objects` holds the subtree, which is
   compared shape by shape instead of as one opaque value."
  #{:id :modified-at :objects})

(defn- component-view
  "The content fields of a component, without identity, bookkeeping or the
   merged subtree."
  [component]
  (when component
    (apply dissoc component component-bookkeeping-keys)))

(defn- page-objects
  "The objects of a page by shape id, falling back to an empty map. Used to
   resolve every object id a subtree change reports, because those ids may live
   in a page or in the component's own `:objects`, depending on the side."
  [data page-id]
  (or (get-in data [:pages-index page-id :objects]) {}))

(defn- component-subtree
  "Resolve the subtree objects of a component and the container they live in.

   A live component keeps its subtree in the page at `:main-instance-id`; its
   `:objects` field is absent. A deleted component keeps the subtree in
   `:objects`. An unresolvable live component yields an empty object set, which
   the invariant check reports.

   `:container` is `:page` for a live component (the ops target
   `\u005b:pages-index page-id :objects\u005d`) or `:component` for a deleted one
   (the ops target `\u005b:components id :objects\u005d`)."
  [data component]
  (if (:deleted component)
    {:container :component
     :objects (or (:objects component) {})}
    (let [objects (:objects (get-in data [:pages-index (:main-instance-page component)]))
          root-id (:main-instance-id component)
          ids     (cond-> [root-id]
                    (contains? objects root-id)
                    (into (cfh/get-children-ids objects root-id)))]
      {:container :page
       :objects (into {} (keep (fn [id] (when-let [o (get objects id)] [id o]))) ids)})))

(defn- component-objects
  "The subtree objects of a component by shape id (see `component-subtree`)."
  [data component]
  (:objects (component-subtree data component)))

(defn- component-hazards
  "Invariant violations in a single side's component subtree (C1, C2, C3, C5).
   Returns a set of keywords naming the broken invariant.

   C1: a deleted component must still carry its root in `:objects`.
   C2: a live component's root must exist on its page with `:main-instance`.
   C3: the subtree must not reference an unknown parent or child.
   C5: a `:shape-ref` inside the subtree must point at a shape of the same
       component."
  [data component]
  (when (some? component)
    (let [objects (component-objects data component)
          root-id (:main-instance-id component)]
      (cond-> #{}
        (and (:deleted component)
             (not (contains? objects root-id)))
        (conj :C1)

        (and (not (:deleted component))
             (not (contains? objects root-id)))
        (conj :C2)

        (and (not (:deleted component))
             (contains? objects root-id)
             (not (true? (:main-instance (get objects root-id)))))
        (conj :C2)

        (some (fn [[id shape]]
                (or (and (vector? (:shapes shape))
                         (some #(not (contains? objects %)) (:shapes shape)))
                    ;; The main-instance root may legitimately live inside a
                    ;; variant container, whose id is outside the component's
                    ;; own subtree, so its parent is not checked here.
                    (and (not= id root-id)
                         (uuid? (:parent-id shape))
                         (not= (:parent-id shape) uuid/zero)
                         (not (contains? objects (:parent-id shape)))))
                ;; The variant container must exist on the component's page, so
                ;; the set resolves; a dangling `:variant-id` fails validation.
                (when-let [vid (:variant-id (get objects id))]
                  (not (contains? (page-objects data (:main-instance-page component)) vid))))
              objects)
        (conj :C3)

        (some (fn [[_ shape]]
                (when-let [ref (:shape-ref shape)]
                  (not (contains? objects ref))))
              objects)
        (conj :C5)))))

(defn- compare-component-objects
  "Compare one component's subtree across base, source and target by shape id.
   Returns sorted per-shape entries when the subtree changed, else nil. Each
   entry carries `:page-id` (the component's main-instance page on the source
   side) so `merge-ops` can build an `:add-obj`/`:mod-obj`/`:del-obj` op, and
   `:container` (`:page` or `:component`) naming where the shape lives.

   The main-instance root shape's file binding (`:component-file` on this
   side, and `:component-id`) differs from the target because each side has
   its own working file id, so those two keys are dropped from the root's
   comparison and `component-merge-ops` rebinds the root on apply instead of
   copying the source file id."
  [b-data s-data t-data b s t]
  (let [b-sub (component-subtree b-data b)
        s-sub (component-subtree s-data s)
        t-sub (component-subtree t-data t)
        page-id (:main-instance-page s)
        container (or (:container s-sub) (:container t-sub))
        root-id (:main-instance-id s)
        cmp-root? (fn [oid] (= oid root-id))
        project-root (fn [obj oid]
                       (if (and obj (cmp-root? oid))
                         (dissoc obj :component-file :component-id)
                         obj))
        ids   (sort-by str (into #{} (concat (keys (:objects b-sub))
                                             (keys (:objects s-sub))
                                             (keys (:objects t-sub)))))
        entries (keep (fn [oid]
                        (when-let [change (compare-object (project-root (get-in b-sub [:objects oid]) oid)
                                                          (project-root (get-in s-sub [:objects oid]) oid)
                                                          (project-root (get-in t-sub [:objects oid]) oid))]
                          (assoc change
                                 :object-id oid
                                 :page-id page-id
                                 :container container
                                 :root? (cmp-root? oid))))
                      ids)]
    (not-empty (vec entries))))

(defn- main-instance-name-changed?
  "C2 requires the main-instance root shape name to equal
   `(cpn/merge-path-item path name)`. A source that changes the component's
   `:path` or `:name` must carry the renamed root, otherwise applying the
   component change alone would leave the target invalid. A source whose root
   name is already out of sync is reported as a hazard."
  [b-data s-data s comp-id]
  (when (and (some? s) (not (:deleted s)))
    (let [root (get (component-objects s-data s) (:main-instance-id s))
          expected (cpn/merge-path-item (:path s) (:name s))
          b-comp   (get-in b-data [:components comp-id])
          name-changed? (or (not= (:name b-comp) (:name s))
                            (not= (:path b-comp) (:path s)))]
      (cond
        (nil? root) false
        (not= (:name root) expected) :hazard
        name-changed? :changed
        :else false))))

(defn- component-op
  "Classify one changed component for application. `:kind` is `source-only`
   when the source change is independent of the target, `conflict` when the
   target changed the same component differently, or `unsupported` when the
   change cannot be applied safely (variants edge cases, an undelete whose
   subtree would clash with target shapes, a source whose subtree is broken).

   Only whole-component add, soft delete and modify (fields plus subtree) are
   supported. A component that a source resurrects from a soft delete is not
   applied in this slice because the target may already hold a component with
   that id.

   A subtree shape the source touched while the target touched it differently
   is a `conflict`, not an opaque `unsupported`: the two sides genuinely
   diverged on the same data. A subtree shape that only the target touched
   (`target-only`) or a shape whose change cannot be applied (`unsupported`,
   e.g. a reordered subtree) keeps the component `unsupported`. Only
   whole-component adds, soft deletes and source-only subtree edits are
   applied. Variant metadata (`:variant-id`, `:variant-properties`) is not a
   safe merge in this slice and keeps the component `unsupported`. The native
   `:mod-component` op only carries `name`, `path` and variant fields, so a
   change to any other component field cannot be applied yet.

   An edit/add against a component the target soft-deleted is a `conflict`:
   the target deliberately removed the component, so applying source work would
   resurrect it or lose the delete. The soft-deleted target keeps its subtree
   stowed in `:objects`, so the per-shape comparison sees it unchanged and
   would otherwise mis-report a source edit as `source-only`; the delete check
   runs before the subtree check for that reason."
  [changed-keys b-data s-data t-data comp-id b s t hazards object-changes]
  (let [b-deleted (boolean (:deleted b))
        s-deleted (boolean (:deleted s))
        t-deleted (boolean (:deleted t))
        op (cond
             (nil? b)                         "added"
             (nil? s)                         "deleted"
             (and b-deleted (not s-deleted))  "undeleted"
             (and (not b-deleted) s-deleted)  "deleted"
             :else                            "modified")
        ;; `:mod-component` carries name, path, variant-id and
        ;; variant-properties. Any other changed component field makes the
        ;; modify unappliable until a later slice.
        modify-unsafe? (and (= "modified" op)
                            (some #(not (contains? #{:name :path
                                                     :variant-id
                                                     :variant-properties} %))
                                  changed-keys))
        object-kinds (set (map :kind object-changes))
        object-conflict? (contains? object-kinds "conflict")
        subtree-dirty? (boolean (some #{"conflict" "target-only" "unsupported"}
                                      object-kinds))
        ;; The source carries a real content change (a changed component field
        ;; or a changed subtree shape) that a target soft-delete would drop.
        source-changed-content? (boolean (or (seq changed-keys)
                                             (some #{"source-only" "conflict"}
                                                   object-kinds)))]
    (cond
      (seq hazards)
      "unsupported"

      ;; A concurrent add (the target already holds a live component with
      ;; this id) is a conflict, before any subtree check, because the two
      ;; sides diverge on the component's existence.
      (and (= "added" op) (some? t) (not t-deleted))
      "conflict"

      ;; The target soft-deleted the component while the source edited or
      ;; added it. Applying the source would resurrect a component the target
      ;; removed (or discard the delete), so this is a conflict, not an
      ;; `unsupported` opaque entry and never a silent `source-only` apply.
      (and t-deleted (not s-deleted) source-changed-content?)
      "conflict"

      ;; A delete the target edited is a conflict: the source delete would
      ;; silently discard target work. A target edit shows either in the
      ;; component's own fields or in a subtree shape the target touched.
      (and (= "deleted" op) (some? t) (not t-deleted)
           (or (not= (component-view t) (component-view b))
               subtree-dirty?))
      "conflict"

      ;; An undelete in this slice is not applied: the target subtree or
      ;; presence may clash with the restored one.
      (= "undeleted" op)
      "unsupported"

      modify-unsafe?
      "unsupported"

      ;; A genuine same-shape divergence is a conflict. This must be checked
      ;; before the generic `subtree-dirty?` fallback so a nested (or root)
      ;; conflicting edit is not hidden under `unsupported`.
      object-conflict?
      "conflict"

      subtree-dirty?
      "unsupported"

      :else
      "source-only")))

(defn- compare-component
  "Classify one component id across base, source and target. The root fields
   are compared with `classify-key` ignoring `:modified-at`; the subtree is
   compared with `compare-object` per shape id.

   Invariant hazards on the source or target side (C1/C2/C3/C5), a target edit
   of the same component, or an undelete are forced to `unsupported`/`conflict`
   so the whole merge stays fail closed. A source-only whole-component add,
   soft delete or modify is reported as `source-only`. Returns nil when nothing
   changed. The component id is passed explicitly because `component-view`
   removes `:id`.

   A component exists on a side when it is present and not soft-deleted.
   `:deleted` is bookkeeping, so its raw value is never a changed key; an
   existence transition is reported through `:op` (`added`, `deleted`,
   `undeleted`), so a soft delete is never mistaken for an unchanged
   component."
  [b-data s-data t-data comp-id b s t]
  (let [bv (component-view b)
        sv (component-view s)
        tv (component-view t)
        b-deleted (boolean (:deleted b))
        s-deleted (boolean (:deleted s))
        op (cond
             (nil? b)                         "added"
             (nil? s)                         "deleted"
             (and b-deleted (not s-deleted))  "undeleted"
             (and (not b-deleted) s-deleted)  "deleted"
             :else                            "modified")
        keys* (cond
                (nil? b) (into #{} (keys sv))
                (nil? s) (into #{} (keys tv))
                :else    (into #{} (concat (keys bv) (keys sv) (keys tv))))
        visibility-changed? (and (some? b) (some? s) (not= b-deleted s-deleted))
        classed (into {}
                      (comp (remove #{:deleted})
                            (map (fn [k] [k (classify-key (get bv k) (get sv k) (get tv k))]))
                            (remove (fn [[_ c]] (= c :none))))
                      (sort-by name keys*))
        changed-keys (vec (sort-by name (keys classed)))
        ;; The exact source- and target-changed field sets (unbounded), so
        ;; `component-merge-ops` can emit a field-scoped `:mod-component` and an
        ;; effective merged root name without ever guessing from a truncated
        ;; `:changed-keys`. A field is source-changed when the source differs
        ;; from base (`:source-only`, `:identical`, `:conflict`); target-changed
        ;; when the target differs from base (`:target-only`, `:identical`,
        ;; `:conflict`).
        source-fields (->> classed
                           (filter (fn [[_ c]]
                                     (contains? #{:source-only :identical :conflict} c)))
                           (map first)
                           (sort-by name)
                           vec)
        target-fields (->> classed
                           (filter (fn [[_ c]]
                                     (contains? #{:target-only :identical :conflict} c)))
                           (map first)
                           (sort-by name)
                           vec)
        object-changes (compare-component-objects b-data s-data t-data b s t)
        ;; A soft delete is applied as one `:del-component`; per-shape
        ;; comparison of a subtree that only exists so the delete can stow it
        ;; is noise in the entry. The classification still sees the raw
        ;; comparison (so a target edit of the subtree counts as a conflict).
        entry-object-changes (when-not s-deleted object-changes)
        name-state (main-instance-name-changed? b-data s-data s comp-id)
        hazards (cond-> (into (or (component-hazards s-data s) #{})
                              (or (component-hazards t-data t) #{}))
                  (= :hazard name-state) (conj :C2))
        kind (component-op changed-keys b-data s-data t-data comp-id b s t
                           hazards object-changes)]
    (cond
      (and (empty? changed-keys) (nil? object-changes)
           (not visibility-changed?))
      nil

      :else
      {:scope "component"
       :asset-id comp-id
       :kind kind
       :op op
       :changed-keys (bounded-keys changed-keys)
       ;; Unbounded source/target changed field sets so the apply step scopes
       ;; `:mod-component` to exactly the source's fields (never overwriting an
       ;; independent target-only field) and computes the effective root name.
       :source-fields source-fields
       :target-fields target-fields
       ;; The subtree shape changes the source side, so apply also renames the
       ;; main-instance root to keep C2 satisfied.
       :main-name-changed? (= :changed name-state)
       :object-changes (or entry-object-changes [])
       :invariants [:C1 :C2 :C3 :C4 :C5]
       ;; Only surface the hazard set when a hazard actually forced the
       ;; classification, so the entry does not imply a clean subtree broke.
       (when (seq hazards) :unsupported-keys) (bounded-keys hazards)})))

(defn- resolve-variant-sets
  "Enforce invariant C4: variant members that share one `:variant-id` merge
   as a unit. If any changed member of a set is `conflict` or `unsupported`,
   every changed member of that set is forced to `conflict`, so the set is
   never applied half way (the target would hold an internally inconsistent
   variant set). Entries whose source component is not a variant, or whose
   `:variant-id` is nil, are grouped alone and left untouched.

   The source component is the one that carries the merged `:variant-id`
   (a source-only add/modify reads it there; a source delete reports the
   base value), so the grouping key is read from whichever side still holds
   the component."
  [entries s-data b-data t-data]
  (let [variant-of (fn [e]
                     (let [aid (:asset-id e)]
                       (or (get-in s-data [:components aid :variant-id])
                           (get-in b-data [:components aid :variant-id])
                           (get-in t-data [:components aid :variant-id]))))
        sets (->> entries
                  (filter variant-of)
                  (group-by variant-of)
                  (vals))
        blocked? (fn [es]
                   (some #(contains? #{"conflict" "unsupported"} (:kind %)) es))]
    (reduce
     (fn [acc es]
       (if (blocked? es)
         (let [ids (into #{} (map :asset-id) es)]
           (mapv (fn [e]
                   (if (contains? ids (:asset-id e))
                     (cond-> (assoc e :kind "conflict")
                       (seq (:invariants e))
                       (assoc :invariants
                              (conj (vec (remove #{:C4} (:invariants e))) :C4)))
                     e))
                 acc))
         acc))
     (vec entries)
     sets)))

(defn- compare-components
  "Compare each component id across base, source and target. Emits one
   `scope \"component\"` entry per changed component, then applies the C4
   variant-set rule (`resolve-variant-sets`). When every changed component is
   applied safely (`source-only`) the opaque `:components` file entry is
   superseded (see `compare-file-data`); otherwise the component entries keep
   `:unsupported`/`:conflict` and the merge stays fail closed."
  [b-data s-data t-data]
  (let [b-map (or (:components b-data) {})
        s-map (or (:components s-data) {})
        t-map (or (:components t-data) {})
        ids   (sort-by str (into #{} (concat (keys b-map) (keys s-map) (keys t-map))))
        entries (keep (fn [cid]
                        (compare-component b-data s-data t-data cid
                                           (get b-map cid)
                                           (get s-map cid)
                                           (get t-map cid)))
                      ids)]
    (resolve-variant-sets entries s-data b-data t-data)))

;; --- Tokens (P0-018B1-D identity classification, P0-018B1-E apply)
;;
;; The `:tokens-lib` file-data value is a single `TokensLib` object, but the
;; change log edits it with part-level ops (`:set-token`, `:set-token-set`,
;; `:set-token-theme`, `:set-tokens-status`). The preview decomposes the
;; library by identity (`set-id`, `(set-id, token-id)`, `theme-id`) so each
;; source-only change can be applied without rewriting the rest of the library.
;;
;; Identity follows the contract: a token is `(set-id, token-id)`, a set is
;; `set-id`, a theme is `theme-id` (the hidden `uuid/zero` structural theme is
;; never compared), and `:tokens-status` is compared whole. Stage E then
;; upgrades a source-only token entry to applyable only when the resulting
;; library keeps token invariants D1-D3; otherwise the entry stays
;; `:unsupported` (see `token-d-check`). `:tokens-source` (library linkage) and
;; structural set ops (`:rename-token-set-group`, `:move-token-set`) stay in
;; `opaque-library-keys` and fail closed.

(def ^:private token-bookkeeping-keys
  "Token and set attributes that are bookkeeping, not content. `:modified-at`
   changes on any meaningful edit."
  #{:modified-at})

(defn- tokens-lib-of
  "The TokensLib held by a file-data map, or nil. `:tokens-lib` is present
   only when the file owns its tokens; an external `:tokens-source` leaves it
   nil and is handled fail closed elsewhere."
  [data]
  (let [lib (:tokens-lib data)]
    (when (instance? app.common.types.tokens_lib.TokensLib lib)
      lib)))

(defn- token-set-view
  "The content fields of a token set, without bookkeeping. Tokens inside the
   set are compared one by one by `(set-id, token-id)`."
  [token-set]
  (when token-set
    (-> token-set datafy (dissoc :modified-at :tokens))))

(defn- token-view
  "The content fields of a single token, without bookkeeping."
  [token]
  (when token
    (apply dissoc (datafy token) token-bookkeeping-keys)))

(defn- token-theme-view
  "The content fields of a token theme, without bookkeeping. The hidden theme
   (`uuid/zero`) is structural and never compared."
  [theme]
  (when (and theme (not= uuid/zero (:id theme)))
    (apply dissoc (datafy theme) token-bookkeeping-keys)))

(defn- tokens-status-view
  "A comparable view of `:tokens-status`, or nil when absent."
  [data]
  (some-> (:tokens-status data) datafy))

(defn- token-index
  "Index a TokensLib by identity: `{:sets {set-id set} :themes {theme-id theme}
   :tokens {[set-id token-id] token} :set-tokens {set-id [token-id ...]}}`.
   Returns an empty index for a nil library."
  [lib]
  (if (nil? lib)
    {:sets {} :themes {} :tokens {} :set-tokens {}}
    (let [sets (ctob/get-sets lib)
          themes (ctob/get-themes lib)]
      (reduce
       (fn [idx set]
         (let [sid (ctob/get-id set)
               toks (vals (ctob/get-tokens lib sid))]
           (-> idx
               (assoc-in [:sets sid] set)
               (assoc-in [:set-tokens sid] (mapv ctob/get-id toks))
               (update :tokens into (map (fn [t] [[sid (ctob/get-id t)] t]) toks)))))
       (-> {:sets {} :themes {} :tokens {} :set-tokens {}}
           (assoc :themes (into {} (map (fn [th] [(ctob/get-id th) th])) themes)))
       sets))))

(defn- token-entry
  "A `scope \"token\"` change entry for one token by `(set-id, token-id)`."
  [set-id token-id change]
  (merge {:scope "token" :set-id set-id :token-id token-id} change))

(defn- compare-token-sets
  "Compare sets by `set-id`. A set add/edit/delete is content; tokens inside
   are compared separately so a set change does not hide token changes."
  [b s t]
  (let [ids (sort-by str (into #{} (concat (keys (:sets b)) (keys (:sets s)) (keys (:sets t)))))]
    (keep (fn [sid]
            (let [e (compare-library-asset "token-set" sid
                                           (token-set-view (get (:sets b) sid))
                                           (token-set-view (get (:sets s) sid))
                                           (token-set-view (get (:sets t) sid)))]
              (when e (assoc e :set-id sid))))
          ids)))

(defn- compare-tokens
  "Compare tokens by `(set-id, token-id)`. Identity is the pair, so a token
   keeps its identity when its name or value changes."
  [b s t]
  (let [ids (sort-by str (into #{} (concat (keys (:tokens b)) (keys (:tokens s)) (keys (:tokens t)))))]
    (keep (fn [[sid tid :as k]]
            (let [e (compare-library-asset "token" tid
                                           (token-view (get (:tokens b) k))
                                           (token-view (get (:tokens s) k))
                                           (token-view (get (:tokens t) k)))]
              (when e (token-entry sid tid e))))
          ids)))

(defn- compare-token-themes
  "Compare themes by `theme-id`. The hidden theme is structural and skipped."
  [b s t]
  (let [ids (sort-by str (into #{} (concat (keys (:themes b)) (keys (:themes s)) (keys (:themes t)))))]
    (keep (fn [tid]
            (let [e (compare-library-asset "token-theme" tid
                                           (token-theme-view (get (:themes b) tid))
                                           (token-theme-view (get (:themes s) tid))
                                           (token-theme-view (get (:themes t) tid)))]
              (when e (assoc e :theme-id tid))))
          ids)))

(defn- compare-tokens-status
  "Compare `:tokens-status` as one value, since a status change is a single
   set of active ids."
  [b-data s-data t-data]
  (let [e (compare-library-asset "tokens-status" :tokens-status
                                 (tokens-status-view b-data)
                                 (tokens-status-view s-data)
                                 (tokens-status-view t-data))]
    (when e [e])))

;; --- Token invariant checks (D1-D3)
;;
;; A source-only token entry can be applied only when the merged library keeps
;; the token invariants. Each check walks the *target* library (the one the op
;; edits) and reports a human hint when applying the source change would leave a
;; dangling reference or a dangling status. When a check fires, every source-only
;; token entry stays `:unsupported`, so the merge fails closed as one unit rather
;; than half-applying the library.

(defn- target-set-tokens
  "Every token currently in the target set `set-id`, in the target index."
  [t-idx set-id]
  (keep #(get (:tokens t-idx) [set-id %]) (get (:set-tokens t-idx) set-id)))

(defn- theme-references-set?
  "True when `theme` enables the set named `set-name`."
  [theme set-name]
  (contains? (set (:sets theme)) set-name))

(defn- applied?
  "True when the merge applies this entry to the target: its source side wins
   (`source-only` or `compatible`). `target-only` and `identical` entries do
   not change the target, so they never count as touched."
  [c]
  (contains? #{"source-only" "compatible"} (:kind c)))

(defn- d1-check
  "D1: a source-only token rename or delete must not leave an untouched target
   token in the same set referencing the old name. Tokens this merge also
   touches are reconcilable in the same batch (the native `:set-token` merge
   keeps a `{old}` reference to a renamed token), so they are excluded."
  [s-idx t-idx changes]
  (let [touched-token  (into #{} (comp (filter applied?)
                                       (filter #(= "token" (:scope %)))
                                       (map (juxt :set-id :token-id)))
                             changes)]
    (keep (fn [c]
            (when (= "token" (:scope c))
              (let [set-id   (:set-id c)
                    token-id (:token-id c)
                    t-tok    (get (:tokens t-idx) [set-id token-id])
                    s-tok    (get (:tokens s-idx) [set-id token-id])
                    old-name (:name t-tok)
                    rename?  (and (= "modified" (:op c))
                                  (not= old-name (:name s-tok)))
                    delete?  (= "deleted" (:op c))]
                (when (and t-tok old-name (or rename? delete?))
                  (some (fn [other]
                          (when (and (not= token-id (:id other))
                                     (not (contains? touched-token [set-id (:id other)]))
                                     (cto/references-token? (:value other) old-name))
                            {:reason :d1-token-reference
                             :detail (str "token " (:name other)
                                          " still references " old-name)}))
                        (target-set-tokens t-idx set-id))))))
          changes)))

(defn- d2-check
  "D2: a source-only set rename or delete must not leave an untouched target
   theme enabling the old set name. The hidden theme is structural and skipped."
  [s-idx t-idx changes]
  (let [touched-theme (into #{} (comp (filter applied?)
                                      (filter #(= "token-theme" (:scope %)))
                                      (map :theme-id))
                            changes)]
    (keep (fn [c]
            (when (= "token-set" (:scope c))
              (let [set-id  (:set-id c)
                    t-set   (get (:sets t-idx) set-id)
                    s-set   (get (:sets s-idx) set-id)
                    ;; `TokenSet` is a deftype without `ILookup`, so read the
                    ;; name through `get-name`, not a keyword lookup.
                    old-nm  (some-> t-set ctob/get-name)
                    rename? (and (= "modified" (:op c))
                                 (not= old-nm (some-> s-set ctob/get-name)))
                    delete? (= "deleted" (:op c))]
                (when (and t-set old-nm (or rename? delete?))
                  (some (fn [[theme-id theme]]
                          (when (and (not (contains? touched-theme theme-id))
                                     (theme-references-set? theme old-nm))
                            {:reason :d2-set-reference
                             :detail (str "theme " (ctob/get-name theme)
                                          " still uses set " old-nm)}))
                        (:themes t-idx))))))
          changes)))

(defn- d3-check
  "D3: a source-only set or theme delete must not leave the id active in the
   target `:tokens-status`, unless the same merge also changes the status."
  [t-data changes]
  (let [status-changed? (some #(= "tokens-status" (:scope %)) changes)
        active-themes   (when-let [st (:tokens-status t-data)]
                          (ctos/get-active-theme-ids st))
        active-sets     (when-let [st (:tokens-status t-data)]
                          (ctos/get-active-set-ids st))]
    (when-not status-changed?
      (keep (fn [c]
              (let [delete? (= "deleted" (:op c))]
                (cond
                  (and delete? (= "token-set" (:scope c))
                       (contains? active-sets (:set-id c)))
                  {:reason :d3-set-status
                   :detail "deleted set is still active in tokens-status"}

                  (and delete? (= "token-theme" (:scope c))
                       (contains? active-themes (:theme-id c)))
                  {:reason :d3-theme-status
                   :detail "deleted theme is still active in tokens-status"})))
            changes))))

(defn- index-set-names
  "The set of set names held by an index."
  [idx]
  (into #{} (keep (fn [[_ s]] (some-> s ctob/get-name)) (:sets idx))))

(defn- index-token-names
  "The set of token names held by an index, across all sets."
  [idx]
  (into #{} (keep :name (vals (:tokens idx)))))

(defn- effective-set-names
  "The set names the merged library will hold: target set names, minus the sets
   the source deletes, plus the sets the source adds or renames (source-only
   applied entries)."
  [s-idx t-idx entries]
  (reduce (fn [names c]
            (if (and (= "token-set" (:scope c)) (applied? c))
              (case (:op c)
                "added"    (conj names (some-> (get (:sets s-idx) (:set-id c)) ctob/get-name))
                "modified" (-> names
                               (disj (some-> (get (:sets t-idx) (:set-id c)) ctob/get-name))
                               (conj (some-> (get (:sets s-idx) (:set-id c)) ctob/get-name)))
                "deleted"  (disj names (some-> (get (:sets t-idx) (:set-id c)) ctob/get-name))
                names)
              names))
          (index-set-names t-idx)
          entries))

(defn- effective-token-names
  "The token names the merged library will hold: target token names, minus the
   tokens the source deletes, plus the tokens the source adds or renames."
  [s-idx t-idx entries]
  (reduce (fn [names c]
            (let [k [(:set-id c) (:token-id c)]]
              (if (and (= "token" (:scope c)) (applied? c))
                (let [old-name (:name (get (:tokens t-idx) k))
                      new-name (:name (get (:tokens s-idx) k))]
                  (case (:op c)
                    "added"    (conj names new-name)
                    "modified" (-> names (disj old-name) (conj new-name))
                    "deleted"  (disj names old-name)
                    names))
                names)))
          (index-token-names t-idx)
          entries))

(defn- d4-check
  "D4 plus added-item referential integrity. The original D1/D2 checks only cover
   a rename/delete of an existing target token/set; a newly added (or edited)
   source token whose value references a missing token name, or a newly added
   (or edited) theme that enables a missing set name, would otherwise slip
   through as `source-only` and land a dangling reference on the target. This
   validates every source-applied token and theme against the effective merged
   library: all references must resolve.

   The check is scoped to entries the merge applies (`source-only`/`compatible`)
   so a target-only or conflicting change of the same library is untouched."
  [s-idx t-idx entries]
  (let [token-names (effective-token-names s-idx t-idx entries)
        set-names   (effective-set-names s-idx t-idx entries)]
    (or
     (first
      (keep (fn [c]
              (when (and (= "token" (:scope c)) (applied? c))
                (let [s-tok  (get (:tokens s-idx) [(:set-id c) (:token-id c)])
                      value  (:value s-tok)
                      refs   (cto/find-token-value-references value)
                      missing (remove token-names refs)]
                  (when (seq missing)
                    {:reason :d4-token-reference
                     :detail (str "token " (:name s-tok)
                                  " references missing token "
                                  (first missing))}))))
            entries))
     (first
      (keep (fn [c]
              (when (and (= "token-theme" (:scope c)) (applied? c)
                         (not= "deleted" (:op c)))
                (let [s-theme (get (:themes s-idx) (:theme-id c))
                      missing (remove set-names (:sets s-theme))]
                  (when (seq missing)
                    {:reason :d4-theme-membership
                     :detail (str "theme " (ctob/get-name s-theme)
                                  " enables missing set " (first missing))}))))
            entries)))))

(defn- token-d-check
  "Return the first invariant violation that applying the source-only token
   entries would cause, or nil when the merged library is safe."
  [b-data s-data t-data entries]
  (let [b-idx (token-index (tokens-lib-of b-data))
        s-idx (token-index (tokens-lib-of s-data))
        t-idx (token-index (tokens-lib-of t-data))
        entries (vec entries)]
    (or (first (d1-check s-idx t-idx entries))
        (first (d2-check s-idx t-idx entries))
        (first (d3-check t-data entries))
        (d4-check s-idx t-idx entries))))

(defn- compare-tokens-lib
  "Decompose `:tokens-lib` into per-set, per-token, per-theme and status
   entries. A source-only entry is applyable (keeps its `:source-only` kind)
   only when applying every source-only token entry keeps the D1-D3 invariants;
   otherwise the whole set of source-only entries is downgraded to
   `:unsupported`, so approval fails closed and never half-applies the library.
   `conflict`/`target-only`/`identical` entries keep their classification.

   A source change to `:tokens-source` (library linkage) or a structural set
   op (`:rename-token-set-group`, `:move-token-set`, `:move-token-set-group`)
   is held back elsewhere: `:tokens-source` stays in `opaque-library-keys`, and
   the set view compares identity-stable fields, so a set *move* (same id, new
   path) shows as a set modify."
  [b-data s-data t-data]
  (let [b-idx (token-index (tokens-lib-of b-data))
        s-idx (token-index (tokens-lib-of s-data))
        t-idx (token-index (tokens-lib-of t-data))
        entries (vec (concat (compare-token-sets b-idx s-idx t-idx)
                             (compare-tokens b-idx s-idx t-idx)
                             (compare-token-themes b-idx s-idx t-idx)
                             (compare-tokens-status b-data s-data t-data)))
        violation (token-d-check b-data s-data t-data entries)]
    (if violation
      (mapv #(if (= "source-only" (:kind %))
               (assoc % :kind "unsupported" :reason (:reason violation))
               %)
            entries)
      entries)))

(defn- token-entries-actionable?
  "True when there is at least one token entry and every one is appliable, so
   the preview can drop the opaque `:tokens-lib`/`:tokens-status` file entries
   and `token-merge-ops` can apply the changes."
  [entries]
  (boolean (and (seq entries)
                (every? #(= "source-only" (:kind %)) entries))))

(defn- compute-preview
  [b-data s-data t-data]
  (let [b-pages (:pages-index b-data)
        s-pages (:pages-index s-data)
        t-pages (:pages-index t-data)
        component-changes (compare-components b-data s-data t-data)
        token-changes     (compare-tokens-lib b-data s-data t-data)
        ;; An opaque entry is superseded when a richer classifier covers every
        ;; change in it. Components and tokens are fully decomposed when their
        ;; entries are appliable; otherwise the decomposed entries stay
        ;; `:unsupported` and still itemize the change, while the opaque file
        ;; entry is dropped because the itemized entry already fails closed.
        superseded-keys (cond-> #{}
                          ;; Any per-component entry (source-only, conflict or
                          ;; unsupported) is the authoritative classification,
                          ;; so the opaque `:components` file entry is dropped.
                          ;; Keeping it would add a redundant `:unsupported` that
                          ;; inflates the summary and hides a genuine `conflict`
                          ;; behind the generic opaque entry.
                          (seq component-changes)
                          (conj :components)

                          (seq token-changes)
                          (into [:tokens-lib :tokens-status]))
        page-ids (sort-by str (into #{} (concat (keys b-pages)
                                                (keys s-pages)
                                                (keys t-pages))))
        changes (concat
                 (compare-file-data b-data s-data t-data superseded-keys)
                 (compare-library b-data s-data t-data)
                 component-changes
                 token-changes
                 (mapcat (fn [pid]
                           (compare-page pid
                                         (get b-pages pid)
                                         (get s-pages pid)
                                         (get t-pages pid)))
                         page-ids)
                 (mapcat (fn [pid]
                           (compare-page-objects pid
                                                 (get b-pages pid)
                                                 (get s-pages pid)
                                                 (get t-pages pid)))
                         page-ids))
        sorted (sort-by (juxt :scope
                              #(str (:page-id %))
                              #(str (:object-id %))
                              #(str (:asset-id %))
                              #(str (:key %))
                              #(str (:set-id %))
                              #(str (:token-id %))
                              #(str (:theme-id %))
                              :kind)
                        changes)
        total (count sorted)
        summary (reduce (fn [m c] (update m (keyword (:kind c)) (fnil inc 0)))
                        {}
                        sorted)]
    {:summary summary
     :changes (vec (take max-change-entries sorted))
     ;; A bounded key list means the entry carried more keys than the
     ;; response can show, so the preview is not a complete plan.
     :truncated? (or (> total max-change-entries)
                     (boolean (some keys-truncated? sorted)))}))

(defn- sha256-hex
  [s]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")]
    (apply str (map #(format "%02x" (bit-and % 0xff))
                    (.digest md (.getBytes ^String s "UTF-8"))))))

(defn- preview-digest
  "A stable digest over the exact preview context the client must resubmit.
   It covers the compared branches, revisions, merge base and the sorted
   change entries, so a different plan or a newer revision yields a new
   digest."
  [result]
  (sha256-hex
   (pr-str
    [(str (:status result))
     (str (:source-branch-id result))
     (str (:target-branch-id result))
     (str (:source-file-id result))
     (str (:target-file-id result))
     (str (:source-revn result))
     (str (:target-revn result))
     (str (:base-revn result))
     (str (:merge-base-snapshot-id result))
     (str (:base-kind result))
     (str (:merge-history-id result))
     (str (:common-ancestor-branch-id result))
     (str (:fork-branch-id result))
     (into (sorted-map) (:summary result))
     (mapv (fn [c] (into (sorted-map) c)) (:changes result))
     (boolean (:truncated? result))])))

(defn- finalize-preview
  [result]
  (if (= "ok" (:status result))
    (assoc result :digest (preview-digest result))
    result))

(defn preview-result
  "Compute the authoritative preview result for two branches. Read-only and
   permission checked: a caller without read access on both branches gets
   not-found. The preview command and the merge command both use it, so the
   merge recomputes the exact plan it is about to apply."
  [cfg conn profile-id source-branch-id target-branch-id]
  (let [s    (db/exec-one! conn [sql:get-branch-state source-branch-id])
        t    (db/exec-one! conn [sql:get-branch-state target-branch-id])
        base {:source-branch-id source-branch-id
              :target-branch-id target-branch-id}]
    (cond
      (or (nil? s) (nil? t)
          (some? (:source-deleted-at s))
          (some? (:working-deleted-at s))
          (some? (:source-deleted-at t))
          (some? (:working-deleted-at t)))
      (not-found!)

      (not (and (files/has-read-permissions? cfg profile-id (:file-id s))
                (files/has-read-permissions? cfg profile-id (:file-id t))))
      (not-found!)

      (or (not= "active" (:status s))
          (not= "active" (:status t)))
      (assoc base :status "inactive"
             :inactive-branch-id (if (not= "active" (:status s)) (:id s) (:id t)))

      (= (:id s) (:id t))
      (assoc base :status "same-branch")

      (not= (:file-id s) (:file-id t))
      (assoc base :status "unrelated")

      :else
      (let [chain-s  (ancestry-chain conn s)
            chain-t  (ancestry-chain conn t)
            ancestor (common-ancestor chain-s chain-t)]
        (if (nil? ancestor)
          (assoc base :status "unrelated")
          (let [fork  (select-fork chain-s chain-t ancestor)
                dbase (load-durable-base cfg conn ancestor fork s t)]
            (cond
              (= "unsafe-base" (:blocked dbase))
              (assoc base
                     :status "unsafe-base"
                     :common-ancestor-branch-id (:id ancestor)
                     :fork-branch-id (:id fork))

              (nil? dbase)
              (assoc base
                     :status "missing-history"
                     :common-ancestor-branch-id (:id ancestor)
                     :fork-branch-id (:id fork)
                     :merge-base-snapshot-id (:source-snapshot-id fork))

              :else
              (let [s-file  (bfc/get-file cfg (:branch-file-id s)
                                          :migrate? false
                                          :realize? true)
                    t-file  (bfc/get-file cfg (:branch-file-id t)
                                          :migrate? false
                                          :realize? true)
                    preview (compute-preview (:data (:base-file dbase))
                                             (:data s-file)
                                             (:data t-file))]
                (finalize-preview
                 (merge base
                        {:status "ok"
                         :source-file-id (:branch-file-id s)
                         :target-file-id (:branch-file-id t)
                         :source-revn (:revn s-file)
                         :target-revn (:revn t-file)
                         :base-revn (:base-revn dbase)
                         :base-kind (:kind dbase)
                         :merge-history-id (:history-id dbase)
                         :merge-base-file-id (:base-file-id dbase)
                         :merge-base-snapshot-id (:base-snapshot-id dbase)
                         :common-ancestor-branch-id (:id ancestor)
                         :fork-branch-id (:id fork)}
                        preview))))))))))

(defn get-pair-context
  "Read-only identity of the current merge base of a branch pair, without
   decoding file content. The Review domain uses it to detect a stale
   approval cheaply: an approval pins these exact values, so any difference
   means the reviewed comparison no longer exists.

   Returns nil when either branch row is missing, otherwise a map with the
   branch statuses, working files, current revisions and the resolved base
   identity (`:base-status` is `\"ok\"`, `\"unsafe-base\"` or
   `\"missing-history\"`)."
  [conn source-branch-id target-branch-id]
  (let [s (get-branch-state conn source-branch-id)
        t (get-branch-state conn target-branch-id)]
    (when (and s t)
      (let [base {:source-status (:status s)
                  :target-status (:status t)
                  :source-working-file-id (:branch-file-id s)
                  :target-working-file-id (:branch-file-id t)
                  :source-revn (:working-revn s)
                  :target-revn (:working-revn t)}]
        (if (or (not= "active" (:status s))
                (not= "active" (:status t))
                (some? (:source-deleted-at s))
                (some? (:working-deleted-at s))
                (some? (:source-deleted-at t))
                (some? (:working-deleted-at t))
                (not= (:file-id s) (:file-id t))
                (= (:id s) (:id t)))
          base
          (let [chain-s  (ancestry-chain conn s)
                chain-t  (ancestry-chain conn t)
                ancestor (common-ancestor chain-s chain-t)]
            (if (nil? ancestor)
              (assoc base :base-status "unrelated")
              (let [fork    (select-fork chain-s chain-t ancestor)
                    history (latest-pair-merge conn (:file-id s) (:id s) (:id t))]
                (cond
                  history
                  (assoc base
                         :base-status "ok"
                         :base-kind "merge"
                         :base-revn (:source-revn history)
                         :merge-history-id (:id history)
                         :base-snapshot-id (:checkpoint-snapshot-id history))

                  (and (pos? (branch-merge-count conn (:file-id s) (:id s)))
                       (pos? (branch-merge-count conn (:file-id s) (:id t))))
                  (assoc base :base-status "unsafe-base")

                  (not (fork-content-available? conn ancestor fork))
                  (assoc base :base-status "missing-history")

                  :else
                  (assoc base
                         :base-status "ok"
                         :base-kind "fork"
                         :base-revn (:source-revn fork)
                         :merge-history-id nil
                         :base-snapshot-id (:source-snapshot-id fork)))))))))))

(def ^:private schema:merge-preview
  [:map {:title "get-logos-branch-merge-preview" :closed true}
   [:source-branch-id ::sm/uuid]
   [:target-branch-id ::sm/uuid]])

(def ^:private schema:merge-preview-result
  [:map {:title "LogosBranchMergePreview"}
   [:status [:enum "ok" "same-branch" "unrelated" "missing-history"
             "inactive" "unavailable"]]
   [:source-branch-id ::sm/uuid]
   [:target-branch-id ::sm/uuid]
   [:source-file-id {:optional true} [:maybe ::sm/uuid]]
   [:target-file-id {:optional true} [:maybe ::sm/uuid]]
   [:source-revn {:optional true} [:maybe ::sm/int]]
   [:target-revn {:optional true} [:maybe ::sm/int]]
   [:base-revn {:optional true} [:maybe ::sm/int]]
   [:base-kind {:optional true} [:enum "fork" "merge"]]
   [:merge-history-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-base-snapshot-id {:optional true} [:maybe ::sm/uuid]]
   [:common-ancestor-branch-id {:optional true} [:maybe ::sm/uuid]]
   [:fork-branch-id {:optional true} [:maybe ::sm/uuid]]
   [:inactive-branch-id {:optional true} [:maybe ::sm/uuid]]
   [:summary {:optional true} [:map-of :keyword ::sm/int]]
   [:changes {:optional true} [:vector ::sm/any]]
   [:truncated? {:optional true} :boolean]
   [:digest {:optional true} [:maybe ::sm/text]]])

(sv/defmethod ::get-logos-branch-merge-preview
  "Compute a deterministic, read-only three-way comparison of two related
  branches against their durable merge base. It never writes File, Branch,
  Snapshot, Library or Media rows. A caller without read access on both
  branches gets not-found, so the command cannot probe branch existence."
  {::doc/added "2.19"
   ::sm/params schema:merge-preview
   ::sm/result schema:merge-preview-result}
  [cfg {:keys [::rpc/profile-id source-branch-id target-branch-id]}]
  (assert-feature-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (preview-result cfg conn profile-id source-branch-id target-branch-id))))

;; --- Command: Merge apply (P0-012D)

(def ^:private schema:merge-branch
  [:map {:title "merge-logos-branch" :closed true}
   [:source-branch-id ::sm/uuid]
   [:target-branch-id ::sm/uuid]
   [:source-revn ::sm/int]
   [:target-revn ::sm/int]
   [:base-revn ::sm/int]
   [:preview-digest ::sm/text]])

(def ^:private schema:merge-result
  [:map {:title "LogosBranchMerge"}
   [:status [:enum "ok" "no-op"]]
   [:kind {:optional true} [:enum "content" "no-op"]]
   [:merge-id ::sm/uuid]
   [:source-branch-id ::sm/uuid]
   [:target-branch-id ::sm/uuid]
   [:source-file-id ::sm/uuid]
   [:target-file-id ::sm/uuid]
   [:source-revn ::sm/int]
   [:target-revn ::sm/int]
   [:base-revn ::sm/int]
   [:base-kind [:enum "fork" "merge"]]
   [:merge-history-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-base-snapshot-id ::sm/uuid]
   [:new-target-revn ::sm/int]
   [:applied [:map-of :keyword ::sm/int]]
   [:checkpoint-snapshot-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-snapshot-id {:optional true} [:maybe ::sm/uuid]]])

(defn- merge-failure!
  [code hint & {:as extra}]
  (ex/raise :type :validation
            :code code
            :hint hint
            :context (not-empty extra)))

(defn- object-at
  [data page-id object-id]
  (get-in data [:pages-index page-id :objects object-id]))

(defn- page-at
  [data page-id]
  (get-in data [:pages-index page-id]))

(defn- object-depth
  "Number of parent hops from `oid` to the page root, used to add ancestors
   before descendants."
  [objects oid]
  (loop [id oid n 0]
    (let [obj (get objects id)]
      (if (or (nil? obj) (= id uuid/zero) (>= n 10000))
        n
        (recur (:parent-id obj) (inc n))))))

(defn- source-changed-keys
  "The keys a change entry reports that actually differ between base and
   source. Compatible entries list both sides' keys; only the source side is
   applied to the target."
  [b s changed-keys]
  (filterv (fn [k] (not= (get b k) (get s k))) changed-keys))

(defn- library-merge-ops
  "Translate source-only library asset changes into native library change
   ops. Only entries whose source side is the winner (`source-only` or
   `compatible`) are applied; identical and target-only entries are no-ops.
   Conflicts and unsupported entries never reach here because the caller
   rejects a preview that carries them. `s-data` is the source file data, so
   each op carries the exact source asset value."
  [s-data changes]
  (let [asset-map {:color      :colors
                   :typography :typographies}]
    (into []
          (keep
           (fn [c]
             (let [scope  (keyword (:scope c))
                   aid    (:asset-id c)
                   op     (:op c)
                   winner? (contains? #{"source-only" "compatible"} (:kind c))
                   asset  (get-in s-data [(asset-map scope) aid])]
               (cond
                 (and winner? (= "added" op))
                 (case scope
                   :color      {:type :add-color :color asset}
                   :typography {:type :add-typography :typography asset})

                 (and winner? (= "modified" op))
                 (case scope
                   :color      {:type :mod-color :color asset}
                   :typography {:type :mod-typography :typography asset})

                 (and (= "source-only" (:kind c)) (= "deleted" op))
                 (case scope
                   :color      {:type :del-color :id aid}
                   :typography {:type :del-typography :id aid})

                 :else nil)))
           changes))))

;; --- Token apply (P0-018B1-E)
;;
;; `token-merge-ops` turns appliable source-only token entries into native
;; part-level token ops. Every op reads its value from `s-data`, the source
;; file data, so the target library receives the exact source content. A
;; `:set-token-set` op replaces the whole set, so it always resends the source
;; set's `:tokens` map, and it is emitted before the set's token ops so a
;; `:set-token` never targets a missing set. Status is applied last.

(defn- source-token-attrs
  "The source token's schema attributes, without bookkeeping."
  [s-data set-id token-id]
  (when-let [tok (some-> (tokens-lib-of s-data)
                         (ctob/get-token set-id token-id))]
    (dissoc (datafy tok) :modified-at)))

(defn- source-token-set-attrs
  "The source set's full attributes, including its name-keyed `:tokens` map, so
   a replacing `:set-token-set` op reproduces the source set exactly."
  [s-data set-id]
  (when-let [tset (some-> (tokens-lib-of s-data)
                          (ctob/get-set set-id))]
    (dissoc (datafy tset) :modified-at)))

(defn- source-token-theme-attrs
  "The source theme's attributes, without bookkeeping."
  [s-data theme-id]
  (when-let [theme (some-> (tokens-lib-of s-data)
                           (ctob/get-theme theme-id))]
    (dissoc (datafy theme) :modified-at)))

(defn- token-merge-ops
  "Translate appliable token entries into native token change ops.

   - token-set added/modified: `:set-token-set` with the source set attrs
     (including `:tokens`). token-set deleted: `:set-token-set` with nil attrs.
   - token added/modified: `:set-token` with the source token attrs.
     token deleted: `:set-token` with nil attrs.
   - token-theme added/modified: `:set-token-theme` with the source attrs.
     token-theme deleted: `:set-token-theme` with nil attrs.
   - tokens-status: `:set-tokens-status` with the source active ids.

   Only `source-only` entries are applied; a preview carrying any other token
   entry is rejected before this runs. The result is ordered: sets (so a new
   set exists before its tokens), then tokens, then themes, then status."
  [s-data changes]
  (let [set-ops
        (for [c changes
              :when (and (= "token-set" (:scope c))
                         (= "source-only" (:kind c)))
              :let [sid (:set-id c)]]
          {:type :set-token-set
           :id sid
           :attrs (when (not= "deleted" (:op c))
                    (source-token-set-attrs s-data sid))})
        tok-ops
        (for [c changes
              :when (and (= "token" (:scope c))
                         (= "source-only" (:kind c)))
              :let [sid (:set-id c) tid (:token-id c)]]
          {:type :set-token
           :set-id sid
           :token-id tid
           :attrs (when (not= "deleted" (:op c))
                    (source-token-attrs s-data sid tid))})
        theme-ops
        (for [c changes
              :when (and (= "token-theme" (:scope c))
                         (= "source-only" (:kind c)))
              :let [tid (:theme-id c)]]
          {:type :set-token-theme
           :id tid
           :attrs (when (not= "deleted" (:op c))
                    (source-token-theme-attrs s-data tid))})
        status-ops
        (for [c changes
              :when (and (= "tokens-status" (:scope c))
                         (= "source-only" (:kind c)))
              :let [st (:tokens-status s-data)]]
          {:type :set-tokens-status
           :theme-ids (if st (ctos/get-active-theme-ids st) #{})
           :set-ids   (if st (ctos/get-active-set-ids st) #{})})]
    (vec (concat set-ops tok-ops theme-ops status-ops))))

(defn- subtree-id-ordering
  "Comparator that orders a component's subtree change entries by ancestor
   depth (root first), so an `:add-obj` never precedes its parent. It reads
   depth from the source container objects, then falls back to the entry's
   own object id for a stable tie-break."
  [s-data]
  (fn [c]
    [(object-depth (page-objects s-data (:page-id c)) (:object-id c))
     (str (:object-id c))]))

(defn- component-object-id
  "Resolve one subtree object by id for either container: `:page` reads the
   page objects, `:component` reads the component's own `:objects`."
  [data container comp-id page-id object-id]
  (if (= :component container)
    (get-in data [:components comp-id :objects object-id])
    (object-at data page-id object-id)))

(defn- component-subtree-ops
  "Native ops for the source-side subtree changes of one component entry.

   A modified shape is applied with `:mod-obj` `:set` per changed attribute
   (only the source-changed keys), an added shape with `:add-obj` (ancestors
   first), a deleted shape with `:del-obj`. Shapes that live in a soft-deleted
   component's own `:objects` (a `:container :component` entry) are not
   produced by the entries Stage B applies, because a source-only whole
   component add/modify always reads its subtree from the page.

   Only `source-only`/`identical` shape entries are emitted: `component-op`
   rejects a component whose subtree has a `target-only`/`conflict` shape, so
   such a shape never reaches here.

   The root's `:mod-obj` is skipped on a modified component because the
   root's only applied attribute is its name (`path / name`), which
   `component-merge-ops` emits as a dedicated rename op. The root is still
   emitted on add so its `:add-obj` installs the whole shape."
  [b-data s-data c]
  (let [aid (:asset-id c)
        op (:op c)
        obj-changes (sort-by (subtree-id-ordering s-data)
                             (:object-changes c))]
    (mapcat
     (fn [oc]
       (let [oid      (:object-id oc)
             pid      (:page-id oc)
             cont     (:container oc)
             b-obj    (component-object-id b-data cont aid pid oid)
             s-obj    (component-object-id s-data cont aid pid oid)
             kinds    (contains? #{"source-only" "identical"} (:kind oc))
             skip?    (and (= "modified" op)
                           (:root? oc)
                           (= "modified" (:op oc)))]
         (when (and kinds (not skip?))
           (case (:op oc)
             "added"
             (when s-obj
               [{:type :add-obj
                 :id oid
                 :page-id pid
                 :frame-id (:frame-id s-obj)
                 :parent-id (:parent-id s-obj)
                 :obj s-obj}])

             "modified"
             (when (and b-obj s-obj)
               (let [ks (source-changed-keys b-obj s-obj (:changed-keys oc))]
                 (when (seq ks)
                   [{:type :mod-obj
                     :id oid
                     :page-id pid
                     :operations (mapv (fn [k]
                                         {:type :set :attr k :val (get s-obj k)})
                                       ks)}])))

             "deleted"
             [{:type :del-obj :id oid :page-id pid}]

             nil))))
     obj-changes)))

(defn- merged-component-field
  "The effective merged value of one component field: the source value when the
   source changed it, else the target value when the target changed it, else
   the base value. A field the source did not change keeps the target's value,
   so an independent target-only edit is preserved."
  [b-comp s-comp t-comp k source-fields]
  (if (some #{k} source-fields)
    (get s-comp k)
    (get t-comp k (get b-comp k))))

(defn- effective-variant
  "The variant binding the merged component must carry (IR1 M1).

   A merge must never drop a variant relationship that exists on either side.
   When the source is a variant member its own `:variant-id`/`:variant-properties`
   win; otherwise a target-only variant is preserved by reusing the target's
   binding. Returns `{:variant-id ... :variant-properties ...}` (possibly with
   nil fields) or nil when neither side is a variant."
  [s-comp t-comp]
  (let [variant-id    (or (:variant-id s-comp) (:variant-id t-comp))
        variant-props (if (some? (:variant-properties s-comp))
                        (:variant-properties s-comp)
                        (:variant-properties t-comp))]
    (when (some? variant-id)
      {:variant-id variant-id
       :variant-properties variant-props})))

(defn- component-merge-ops
  "Translate source-only component entries into native change ops.

   Only `source-only` component entries are applied; `conflict` and
   `unsupported` entries never reach here because the caller rejects a preview
   that carries them, and `identical`/`target-only` entries are no-ops.

   - added:    `:add-obj` for every subtree shape (ancestors first), then
               `:add-component`.
   - deleted:  `:del-component`, which soft deletes and stores the subtree.
   - modified: an `:add-obj`/`:mod-obj`/`:del-obj` per subtree shape, then a
               single `:mod-obj` on the main-instance root to rename it to the
               effective `path / name` when the component's path or name
               changed on either side, then `:mod-component` last. When the
               merged component is a variant member, the root and its variant
               container are reconciled from the effective variant binding, so
               a plain source edit over a target-side variant keeps a valid
               variant structure instead of failing closed with
               `:merge-invalid-result` (IR1 M1).

   The `:mod-component` op carries only the mergeable fields the source
   changed (`:name`, `:path`, and variant metadata). A field the source did not
   change is omitted, so the native op leaves the target's value in place and
   an independent target-only edit survives (C-05). Native `process-change
   :mod-component` updates each field only when present (`some? name`, `some?
   path`), which is what makes the omission safe.

   The main-instance root is never re-added; its name is the only shape
   attribute this slice sets directly, because it must track `path / name`.
   The root name is computed from the effective merged path and name, so a
   target-only `:path` edit is folded into the renamed root (C-05). On add, the
   copied root's `:component-file` is rewritten to `target-file-id` so the
   component stays local to the target file."
  [b-data s-data t-data changes target-file-id]
  (let [comp-changes (sort-by (comp str :asset-id) changes)]
    (into []
          (mapcat
           (fn [c]
             (let [aid (:asset-id c)
                   s-comp (get-in s-data [:components aid])
                   b-comp (get-in b-data [:components aid])
                   t-comp (get-in t-data [:components aid])
                   source-fields (set (:source-fields c))
                   ;; The effective merged path/name, so the root rename folds
                   ;; in a target-only edit to the other field (C-05).
                   eff-path (merged-component-field b-comp s-comp t-comp :path source-fields)
                   eff-name (merged-component-field b-comp s-comp t-comp :name source-fields)
                   root-changed? (or (contains? source-fields :path)
                                     (contains? source-fields :name)
                                     (some #{:path :name} (:target-fields c)))
                   ;; A merged component keeps any variant relationship that
                   ;; exists on either side (IR1 M1): source variant metadata
                   ;; wins, otherwise a target-only variant survives a plain
                   ;; source edit instead of being dropped.
                   eff-variant (effective-variant s-comp t-comp)
                   ;; The effective container name the variant structure
                   ;; requires: a variant member's container and root must both
                   ;; equal `path / name`.
                   eff-merged-name (cpn/merge-path-item eff-path eff-name)]
               (case (:op c)
                 "added"
                 (let [ops (component-subtree-ops b-data s-data c)
                       ops (mapv (fn [op]
                                   (if (and (= :add-obj (:type op))
                                            (= (:main-instance-id s-comp) (:id op)))
                                     (update op :obj assoc :component-file target-file-id)
                                     op))
                                 ops)
                       add-op (cond-> {:type :add-component
                                       :id aid
                                       :name (:name s-comp)
                                       :path (:path s-comp)
                                       :main-instance-id (:main-instance-id s-comp)
                                       :main-instance-page (:main-instance-page s-comp)}
                                (some? (:variant-id s-comp))
                                (assoc :variant-id (:variant-id s-comp))
                                (some? (:variant-properties s-comp))
                                (assoc :variant-properties (:variant-properties s-comp)))]
                   (concat ops [add-op]))

                 "deleted"
                 ;; Soft delete first, so `:del-component` stows a snapshot
                 ;; of the still-present page subtree into `:objects` for a
                 ;; later restore; then remove the main-instance root (and,
                 ;; with it, its whole page subtree) so the page no longer
                 ;; shows the shapes. The `:del-obj` is emitted only when the
                 ;; root is still on the page.
                 (let [root-id   (:main-instance-id s-comp)
                       root-page (:main-instance-page s-comp)
                       root      (object-at s-data root-page root-id)]
                   (cond-> [{:type :del-component :id aid}]
                     (some? root)
                     (conj {:type :del-obj :id root-id :page-id root-page})))

                 "modified"
                 (let [root-id   (:main-instance-id s-comp)
                       root-page (:main-instance-page s-comp)
                       root      (object-at s-data root-page root-id)
                       ;; The variant container (if the merged component is a
                       ;; variant) lives on the same page as the root and is
                       ;; addressed by the effective variant-id. The root's
                       ;; parent is the container for a variant member.
                       container-page root-page
                       container (when (and (some? eff-variant) (some? root))
                                   (object-at t-data container-page
                                              (:variant-id eff-variant)))
                       variant? (and (some? eff-variant) (some? container))
                       ;; A variant member's root name must equal its
                       ;; container name, which must equal `path / name`.
                       root-name (if variant? eff-merged-name
                                     (cpn/merge-path-item eff-path eff-name))
                       rename-op (when (and (or root-changed? variant?)
                                            (some? root)
                                            (some? root-name))
                                   [{:type :mod-obj
                                     :id root-id
                                     :page-id root-page
                                     :operations
                                     [{:type :set :attr :name :val root-name}]}])
                       ;; Keep the variant container's name in step with the
                       ;; component so `variant-container-bad-name` and
                       ;; `variant-component-bad-name` do not fire after a
                       ;; source rename over a target-side variant (IR1 M1).
                       container-op (when (and variant?
                                               (not= (:name container) eff-merged-name))
                                      (let [cid (:id container)]
                                        [{:type :mod-obj
                                          :id cid
                                          :page-id (or container-page root-page)
                                          :operations
                                          [{:type :set :attr :name :val eff-merged-name}]}]))
                       ;; A variant member's root must carry the component's
                       ;; `:variant-id`, and its `:variant-name` must equal the
                       ;; property values. Reconcile these from the effective
                       ;; binding whenever the merged component is a variant.
                       ;; Compare against the *target* root, so a source
                       ;; `:variant-name`/`:variant-id` change the subtree
                       ;; apply skips (the root is skipped) is still applied.
                       t-root (object-at t-data container-page root-id)
                       variant-op (when (and variant? (some? t-root))
                                    (let [vname (ctv/properties-to-name
                                                 (:variant-properties eff-variant))]
                                      [{:type :mod-obj
                                        :id root-id
                                        :page-id root-page
                                        :operations
                                        (cond-> []
                                          (not= (:variant-id t-root) (:variant-id eff-variant))
                                          (conj {:type :set :attr :variant-id
                                                 :val (:variant-id eff-variant)})
                                          (not= (:variant-name t-root) vname)
                                          (conj {:type :set :attr :variant-name
                                                 :val vname}))}]))]
                   (concat (component-subtree-ops b-data s-data c)
                           container-op
                           rename-op
                           variant-op
                           ;; Carry the mergeable fields the source changed
                           ;; (so an independent target-only edit survives),
                           ;; and always carry the effective variant metadata
                           ;; when the merged component is a variant member (so
                           ;; native `:mod-component` never clears it).
                           [(cond-> {:type :mod-component
                                     :id aid}
                              (contains? source-fields :name)
                              (assoc :name (:name s-comp))

                              (contains? source-fields :path)
                              (assoc :path (:path s-comp))

                              (and variant? (some? (:variant-id eff-variant)))
                              (assoc :variant-id (:variant-id eff-variant))

                              (and variant? (some? (:variant-properties eff-variant)))
                              (assoc :variant-properties (:variant-properties eff-variant)))]))

                 nil))))
          comp-changes)))

(defn- merge-ops
  "Translate the authoritative preview classification into native File
   changes that apply the source side to the target. Identical and
   target-only entries are no-ops. Returns a vector of native changes.

   `target-file-id` is passed to `component-merge-ops` so an added
   component's main-instance root is rebound to the target file rather than
   the source file id. `t-data` is passed so the component apply can compute
   the effective merged `:name`/`:path` and emit a field-scoped
   `:mod-component` that preserves an independent target-only edit."
  [b-data s-data t-data changes target-file-id]
  (let [lib-changes   (filter #(contains? #{"color" "typography"} (:scope %)) changes)
        lib-ops       (library-merge-ops s-data lib-changes)
        comp-changes  (filter #(= "component" (:scope %)) changes)
        comp-ops      (component-merge-ops b-data s-data t-data comp-changes target-file-id)
        token-changes (filter #(contains? #{"token-set" "token"
                                            "token-theme" "tokens-status"}
                                          (:scope %))
                              changes)
        token-ops     (token-merge-ops s-data token-changes)
        ;; Library, component and token entries are not page-scoped; keep them
        ;; out of the page scans below.
        changes       (remove #(contains? #{"color" "typography" "component"
                                            "token-set" "token"
                                            "token-theme" "tokens-status"}
                                          (:scope %))
                              changes)
        page-changes  (filter #(= "page" (:scope %)) changes)
        added-pages   (into #{} (comp (filter #(and (= "source-only" (:kind %))
                                                    (= "added" (:op %))))
                                      (map :page-id))
                            page-changes)
        deleted-pages (into #{} (comp (filter #(and (= "source-only" (:kind %))
                                                    (= "deleted" (:op %))))
                                      (map :page-id))
                            page-changes)
        skip-pages    (into added-pages deleted-pages)
        ;; The main-instance root and every shape inside a live or deleted
        ;; component's subtree belong to a component entry, not the page
        ;; scan; including them there would emit a second `:add-obj`/`:mod-obj`
        ;; targeting the same shape and clobber the component-aware op (for
        ;; example the target-file rebind of an added root). Collect their ids
        ;; and drop the matching page entries.
        component-object-ids
        (into #{}
              (mapcat (fn [c] (map :object-id (:object-changes c))))
              comp-changes)
        component-object-ids
        (into component-object-ids
              (comp (map :asset-id)
                    (keep #(get-in s-data [:components % :main-instance-id])))
              comp-changes)
        obj-changes   (remove #(or (contains? skip-pages (:page-id %))
                                   (contains? component-object-ids (:object-id %)))
                              (filter #(= "object" (:scope %)) changes))
        page-ops
        (concat
         (for [c page-changes
               :when (and (= "source-only" (:kind c)) (= "added" (:op c)))]
           {:type :add-page
            :id (:page-id c)
            :page (page-at s-data (:page-id c))})
         (for [c page-changes
               :when (and (= "source-only" (:kind c)) (= "renamed" (:op c)))]
           {:type :mod-page
            :id (:page-id c)
            :name (:name (page-at s-data (:page-id c)))}))
        mod-ops
        (for [c obj-changes
              :when (and (contains? #{"source-only" "compatible"} (:kind c))
                         (= "modified" (:op c)))
              :let [pid (:page-id c)
                    oid (:object-id c)
                    b   (object-at b-data pid oid)
                    s   (object-at s-data pid oid)
                    ks  (source-changed-keys b s (:changed-keys c))]
              :when (seq ks)]
          {:type :mod-obj
           :id oid
           :page-id pid
           :operations (mapv (fn [k] {:type :set :attr k :val (get s k)}) ks)})
        add-changes (filter #(and (= "source-only" (:kind %)) (= "added" (:op %)))
                            obj-changes)
        add-ops
        (for [c (sort-by (fn [c]
                           (object-depth (get-in s-data [:pages-index (:page-id c) :objects])
                                         (:object-id c)))
                         add-changes)
              :let [pid (:page-id c)
                    oid (:object-id c)
                    s   (object-at s-data pid oid)]]
          {:type :add-obj
           :id oid
           :page-id pid
           :frame-id (:frame-id s)
           :parent-id (:parent-id s)
           :obj s})
        del-ops
        (for [c obj-changes
              :when (and (= "source-only" (:kind c)) (= "deleted" (:op c)))]
          {:type :del-obj
           :id (:object-id c)
           :page-id (:page-id c)})
        del-page-ops
        (for [c page-changes
              :when (and (= "source-only" (:kind c)) (= "deleted" (:op c)))]
          {:type :del-page :id (:page-id c)})]
    ;; Page object adds come before component ops so a variant container
    ;; frame (a plain page object) exists before a member's main-instance
    ;; root that is parented to it is added by `component-merge-ops`. Token
    ;; ops are self-contained (they edit the target `:tokens-lib`), so they
    ;; may run anywhere after the library ops; they are appended last.
    (vec (concat lib-ops add-ops comp-ops token-ops page-ops mod-ops
                 del-ops del-page-ops))))

(defn- apply-merge-ops
  "Apply native merge changes to the target data. Media references are
   reconciled through the native helper, exactly like `update-file`."
  [cfg target-file target-data ops]
  (let [state  (atom {})
        merged (binding [cpc/*state* state]
                 (-> target-data
                     (cpc/process-changes ops)
                     (d/without-nils)))]
    (when-let [media-refs (-> @state :media-refs not-empty)]
      (bfc/update-media-references! cfg target-file media-refs))
    merged))

;; --- Shared merge execution

(defn- merge-audit-props
  [result project-id]
  (-> (select-keys result [:merge-id :kind :source-branch-id :target-branch-id
                           :source-file-id :target-file-id :source-revn
                           :target-revn :base-revn :base-kind :merge-history-id
                           :merge-base-snapshot-id :new-target-revn
                           :checkpoint-snapshot-id :merge-snapshot-id])
      (assoc :project-id project-id)))

(defn execute-merge!
  "Apply an already verified preview plan onto the target working file inside
   the caller's transaction. The caller holds the deterministic advisory
   locks and has verified the preview against the current branch state.

   Both the non-Main `merge-logos-branch` command and the approved Main merge
   call this function, so there is one merge algorithm. `:capability`, when
   present, is the server-owned Main write capability bound around the
   persistence call; it is never derived from client input."
  [cfg conn profile-id {:keys [s t preview capability]}]
  (let [b-file    (case (:base-kind preview)
                    "merge" (fsnap/get-merge-checkpoint cfg
                                                        (:merge-base-file-id preview)
                                                        (:merge-base-snapshot-id preview))
                    (fsnap/get-branch-snapshot cfg
                                               (:merge-base-file-id preview)
                                               (:merge-base-snapshot-id preview)))
        s-file    (bfc/get-file cfg (:source-file-id preview)
                                :migrate? false :realize? true)
        t-file    (bfc/get-file cfg (:target-file-id preview)
                                :migrate? false :realize? true)
        ops       (merge-ops (:data b-file) (:data s-file) (:data t-file)
                             (:changes preview) (:target-file-id preview))
        merge-id  (uuid/next)
        applied   (reduce (fn [m c]
                            (if (contains? #{"source-only" "compatible"} (:kind c))
                              (update m (keyword (:kind c)) (fnil inc 0))
                              m))
                          {}
                          (:changes preview))
        base-result {:merge-id merge-id
                     :source-branch-id (:id s)
                     :target-branch-id (:id t)
                     :source-file-id (:branch-file-id s)
                     :target-file-id (:branch-file-id t)
                     :source-revn (:revn s-file)
                     :target-revn (:revn t-file)
                     :base-revn (:revn b-file)
                     :base-kind (:base-kind preview)
                     :merge-history-id (:merge-history-id preview)
                     :merge-base-snapshot-id (:merge-base-snapshot-id preview)
                     :applied applied}]
    (if (empty? ops)
      (if (pos? (get-in preview [:summary :identical] 0))
        ;; The source changes are already identical on the target, so no
        ;; content applies. Acknowledge the source state with a durable
        ;; checkpoint and a `no-op` ledger row so the next merge of the
        ;; pair uses it as its base instead of re-detecting a false
        ;; conflict. The target revision is never touched.
        (let [timestamp  (ct/now)
              session-id (uuid/next)
              checkpoint (fsnap/create! cfg s-file
                                        {:created-by "merge"
                                         :label (str "branch/merge-ack/" merge-id)
                                         :profile-id profile-id
                                         :session-id session-id})]
          (db/insert! conn :logos-branch-merge
                      {:id merge-id
                       :file-id (:file-id s)
                       :source-branch-id (:id s)
                       :target-branch-id (:id t)
                       :source-file-id (:branch-file-id s)
                       :target-file-id (:branch-file-id t)
                       :source-revn (:revn s-file)
                       :target-revn (:revn t-file)
                       :base-revn (:revn b-file)
                       :base-kind (:base-kind preview)
                       :base-merge-id (:merge-history-id preview)
                       :base-snapshot-id (:merge-base-snapshot-id preview)
                       :checkpoint-snapshot-id (:id checkpoint)
                       :new-target-revn (:revn t-file)
                       :kind "no-op"
                       :created-by profile-id
                       :created-at timestamp}
                      {::db/return-keys false})
          (assoc base-result
                 :status "no-op"
                 :kind "no-op"
                 :new-target-revn (:revn t-file)
                 :checkpoint-snapshot-id (:id checkpoint)
                 :project-id (:project-id t-file)))
        ;; A true no-change retry: the source state is already the base,
        ;; so there is nothing new to acknowledge.
        (assoc base-result
               :status "no-op"
               :kind "no-op"
               :new-target-revn (:revn t-file)
               :project-id (:project-id t-file)))
      (let [timestamp     (ct/now)
            session-id    (uuid/next)
            new-revn      (inc (:revn t-file))
            target-file   (fu/get-file cfg (:target-file-id preview))
            merged-data   (apply-merge-ops cfg target-file (:data t-file) ops)
            snapshot-file (assoc target-file
                                 :revn new-revn
                                 :vern (:vern target-file)
                                 :version (:version target-file)
                                 :features (:features target-file)
                                 :migrations (:migrations target-file)
                                 :data merged-data)]
        ;; Reject a merge that would leave the file invalid, including
        ;; the referential integrity of every object the merge touched.
        (try
          (val/validate-file-schema! snapshot-file)
          (val/validate-file-affected!
           snapshot-file
           (bfc/get-resolved-file-libraries cfg snapshot-file)
           ops)
          (catch Throwable cause
            (ex/raise :type :validation
                      :code :merge-invalid-result
                      :hint "the merged file failed validation"
                      :cause cause)))

        (let [checkpoint
              (fsnap/create! cfg s-file
                             {:created-by "merge"
                              :label (str "branch/merge-checkpoint/" merge-id)
                              :profile-id profile-id
                              :session-id session-id})
              ;; With the storage file-data backend, the blob write happens
              ;; outside this SQL transaction and is marked touched first.
              ;; If the transaction rolls back, storage GC can reclaim that
              ;; unreferenced blob; the snapshot rows and ledger pointer below
              ;; still commit or roll back together in PostgreSQL.
              merge-snapshot
              (fsnap/create! cfg snapshot-file
                             {:created-by "merge"
                              :label (str "branch/merge/" merge-id
                                          "/s=" (:id s)
                                          "/t=" (:id t)
                                          "/b=" (:revn b-file))
                              :profile-id profile-id
                              :session-id session-id})
              file' (assoc target-file
                           :data merged-data
                           :revn new-revn
                           :modified-at timestamp
                           :has-media-trimmed false)
              persist! (fn []
                         (fu/persist-file! (assoc cfg ::timestamp timestamp) file'))]
          ;; The durable ledger row, the source checkpoint and the
          ;; target revision are written in the same transaction, so a
          ;; failure leaves no partial merge record.
          (db/insert! conn :logos-branch-merge
                      {:id merge-id
                       :file-id (:file-id s)
                       :source-branch-id (:id s)
                       :target-branch-id (:id t)
                       :source-file-id (:branch-file-id s)
                       :target-file-id (:branch-file-id t)
                       :source-revn (:revn s-file)
                       :target-revn (:revn t-file)
                       :base-revn (:revn b-file)
                       :base-kind (:base-kind preview)
                       :base-merge-id (:merge-history-id preview)
                       :base-snapshot-id (:merge-base-snapshot-id preview)
                       :checkpoint-snapshot-id (:id checkpoint)
                       :result-snapshot-id (:id merge-snapshot)
                       :new-target-revn new-revn
                       :kind "content"
                       :created-by profile-id
                       :created-at timestamp}
                      {::db/return-keys false})
          (db/insert! conn :file-change
                      {:id (uuid/next)
                       :session-id session-id
                       :profile-id profile-id
                       :created-at timestamp
                       :updated-at timestamp
                       :deleted-at (ct/plus timestamp (ct/duration {:hours 1}))
                       :file-id (:target-file-id preview)
                       :revn new-revn
                       :version (:version target-file)
                       :features (into-array (:features target-file))
                       :changes (blob/encode ops)}
                      {::db/return-keys false})
          (if capability
            (mp/with-capability capability persist!)
            (persist!))
          (assoc base-result
                 :status "ok"
                 :kind "content"
                 :new-target-revn new-revn
                 :checkpoint-snapshot-id (:id checkpoint)
                 :merge-snapshot-id (:id merge-snapshot)
                 :project-id (:project-id target-file)
                 ::merge-notification {:topic (:target-file-id preview)
                                       :message {:type :file-change
                                                 :profile-id profile-id
                                                 :file-id (:target-file-id preview)
                                                 :session-id session-id
                                                 :revn new-revn
                                                 :vern (:vern target-file)
                                                 :changes ops}}))))))

(defn publish-merge-notification!
  "Publish a deferred merge event after its transaction has committed."
  [cfg result]
  (when-let [{:keys [topic message]} (::merge-notification result)]
    (when-let [msgbus (::mbus/msgbus cfg)]
      (mbus/pub! msgbus :topic topic :message message)))
  (dissoc result ::merge-notification))

(def sql:lock-project-row-for-merge
  "Take a transaction-scoped shared lock on the Project row so an
   authorization re-check performed after this call observes any grant
   mutation that committed while the merge was waiting. The grant writers
   (`update`/`delete-logos-organization-project-grant`) take `FOR UPDATE OF p`
   on the same row, so `FOR SHARE OF p` here blocks against a pending or
   in-flight demotion until one side commits. A shared lock (not `FOR UPDATE`)
   is required for cross-workstream safety: Publishing (SF2-F1) holds the same
   Project row with `FOR SHARE`, and a `FOR UPDATE` merge lock would form a
   wait-for cycle with Publishing's File advisory lock (PostgreSQL `40P01`).
   Only the Project row is locked; the grant rows are read afterwards by the
   native permission functions."
  "SELECT p.id
     FROM project AS p
     JOIN logos_organization AS o ON (o.id = p.organization_id)
    WHERE p.id = ?
    FOR SHARE OF p")

(def sql:lock-project-row-for-merge-any
  "Take a transaction-scoped shared lock on a Project row of any scope, for
   the standalone (non-Organization) branches that
   `sql:lock-project-row-for-merge` skips by joining `logos_organization`.
   P0-018B1-CF6: the CF4 cleanup serializes on every Project of the Team it
   revokes authority over, and a standalone merge authorizes through the same
   Project row (team membership, Project grant, File grant). A merge must
   therefore hold the same `FOR NO KEY UPDATE`-conflicting shared lock on a
   standalone Project too, or the cleanup can revoke the grant inside the
   recheck->persist window. Same shared mode and same wait-for reasoning as
   `sql:lock-project-row-for-merge`."
  "SELECT p.id
     FROM project AS p
    WHERE p.id = ?
    FOR SHARE OF p")

(defn lock-merge-project-row!
  "Take the shared Project row lock the grant cleanup and the grant writers
   conflict with, for a merge of `file-id`. Returns the Project row when it
   exists, else `nil`. Organization Projects go through
   `sql:lock-project-row-for-merge` (which also validates the live Organization
   row); standalone Projects through `sql:lock-project-row-for-merge-any`."
  [cfg conn file-id]
  (when-let [project (perms/get-project-for-file cfg file-id)]
    (if (:organization-id project)
      (db/exec-one! conn [sql:lock-project-row-for-merge (:id project)])
      (db/exec-one! conn [sql:lock-project-row-for-merge-any (:id project)]))
    project))

(defn- recheck-edit-authority-under-lock!
  "Re-check the caller's edit authority on `file-id` while holding the shared
   Project row lock the grant writer conflicts with (IR1 R1). The initial
   `check-edition-permissions!` runs before the file advisory locks, so a
   demotion that commits while this merge waits for those locks would
   otherwise go unseen. Taking `FOR SHARE OF p` on the Project row and
   re-checking closes the window: the grant writer's `FOR UPDATE OF p` waits
   for this shared lock to release at commit, and this recheck sees any
   demotion that committed before the lock was granted. The shared mode keeps
   the merge compatible with Publishing's `FOR SHARE` Project lock; see
   `sql:lock-project-row-for-merge`. P0-018B1-CF6: the lock is taken for
   standalone Projects too (through `lock-merge-project-row!`), because the
   Team cleanup revokes those grants and serializes on the same Project row.
   Lock order is file advisory -> project row; the grant writer takes only
   the project row, so the order never inverts."
  [cfg conn profile-id file-id]
  (lock-merge-project-row! cfg conn file-id)
  (files/check-edition-permissions! cfg profile-id file-id))

(defn- merge-logos-branch-tx
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id source-branch-id target-branch-id
           source-revn target-revn base-revn preview-digest]}]
  (let [s (db/exec-one! conn [sql:get-branch-state source-branch-id])
        t (db/exec-one! conn [sql:get-branch-state target-branch-id])]
    (when (or (nil? s) (nil? t)
              (some? (:source-deleted-at s))
              (some? (:working-deleted-at s))
              (some? (:source-deleted-at t))
              (some? (:working-deleted-at t)))
      (not-found!))

    ;; Read on the source, edit on the target. Organization grants and the
    ;; active Organization status are resolved by the native permission
    ;; functions; a denial is not-found.
    (files/check-read-permissions! cfg profile-id (:file-id s))
    (files/check-edition-permissions! cfg profile-id (:file-id t))

    (when (:is-main t)
      (merge-failure! :merge-target-is-main
                      "merging into Main is not supported in this slice"))
    (when (or (not= "active" (:status s))
              (not= "active" (:status t)))
      (merge-failure! :merge-inactive
                      "both branches must be active to merge"))
    (when (= (:id s) (:id t))
      (merge-failure! :merge-same-branch "cannot merge a branch into itself"))
    (when (not= (:file-id s) (:file-id t))
      (merge-failure! :merge-unrelated "branches belong to different files"))

    ;; Deterministic advisory locks serialize with `update-file`, which takes
    ;; the same lock on the file id.
    (doseq [id (sort-by str [(:branch-file-id s) (:branch-file-id t)])]
      (db/xact-lock! conn id))

    ;; Re-check the caller's edit authority under the project row lock so a
    ;; demotion that committed during the file-lock wait fails this merge
    ;; closed (IR1 R1 TOCTOU).
    (recheck-edit-authority-under-lock! cfg conn profile-id (:file-id t))

    ;; Recheck the branch lifecycle under lock.
    (let [s (db/exec-one! conn [sql:get-branch-state source-branch-id])
          t (db/exec-one! conn [sql:get-branch-state target-branch-id])]
      (when (or (nil? s) (nil? t)
                (not= "active" (:status s))
                (not= "active" (:status t)))
        (merge-failure! :merge-inactive
                        "both branches must be active to merge"))

      (let [preview (preview-result cfg conn profile-id source-branch-id target-branch-id)]
        (when (not= "ok" (:status preview))
          (merge-failure! (keyword (str "merge-" (:status preview)))
                          (str "merge preview is " (:status preview))
                          :status (:status preview)))
        (when (or (not= source-revn (:source-revn preview))
                  (not= target-revn (:target-revn preview))
                  (not= base-revn (:base-revn preview))
                  (not= preview-digest (:digest preview)))
          (merge-failure! :merge-preview-stale
                          "the preview does not match the current branch state"
                          :submitted {:source-revn source-revn
                                      :target-revn target-revn
                                      :base-revn base-revn}
                          :current {:source-revn (:source-revn preview)
                                    :target-revn (:target-revn preview)
                                    :base-revn (:base-revn preview)}))
        (when (:truncated? preview)
          (merge-failure! :merge-preview-truncated
                          "the preview is truncated and cannot be applied"))
        (when (contains? (:summary preview) :conflict)
          (merge-failure! :merge-preview-conflict
                          "the preview contains conflicting changes"))
        (when (contains? (:summary preview) :unsupported)
          (merge-failure! :merge-preview-unsupported
                          "the preview contains unsupported changes"))

        (let [{:keys [project-id] :as result}
              (execute-merge! cfg conn profile-id {:s s :t t :preview preview})]
          (-> (dissoc result :project-id)
              (rph/with-meta {::audit/props (merge-audit-props result project-id)})))))))

(sv/defmethod ::merge-logos-branch
  "Apply supported source changes to a non-Main target branch. The server
  commits the native mutation before publishing the collaboration event."
  {::doc/added "2.19"
   ::sm/params schema:merge-branch
   ::sm/result schema:merge-result}
  [cfg params]
  (assert-feature-enabled)
  (let [result (db/tx-run! cfg #(merge-logos-branch-tx % params))]
    (publish-merge-notification! cfg result)))
