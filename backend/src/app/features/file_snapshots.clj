;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.features.file-snapshots
  (:require
   [app.binfile.common :as bfc]
   [app.common.data :as d]
   [app.common.exceptions :as ex]
   [app.common.features :as-alias cfeat]
   [app.common.files.migrations :as fmg]
   [app.common.logging :as l]
   [app.common.schema :as sm]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.db.sql :as-alias sql]
   [app.features.fdata :as fdata]
   [app.storage :as sto]
   [app.util.blob :as blob]
   [app.worker :as wrk]
   [cuerdas.core :as str]))

(def sql:snapshots
  "SELECT c.id,
          c.label,
          c.created_at,
          c.updated_at AS modified_at,
          c.deleted_at,
          c.profile_id,
          c.created_by,
          c.locked_by,
          c.revn,
          c.features,
          c.migrations,
          c.version,
          c.file_id,
          c.data AS legacy_data,
          fd.data AS data,
          coalesce(fd.backend, 'legacy-db') AS backend,
          fd.metadata AS metadata
     FROM file_change AS c
     LEFT JOIN file_data AS fd ON (fd.file_id = c.file_id
                                   AND fd.id = c.id
                                   AND fd.type = 'snapshot')
    WHERE c.label IS NOT NULL")

(defn- decode-snapshot
  [snapshot]
  (some-> snapshot
          (-> (d/update-when :metadata fdata/decode-metadata)
              (d/update-when :migrations db/decode-pgarray [])
              (d/update-when :features db/decode-pgarray #{}))))

(def ^:private sql:get-minimal-file
  "SELECT f.id,
          f.revn,
          f.modified_at,
          f.deleted_at,
          fd.backend AS backend,
          fd.metadata AS metadata
     FROM file AS f
     LEFT JOIN file_data AS fd ON (fd.file_id = f.id AND fd.id = f.id)
    WHERE f.id = ?")

(def ^:private sql:get-snapshot-without-data
  (str "WITH snapshots AS (" sql:snapshots ")"
       "SELECT c.id,
               c.label,
               c.revn,
               c.created_at,
               c.modified_at,
               c.deleted_at,
               c.profile_id,
               c.created_by,
               c.locked_by,
               c.features,
               c.metadata,
               c.migrations,
               c.version,
               c.file_id
         FROM snapshots AS c
        WHERE c.id = ?
          AND CASE WHEN c.created_by = 'user'
                   THEN c.deleted_at IS NULL
                   WHEN c.created_by = 'system'
                   THEN c.deleted_at IS NULL OR c.deleted_at >= ?::timestamptz
               END"))

(defn get-minimal-snapshot
  [cfg snapshot-id]
  (let [now (ct/now)]
    (-> (db/get-with-sql cfg [sql:get-snapshot-without-data snapshot-id now]
                         {::db/remove-deleted false})
        (decode-snapshot))))

(def ^:private sql:get-snapshot
  (str sql:snapshots
       " AND c.file_id = ?
         AND c.id = ?
         AND CASE WHEN c.created_by = 'user'
                  THEN (c.deleted_at IS NULL)
                  WHEN c.created_by = 'system'
                  THEN (c.deleted_at IS NULL OR c.deleted_at >= ?::timestamptz)
              END"))

(defn get-snapshot
  "Get a fully decoded snapshot for read-only preview or restoration.
  Returns the snapshot map with decoded :data field."
  [cfg file-id snapshot-id]
  (let [now (ct/now)]
    (->> (db/get-with-sql cfg [sql:get-snapshot file-id snapshot-id now]
                          {::db/remove-deleted false})
         (decode-snapshot)
         (fdata/resolve-file-data cfg)
         (fdata/decode-file-data cfg))))

(def ^:private sql:get-branch-snapshot
  "Branch fork-point snapshots are durable: they carry no deletion date and
   are never collected by the user/system retention window, so this loader
   skips the retention CASE that hides them from the version API."
  (str sql:snapshots
       " AND c.file_id = ?
         AND c.id = ?
         AND c.created_by = 'branch'
         AND c.deleted_at IS NULL"))

(defn get-branch-snapshot
  "Load a durable branch fork-point snapshot as a fully decoded file. Only
   `created_by = 'branch'` rows are readable here; the user and system
   version paths keep their own retention rules."
  [cfg file-id snapshot-id]
  (->> (db/get-with-sql cfg [sql:get-branch-snapshot file-id snapshot-id]
                        {::db/remove-deleted false})
       (decode-snapshot)
       (fdata/resolve-file-data cfg)
       (fdata/decode-file-data cfg)))

(def ^:private sql:get-merge-checkpoint
  "Durable merge checkpoints are owned by the Branch merge ledger. They carry
   no deletion date, so the user/system retention window never collects them,
   and this loader skips the retention CASE that hides version snapshots."
  (str sql:snapshots
       " AND c.file_id = ?
         AND c.id = ?
         AND c.created_by = 'merge'
         AND c.deleted_at IS NULL
         AND EXISTS (SELECT 1
                       FROM logos_branch_merge AS m
                      WHERE m.checkpoint_snapshot_id = c.id
                        AND m.source_file_id = c.file_id
                        AND m.source_revn = c.revn)"))

(defn get-merge-checkpoint
  "Load a durable source checkpoint tied to its merge-ledger row. Returns nil
   when the checkpoint is missing or no longer durable, so callers can report
   unavailable merge history instead of failing."
  [cfg file-id snapshot-id]
  (try
    (->> (db/get-with-sql cfg [sql:get-merge-checkpoint file-id snapshot-id]
                          {::db/remove-deleted false})
         (decode-snapshot)
         (fdata/resolve-file-data cfg)
         (fdata/decode-file-data cfg))
    (catch clojure.lang.ExceptionInfo cause
      (if (= :not-found (:type (ex-data cause)))
        nil
        (throw cause)))))

(def ^:private sql:get-merge-result
  (str "WITH snapshots AS (" sql:snapshots ")"
       " SELECT s.*
           FROM snapshots AS s
           JOIN logos_branch_merge AS m
             ON (m.result_snapshot_id = s.id
                 AND m.target_file_id = s.file_id)
           JOIN logos_branch AS source_branch
             ON (source_branch.id = m.source_branch_id
                 AND source_branch.file_id = m.file_id
                 AND source_branch.branch_file_id = m.source_file_id)
           JOIN logos_branch AS target_branch
             ON (target_branch.id = m.target_branch_id
                 AND target_branch.file_id = m.file_id
                 AND target_branch.branch_file_id = m.target_file_id)
          WHERE s.file_id = ?
            AND s.id = ?
            AND s.created_by = 'merge'
            AND s.deleted_at IS NULL
            AND s.revn = m.new_target_revn
            AND m.kind = 'content'"))

(defn get-merge-result
  "Load a durable target result only when the merge ledger binds the snapshot
  to this target File, its branch lineage and the recorded resulting revision.
  Returns nil for legacy rows or payloads that no longer exist. Callers must
  enforce current File read permission before using this reader."
  [cfg file-id snapshot-id]
  (try
    (when-let [snapshot (db/get-with-sql cfg [sql:get-merge-result
                                              file-id snapshot-id]
                                         {::db/remove-deleted false})]
      (let [file (->> snapshot
                      (decode-snapshot)
                      (fdata/resolve-file-data cfg)
                      (fdata/decode-file-data cfg))]
        (when (some? (:data file))
          file)))
    (catch clojure.lang.ExceptionInfo cause
      (if (= :not-found (:type (ex-data cause)))
        nil
        (throw cause)))))

(def ^:private sql:get-visible-snapshots
  (str "WITH "
       "snapshots1 AS ( " sql:snapshots "),"
       "snapshots2 AS (
          SELECT c.id,
                 c.label,
                 c.revn,
                 c.version,
                 c.created_at,
                 c.modified_at,
                 c.created_by,
                 c.locked_by,
                 c.profile_id,
                 c.deleted_at
            FROM snapshots1 AS c
           WHERE c.file_id = ?
           ORDER BY c.created_at DESC
       ), snapshots3 AS (
          (SELECT * FROM snapshots2
            WHERE created_by = 'system'
              AND (deleted_at IS NULL OR
                   deleted_at >= ?::timestamptz)
            LIMIT 500)
          UNION ALL
          (SELECT * FROM snapshots2
            WHERE created_by = 'user'
              AND deleted_at IS NULL
            LIMIT 500)
       )
       SELECT * FROM snapshots3;"))

(defn get-visible-snapshots
  "Return a list of snapshots fecheable from the API, it has a limited
  set of fields and applies big but safe limits over all available
  snapshots. It return a ordered vector by the snapshot date of
  creation."
  [cfg file-id]
  (let [now (ct/now)]
    (->> (db/exec! cfg [sql:get-visible-snapshots file-id now])
         (mapv decode-snapshot))))

(def ^:private schema:decoded-file
  [:map {:title "DecodedFile"}
   [:id ::sm/uuid]
   [:revn :int]
   [:vern :int]
   [:data :map]
   [:version :int]
   [:features ::cfeat/features]
   [:migrations [::sm/set :string]]])

(def ^:private schema:snapshot
  [:map {:title "Snapshot"}
   [:id ::sm/uuid]
   [:revn [::sm/int {:min 0}]]
   [:version [::sm/int {:min 0}]]
   [:features ::cfeat/features]
   [:migrations [::sm/set ::sm/text]]
   [:profile-id {:optional true} ::sm/uuid]
   [:label ::sm/text]
   [:file-id ::sm/uuid]
   ;; `branch` marks a durable fork-point snapshot owned by the Branch
   ;; domain. It has no deletion date, is not listed as a user or system
   ;; version, and the snapshot RPCs refuse to update, lock or delete it.
   [:created-by [:enum "system" "user" "admin" "branch" "merge"]]
   [:deleted-at {:optional true} ::ct/inst]
   [:modified-at ::ct/inst]
   [:created-at ::ct/inst]])

(def ^:private check-snapshot
  (sm/check-fn schema:snapshot))

(def ^:private check-decoded-file
  (sm/check-fn schema:decoded-file))

(defn- generate-snapshot-label
  []
  (let [ts (-> (ct/now)
               (ct/format-inst)
               (str/replace #"[T:\.]" "-")
               (str/rtrim "Z"))]
    (str "snapshot-" ts)))

(def ^:private schema:create-params
  [:map {:title "SnapshotCreateParams"}
   [:profile-id ::sm/uuid]
   [:created-by {:optional true} [:enum "user" "system" "branch" "merge"]]
   [:label {:optional true} ::sm/text]
   [:session-id {:optional true} ::sm/uuid]
   [:modified-at {:optional true} ::ct/inst]
   [:deleted-at {:optional true} ::ct/inst]])

(def ^:private check-create-params
  (sm/check-fn schema:create-params))

(defn create!
  "Create a file snapshot; expects a non-encoded file"
  [cfg file & {:as params}]
  (let [{:keys [label created-by deleted-at profile-id session-id]}
        (check-create-params params)

        file
        (check-decoded-file file)

        created-by
        (or created-by "system")

        snapshot-id
        (uuid/next)

        created-at
        (ct/now)

        deleted-at
        (or deleted-at
            (if (= created-by "system")
              (ct/in-future (cf/get-deletion-delay))
              nil))

        label
        (or label (generate-snapshot-label))

        snapshot
        (cond-> {:id snapshot-id
                 :revn (:revn file)
                 :version (:version file)
                 :file-id (:id file)
                 :features (:features file)
                 :migrations (:migrations file)
                 :label label
                 :created-at created-at
                 :modified-at created-at
                 :created-by created-by}

          deleted-at
          (assoc :deleted-at deleted-at)

          :always
          (check-snapshot))]

    (db/insert! cfg :file-change
                (-> snapshot
                    (update :features into-array)
                    (update :migrations into-array)
                    (assoc :updated-at created-at)
                    (assoc :profile-id profile-id)
                    (assoc :session-id session-id)
                    (dissoc :modified-at))
                {::db/return-keys false})

    (fdata/upsert! cfg
                   {:id snapshot-id
                    :file-id (:id file)
                    :type "snapshot"
                    :data (blob/encode (:data file))
                    :created-at created-at
                    :deleted-at deleted-at})

    snapshot))

(def ^:private schema:update-params
  [:map {:title "SnapshotUpdateParams"}
   [:id ::sm/uuid]
   [:file-id ::sm/uuid]
   [:label ::sm/text]
   [:modified-at {:optional true} ::ct/inst]])

(def ^:private check-update-params
  (sm/check-fn schema:update-params))

(defn update!
  [cfg params]

  (let [{:keys [id file-id label modified-at]}
        (check-update-params params)

        modified-at
        (or modified-at (ct/now))]

    (db/update! cfg :file-data
                {:deleted-at nil
                 :modified-at modified-at}
                {:file-id file-id
                 :id id
                 :type "snapshot"}
                {::db/return-keys false})

    (-> (db/update! cfg :file-change
                    {:label label
                     :created-by "user"
                     :updated-at modified-at
                     :deleted-at nil}
                    {:file-id file-id
                     :id id}
                    {::db/return-keys false})
        (db/get-update-count)
        (pos?))))

(defn restore!
  [{:keys [::db/conn] :as cfg} file-id snapshot-id]
  (let [lock-sql (str sql:get-minimal-file " FOR UPDATE OF f SKIP LOCKED")
        row      (db/exec-one! conn [lock-sql file-id])]

    (when-not row
      (ex/raise :type :conflict
                :code :file-locked
                :hint "the file is currently locked by another operation, retry later"))

    (let [file (d/update-when row :metadata fdata/decode-metadata)
          vern (rand-int Integer/MAX_VALUE)

          ;; We reuse the main connection here for storage operations
          ;; becaue the main operations are touching and we need them
          ;; to be atomic with the current transaction
          storage
          (sto/resolve cfg ::db/reuse-conn true)

          snapshot
          (get-snapshot cfg file-id snapshot-id)]

      (when-not snapshot
        (ex/raise :type :not-found
                  :code :snapshot-not-found
                  :hint "unable to find snapshot with the provided label"
                  :snapshot-id snapshot-id
                  :file-id file-id))

      (when-not (:data snapshot)
        (ex/raise :type :internal
                  :code :snapshot-without-data
                  :hint "snapshot has no data"
                  :label (:label snapshot)
                  :file-id file-id))

      (let [;; If the snapshot has applied migrations stored, we reuse
            ;; them, if not, we take a safest set of migrations as
            ;; starting point. This is because, at the time of
            ;; implementing snapshots, migrations were not taken into
            ;; account so we need to make this backward compatible in
            ;; some way.
            migrations
            (or (:migrations snapshot)
                (fmg/generate-migrations-from-version 67))

            file
            (-> file
                (update :revn inc)
                (assoc :migrations migrations)
                (assoc :data (:data snapshot))
                (assoc :vern vern)
                (assoc :version (:version snapshot))
                (assoc :has-media-trimmed false)
                (assoc :modified-at (:modified-at snapshot))
                (assoc :features (:features snapshot)))]

        (l/dbg :hint "restoring snapshot"
               :file-id (str file-id)
               :label (:label snapshot)
               :snapshot-id (str (:id snapshot)))

        ;; In the same way, on reseting the file data, we need to restore
        ;; the applied migrations on the moment of taking the snapshot
        (bfc/update-file! cfg file ::bfc/reset-migrations? true)

        ;; FIXME: this should be separated functions, we should not have
        ;; inline sql here.

        ;; clean object thumbnails
        (let [sql (str "update file_tagged_object_thumbnail "
                       "   set deleted_at = now() "
                       " where file_id=? returning media_id")
              res (db/exec! conn [sql file-id])]
          (doseq [media-id (into #{} (keep :media-id) res)]
            (sto/touch-object! storage media-id)))

        ;; clean file thumbnails
        (let [sql (str "update file_thumbnail "
                       "   set deleted_at = now() "
                       " where file_id=? returning media_id")
              res (db/exec! conn [sql file-id])]
          (doseq [media-id (into #{} (keep :media-id) res)]
            (sto/touch-object! storage media-id)))

        vern))))

(defn delete!
  [cfg & {:keys [id file-id deleted-at]}]
  (assert (uuid? id) "missing id")
  (assert (uuid? file-id) "missing file-id")
  (assert (ct/inst? deleted-at) "missing deleted-at")

  (wrk/submit! {::db/conn (db/get-connection cfg)
                ::wrk/task :delete-object
                ::wrk/params {:object :snapshot
                              :deleted-at deleted-at
                              :file-id file-id
                              :id id}})
  (db/update! cfg :file-change
              {:deleted-at deleted-at}
              {:id id :file-id file-id}
              {::db/return-keys false})
  true)

(def ^:private sql:get-snapshots
  (str sql:snapshots " AND c.file_id = ?"))

(defn lock-by!
  [conn id profile-id]
  (-> (db/update! conn :file-change
                  {:locked-by profile-id}
                  {:id id}
                  {::db/return-keys false})
      (db/get-update-count)
      (pos?)))

(defn unlock!
  [conn id]
  (-> (db/update! conn :file-change
                  {:locked-by nil}
                  {:id id}
                  {::db/return-keys false})
      (db/get-update-count)
      (pos?)))

(defn reduce-snapshots
  "Process the file snapshots using efficient reduction; the file
  reduction comes with all snapshots, including maked as deleted"
  [cfg file-id xform f init]
  (let [conn  (db/get-connection cfg)
        xform (comp
               (map (partial fdata/resolve-file-data cfg))
               (map (partial fdata/decode-file-data cfg))
               xform)]

    (->> (db/plan conn [sql:get-snapshots file-id] {:fetch-size 1})
         (transduce xform f init))))
