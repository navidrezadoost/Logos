;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.commands.management
  "A collection of RPC methods for manage the files, projects and team organization."
  (:require
   [app.binfile.common :as bfc]
   [app.binfile.v1 :as bf.v1]
   [app.binfile.v3 :as bf.v3]
   [app.common.exceptions :as ex]
   [app.common.features :as cfeat]
   [app.common.schema :as sm]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.logos-main-protection :as main-prot]
   [app.http.sse :as sse]
   [app.loggers.audit :as audit]
   [app.loggers.webhooks :as-alias webhooks]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.files :as files]
   [app.rpc.commands.projects :as proj]
   [app.rpc.commands.teams :as teams]
   [app.rpc.doc :as-alias doc]
   [app.setup :as-alias setup]
   [app.setup.templates :as tmpl]
   [app.storage.tmp :as tmp]
   [app.util.services :as sv]))

;; --- COMMAND: Duplicate File

(defn duplicate-file
  [{:keys [::db/conn ::bfc/timestamp] :as cfg} {:keys [profile-id file-id name reset-shared-flag] :as params}]
  (let [;; We don't touch the original file on duplication
        file       (bfc/get-file cfg file-id :realize? true)
        project-id (:project-id file)
        file       (-> file
                       (update :id bfc/lookup-index)
                       (update :project-id bfc/lookup-index)
                       (cond-> (string? name)
                         (assoc :name name))
                       (cond-> (true? reset-shared-flag)
                         (assoc :is-shared false)))

        flibs  (bfc/get-files-rels cfg #{file-id})
        fmeds  (bfc/get-file-media cfg file)]

    (when (uuid? profile-id)
      (proj/check-edition-permissions! conn profile-id project-id))

    (vswap! bfc/*state* update :index bfc/update-index fmeds :id)

    ;; Process and persist file
    (let [file (bfc/process-file cfg file)]
      (bfc/insert-file! cfg file ::db/return-keys false)

      ;; The file profile creation is optional, so when no profile is
      ;; present (when this function is called from profile less
      ;; environment: SREPL) we just omit the creation of the relation
      (when (uuid? profile-id)
        (db/insert! conn :file-profile-rel
                    {:file-id (:id file)
                     :profile-id profile-id
                     :is-owner true
                     :is-admin true
                     :can-edit true}
                    {::db/return-keys false}))

      (doseq [params (sequence (comp
                                (map #(bfc/remap-id % :file-id))
                                (map #(bfc/remap-id % :library-file-id))
                                (map #(assoc % :created-at timestamp)))
                               flibs)]
        (let [rel-params (dissoc params :synced-at)]
          (db/insert! conn :file-library-rel rel-params ::db/return-keys false)
          (bfc/upsert-file-library-sync! conn {:file-id (:file-id rel-params)
                                               :library-file-id (:library-file-id rel-params)
                                               :synced-at (or (:synced-at params)
                                                              timestamp)})))

      (doseq [params (sequence (comp
                                (map #(bfc/remap-id % :id))
                                (map #(assoc % :created-at timestamp))
                                (map #(bfc/remap-id % :file-id)))
                               fmeds)]
        (db/insert! conn :file-media-object params ::db/return-keys false))

      file)))

(def ^:private
  schema:duplicate-file
  [:map {:title "duplicate-file"}
   [:file-id ::sm/uuid]
   [:name {:optional true} [:string {:max 250}]]])

(sv/defmethod ::duplicate-file
  "Duplicate a single file in the same team."
  {::doc/added "1.16"
   ::webhooks/event? true
   ::sm/params schema:duplicate-file}
  [cfg {:keys [::rpc/profile-id file-id] :as params}]
  (db/tx-run! cfg (fn [{:keys [::db/conn] :as cfg}]
                    (db/exec-one! conn ["SET CONSTRAINTS ALL DEFERRED"])

                    (binding [bfc/*state* (volatile! {:index {file-id (uuid/next)}})]
                      (duplicate-file (assoc cfg ::bfc/timestamp (ct/now))
                                      (-> params
                                          (assoc :profile-id profile-id)
                                          (assoc :reset-shared-flag true)))))))

;; --- COMMAND: Duplicate Project

(defn duplicate-project
  [{:keys [::db/conn ::bfc/timestamp] :as cfg} {:keys [profile-id project-id name] :as params}]
  (binding [bfc/*state* (volatile! {:index {project-id (uuid/next)}})]
    (let [project (db/get-by-id conn :project project-id)
          _       (when (:organization-id project)
                    (ex/raise :type :not-found
                              :code :object-not-found
                              :hint "not found"))
          _       (proj/check-edition-permissions! conn profile-id project-id)
          project (-> project
                      (assoc :created-at timestamp)
                      (assoc :modified-at timestamp)
                      (assoc :is-pinned false)
                      (update :id bfc/lookup-index)
                      (cond-> (string? name)
                        (assoc :name name)))

          files   (bfc/get-project-files cfg project-id)]

      ;; Update index with the project files and the project-id
      (vswap! bfc/*state* update :index bfc/update-index files)


      ;; create the duplicated project and assign the current profile as
      ;; a project owner
      (let [project (teams/create-project conn project)]
        ;; The project profile creation is optional, so when no profile is
        ;; present (when this function is called from profile less
        ;; environment: SREPL) we just omit the creation of the relation
        (when (uuid? profile-id)
          (teams/create-project-role conn profile-id (:id project) :owner))

        ;; The new entities are created by internal calls, so they carry no
        ;; event of their own; emit one per entity for a local projection.
        (audit/submit-create-event cfg params "create-project"
                                   {:id (:id project)
                                    :team-id (:team-id project)
                                    :name (:name project)
                                    :created-at (:created-at project)
                                    :modified-at (:modified-at project)})

        (doseq [file-id files]
          (let [params (-> params
                           (dissoc :name)
                           (assoc :file-id file-id)
                           (assoc :reset-shared-flag false))
                file   (duplicate-file cfg params)]
            (audit/submit-create-event cfg params "create-file"
                                       {:id (:id file)
                                        :project-id (:project-id file)
                                        :team-id (:team-id project)
                                        :name (:name file)
                                        :created-at (:created-at file)
                                        :modified-at (:modified-at file)
                                        :revn (:revn file)})))

        project))))

(def ^:private
  schema:duplicate-project
  [:map {:title "duplicate-project"}
   [:project-id ::sm/uuid]
   [:name {:optional true} [:string {:max 250}]]])

(sv/defmethod ::duplicate-project
  "Duplicate an entire project with all the files"
  {::doc/added "1.16"
   ::webhooks/event? true
   ::sm/params schema:duplicate-project}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (db/tx-run! cfg (fn [cfg]
                    ;; Defer all constraints
                    (db/exec-one! cfg ["SET CONSTRAINTS ALL DEFERRED"])
                    (-> (assoc cfg ::bfc/timestamp (ct/now))
                        (duplicate-project (assoc params :profile-id profile-id))))))

(defn duplicate-team
  [{:keys [::db/conn ::bfc/timestamp] :as cfg} & {:keys [profile-id team-id name] :as params}]

  ;; Check if the source team-id allowed to be read by the user if
  ;; profile-id is present; it can be ommited if this function is
  ;; called from SREPL helpers where no profile is available
  (when (uuid? profile-id)
    (teams/check-read-permissions! cfg profile-id team-id))

  ;; This internal operation copies every Project and File in the Team. It
  ;; cannot preserve Organization scope or safely flatten scoped content into
  ;; a standalone Team, so reject before the first write.
  (when (db/exec-one! conn
                      ["SELECT 1 AS present FROM project
                         WHERE team_id = ? AND organization_id IS NOT NULL
                         LIMIT 1"
                       team-id])
    (ex/raise :type :not-found :code :object-not-found :hint "not found"))

  (binding [bfc/*state* (volatile! {:index {team-id (uuid/next)}})]
    (let [projs (bfc/get-team-projects cfg team-id)
          files (bfc/get-team-files-ids cfg team-id)
          frels (bfc/get-files-rels cfg files)

          team  (-> (db/get-by-id conn :team team-id)
                    (assoc :created-at timestamp)
                    (assoc :modified-at timestamp)
                    (update :id bfc/lookup-index)
                    (cond-> (string? name)
                      (assoc :name name)))

          fonts (db/query conn :team-font-variant
                          {:team-id team-id})]

      (vswap! bfc/*state* update :index
              (fn [index]
                (-> index
                    (bfc/update-index projs)
                    (bfc/update-index files)
                    (bfc/update-index fonts :id))))

      ;; FIXME: disallow clone default team
      ;; Create the new team in the database
      (db/insert! conn :team team)

      ;; Duplicate team <-> profile relations
      (doseq [params frels]
        (let [params (-> params
                         (assoc :id (uuid/next))
                         (update :team-id bfc/lookup-index)
                         (assoc :created-at timestamp)
                         (assoc :modified-at timestamp))]
          (teams/add-profile-to-team! cfg params)))

      ;; Duplicate team fonts
      (doseq [font fonts]
        (let [params (-> font
                         (update :id bfc/lookup-index)
                         (update :team-id bfc/lookup-index)
                         (assoc :created-at timestamp)
                         (assoc :modified-at timestamp))]
          (db/insert! conn :team-font-variant params
                      {::db/return-keys false})))

      ;; Duplicate projects; We don't reuse the `duplicate-project`
      ;; here because we handle files duplication by whole team
      ;; instead of by project and we want to preserve some project
      ;; props which are reset on the `duplicate-project` impl
      (doseq [project-id projs]
        (let [project (db/get conn :project {:id project-id})
              project (-> project
                          (assoc :created-at timestamp)
                          (assoc :modified-at timestamp)
                          (update :id bfc/lookup-index)
                          (update :team-id bfc/lookup-index))]
          (teams/create-project conn project)

          ;; The project profile creation is optional, so when no profile is
          ;; present (when this function is called from profile less
          ;; environment: SREPL) we just omit the creation of the relation
          (when (uuid? profile-id)
            (teams/create-project-role conn profile-id (:id project) :owner))))

      (doseq [file-id files]
        (let [params (-> params
                         (dissoc :name)
                         (assoc :file-id file-id)
                         (assoc :reset-shared-flag false))]
          (duplicate-file cfg params)))

      team)))

;; --- COMMAND: Move file

(def sql:get-files
  "select id, features, project_id from file where id = ANY(?)")

(def sql:move-files
  "update file set project_id = ? where id = ANY(?)")

(def sql:lock-projects-for-file-move
  "Take a transaction-scoped shared lock on every Project affected by a File
   move, in one statement and in `ORDER BY id` sequence, before the File move
   makes its authorization decision and its scope-changing `UPDATE file`.

   P0-018B1-CF7-F1: `move-files` reads the File rows, decides edit authority,
   and only then runs `UPDATE file SET project_id`. That File update is the
   effective scope change, but it waits on the File row without holding any
   Project authorization lock. A Team role demotion or a grant revocation that
   commits while the move waits on the File row would otherwise leave the move
   authorized by authority that no longer exists (`teams.clj`
   `lock-team-project-rows-for-cleanup!` takes `FOR NO KEY UPDATE` on the same
   Project rows; the grant writers take `FOR UPDATE OF p`). Holding `FOR SHARE`
   on the affected Project rows makes those writers wait until this move
   commits or rolls back, and lets the permission re-check below see any
   revocation that committed before the lock was granted.

   The shared mode is required for cross-workstream safety: Merge and
   Publishing hold the same Project rows with `FOR SHARE`, so a blocking
   `FOR UPDATE OF p` here would form a wait-for cycle (PostgreSQL `40P01`).
   Shared vs shared does not conflict, so two concurrent moves, a merge, and a
   Publish never wait on each other through this lock. It conflicts with the
   `FOR NO KEY UPDATE` role/cleanup writer and the `FOR UPDATE` grant writer.

   The set is locked in one statement, so a Project created while the move
   waits for the locks cannot be committed outside the lock set, and sorting by
   id keeps two moves with overlapping Project sets from forming a cycle."
  "SELECT id
     FROM project
    WHERE id = ANY(?)
      AND deleted_at IS NULL
    ORDER BY id ASC
    FOR SHARE")

(defn- lock-projects-for-file-move!
  "Lock every Project that authorizes this move, in deterministic id order.
   Returns the set of ids that were actually locked (live Project rows)."
  [conn project-ids]
  (let [pids (db/create-array conn "uuid" (seq project-ids))]
    (into #{} (map :id) (db/exec! conn [sql:lock-projects-for-file-move pids]))))

(def sql:lock-files-for-file-move
  "Take a transaction-scoped `FOR NO KEY UPDATE` row lock on every File being
   moved, in one statement and in `ORDER BY id` sequence, before the Project
   locks and before the authorization read.

   P0-018B1-CF7-F3: `update-file` and `create-logos-branch` hold a Project
   row lock (`files/check-file-edit-under-lock!`, `FOR NO KEY UPDATE`, see
   F3-A2) and then write the File row. `move-files` used to lock the Project
   rows first and touch the File row only at the end. A concurrent
   `update-file` and `move-files` on the same File then formed a real wait
   cycle on PostgreSQL's own foreign-key machinery:

     move-files  : UPDATE file SET project_id
                   waits on the `file_project_id_fkey` check, which takes
                   `FOR KEY SHARE` on the destination Project row, held by
                   update-file's lease
     update-file : writes the File row
                   waits on move-files' File row lock

   PostgreSQL reported `40P01` (deadlock detected). The fix is that the edit
   path and the move path must take the same two rows in the same order:
   File row first, then Project (P0-018B1-CF7-F3-A3). An earlier A2 candidate
   took only the Project lease in the edit path (Project, then the File write)
   and changed the lease mode; that was necessary for Team-demotion protection
   but did NOT remove the cycle, because the edit then still inverted against
   the move (edit: Project `FOR NO KEY UPDATE` then File write; move: File then
   Project `FOR SHARE`). Taking the File row `FOR NO KEY UPDATE` in the edit
   lease *before* the Project row is what closes it: both paths block on the
   File before either asks for the Project, so neither can hold one and wait
   for the other. The File-first order is the decisive change; it was
   reproduced against PostgreSQL (the old Project-first edit order deadlocks,
   the File-first order does not; see the A3 lock-order discriminator).

   The File-first order still matters for the F1 ordering hazard: the move
   must not take the Project authorization share lock while it may wait for a
   File row, or two overlapping operations could cycle through Project and
   File rows. The order is File `FOR NO KEY UPDATE` -> Project `FOR SHARE`,
   matching the File-before-Project order `update-file` (advisory -> Project)
   and `merge-logos-branch` already use.

   `FOR NO KEY UPDATE` (not `FOR UPDATE`) is the narrowest correct File mode:
   it conflicts with the File row write `update-file` performs, so the move
   serializes against it, while it leaves the `FOR KEY SHARE` a foreign-key
   check takes when a child row (a `file-change` or `file-data-fragment`)
   references the File, so unrelated content creation keeps working.

   The set is locked in one statement and sorted by id, so two moves with
   overlapping File sets cannot form a cycle through these row locks."
  "SELECT id, features, project_id
     FROM file
    WHERE id = ANY(?)
    ORDER BY id ASC
    FOR NO KEY UPDATE")

(defn- lock-files-for-file-move!
  "Lock every File being moved, in deterministic id order, before any Project
   lock. Returns the locked File rows (id, features, project_id); a File that
   no longer exists is absent from the result, so the caller can reject it."
  [conn fids]
  (db/exec! conn [sql:lock-files-for-file-move fids]))

(def sql:delete-broken-relations
  "with broken as (
     (select * from file_library_rel as flr
       inner join file as f on (flr.file_id = f.id)
       inner join project as p on (f.project_id = p.id)
       inner join file as lf on (flr.library_file_id = lf.id)
       inner join project as lp on (lf.project_id = lp.id)
       where p.id = ANY(?)
         and lp.team_id != p.team_id)
   )
   delete from file_library_rel as rel
    using broken as br
    where rel.file_id = br.file_id
      and rel.library_file_id = br.library_file_id")

(defn move-files
  [{:keys [::db/conn] :as cfg} {:keys [profile-id ids project-id] :as params}]

  (let [fids    (db/create-array conn "uuid" ids)
        ;; Lock the File rows first (P0-018B1-CF7-F3), before any Project lock,
        ;; so this move never holds a Project lock while it waits for a File
        ;; row. A concurrent `update-file` holds its Project lease and then
        ;; writes this File row; taking the File lock first keeps the order
        ;; File -> Project on both sides. This is also the authoritative File
        ;; read; a File that vanished is absent from the result and rejected
        ;; below. The move never writes the Project row itself (see the note
        ;; before the `nil` below), so it holds no Project write lock here.
        files0  (->> (lock-files-for-file-move! conn fids)
                     (map files/decode-row))
        source0 (into #{} (map :project-id) files0)]

    (when (empty? source0)
      (ex/raise :type :not-found
                :code :object-not-found
                :hint "no files to move"))

    (when (contains? source0 project-id)
      (ex/raise :type :validation
                :code :cant-move-to-same-project
                :hint "Unable to move a file to the same project"))

    ;; Lock every Project that can authorize this move before making the
    ;; authorization decision (P0-018B1-CF7-F1). A Team role demotion or a grant
    ;; revocation that commits while the move waits for the File row now waits
    ;; for these Project locks, and the re-check below observes it. The File
    ;; rows are already locked above, so this never waits on a Project row
    ;; while holding a File row that another transaction needs.
    (lock-projects-for-file-move! conn (into source0 [project-id]))

    (let [files  files0
          source source0]
      (when (contains? source project-id)
        (ex/raise :type :validation
                  :code :cant-move-to-same-project
                  :hint "Unable to move a file to the same project"))

      ;; A File may point at a Project that no longer exists (deleted while we
      ;; waited for the locks, which the NOT-deleted filter excludes from the
      ;; lock set). Reject rather than authorize a move out of a dead Project.
      (doseq [pid (into source [project-id])
              :when (nil? (db/exec-one! conn ["SELECT 1 FROM project
                                                WHERE id = ? AND deleted_at IS NULL"
                                              pid]))]
        (ex/raise :type :not-found
                  :code :object-not-found
                  :hint "not found"))

      ;; Destination permission, evaluated while holding the Project locks.
      (proj/check-edition-permissions! conn profile-id project-id)

      ;; Source permissions, evaluated while holding the Project locks.
      (doseq [project-id source]
        (proj/check-edition-permissions! conn profile-id project-id))

      ;; Check the team compatibility
      (let [orig-team (teams/get-team conn :profile-id profile-id :project-id (first source))
            dest-team (teams/get-team conn :profile-id profile-id :project-id project-id)]
        (cfeat/check-teams-compatibility! orig-team dest-team)

        ;; Check if all pending to move files are compatible
        (let [features (cfeat/get-team-enabled-features cf/flags dest-team)]
          (doseq [file files]
            (cfeat/check-file-features! features (:features file)))))

      ;; move all files to the project. The Project locks acquired above are
      ;; held until this transaction commits, so a revocation cannot commit
      ;; between the re-check and this scope change.
      (db/exec-one! conn [sql:move-files project-id fids])

      ;; delete possible broken relations on moved files
      (db/exec-one! conn [sql:delete-broken-relations
                          (db/create-array conn "uuid" (into source [project-id]))])

      ;; Do NOT bump `project.modified_at` here (P0-018B1-CF7-F3). That write
      ;; takes `FOR NO KEY UPDATE` on the source and destination Project rows
      ;; while this transaction already holds the moved File rows. Under the
      ;; IR schedule (`update-file` holding a Project lease) the move would
      ;; then park on `UPDATE project` while holding the File row, the exact
      ;; shape that deadlocked before. Nothing orders Files by
      ;; `project.modified_at`; it only orders the project list, which
      ;; `rename-project`, `create-project` and `delete-project` still bump.

      nil)))

(def ^:private
  schema:move-files
  [:map {:title "move-files"}
   [:ids [::sm/set {:min 1} ::sm/uuid]]
   [:project-id ::sm/uuid]])

(sv/defmethod ::move-files
  "Move a set of files from one project to other."
  {::doc/added "1.16"
   ::webhooks/event? true
   ::sm/params schema:move-files}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (db/tx-run! cfg move-files (assoc params :profile-id profile-id)))

;; --- COMMAND: Move project

(defn move-project
  "Moves a project from one team to another.

  Performs comprehensive validation including:
  - Permission checks on both source and destination teams
  - Team compatibility verification between source and destination
  - File features compatibility with destination team

  The operation also:
  - Updates the project's team assignment
  - Cleans up any broken library relations after the move

  Throws:
  - :cant-move-to-same-team if trying to move project to its current team
  - Permission exceptions if user lacks required permissions
  - Team compatibility exceptions if teams are incompatible"
  [{:keys [::db/conn] :as cfg} {:keys [profile-id team-id project-id] :as params}]
  (let [project (db/get-by-id conn :project project-id
                              {:columns [:id :team-id :organization-id]})
        pids    (->> (db/query conn :project {:team-id (:team-id project)} {:columns [:id]})
                     (map :id)
                     (db/create-array conn "uuid"))]

    (when (= team-id (:team-id project))
      (ex/raise :type :validation
                :code :cant-move-to-same-team
                :hint "Unable to move a project to same team"))

    (when (:organization-id project)
      (ex/raise :type :not-found :code :object-not-found :hint "not found"))

    (main-prot/assert-project-lifecycle-allowed! conn project-id :move-project)

    (teams/check-edition-permissions! conn profile-id (:team-id project))
    (teams/check-edition-permissions! conn profile-id team-id)
    (proj/check-edition-permissions! conn profile-id project-id)

    ;; Check the teams compatibility
    (let [orig-team (teams/get-team conn :profile-id profile-id :team-id (:team-id project))
          dest-team (teams/get-team conn :profile-id profile-id :team-id team-id)]
      (cfeat/check-teams-compatibility! orig-team dest-team)

      ;; Check if all pending to move files are compaib
      (let [features (cfeat/get-team-enabled-features cf/flags dest-team)]
        (doseq [file (->> (db/query conn :file
                                    {:project-id project-id}
                                    {:columns [:features]})
                          (map files/decode-row))]
          (cfeat/check-file-features! features (:features file)))))

    ;; move project to the destination team
    (db/update! conn :project
                {:team-id team-id}
                {:id project-id})

    ;; delete possible broken relations on moved files
    (db/exec-one! conn [sql:delete-broken-relations pids])

    nil))

(def ^:private
  schema:move-project
  [:map {:title "move-project"}
   [:team-id ::sm/uuid]
   [:project-id ::sm/uuid]])

(sv/defmethod ::move-project
  "Move projects between teams"
  {::doc/added "1.16"
   ::webhooks/event? true
   ::sm/params schema:move-project}
  [cfg {:keys [::rpc/profile-id] :as params}]
  (db/tx-run! cfg #(move-project % (assoc params :profile-id profile-id))))

;; --- COMMAND: Clone Template

(defn clone-template
  [{:keys [::db/pool] :as cfg} {:keys [project-id profile-id] :as params} template]
  (let [template (tmp/tempfile-from template
                                    :prefix "penpot.template."
                                    :suffix ""
                                    :min-age "30m")

        format   (bfc/parse-file-format template)
        project  (db/get-by-id pool :project project-id
                               {:columns [:id :team-id]})
        _        (proj/check-edition-permissions! pool profile-id project-id)
        team     (-> (db/get-by-id pool :team (:team-id project))
                     (teams/decode-row))

        cfg      (-> cfg
                     (assoc ::bfc/project-id project-id)
                     (assoc ::bfc/profile-id profile-id)
                     (assoc ::bfc/team-id (:id team))
                     (assoc ::bfc/input template)
                     (assoc ::bfc/features (cfeat/get-team-enabled-features cf/flags team))
                     (assoc ::bfc/import-max-binary-entry-size (cf/get :binfile-import-max-binary-entry-size))
                     (assoc ::bfc/import-max-text-entry-size (cf/get :binfile-import-max-text-entry-size))
                     (assoc ::bfc/import-max-text-total-size (cf/get :binfile-import-max-text-total-size))
                     (assoc ::bfc/import-max-zip-entries (cf/get :binfile-import-max-zip-entries)))

        result   (if (= format :binfile-v3)
                   (bf.v3/import-files! cfg)
                   (bf.v1/import-files! cfg))]

    (db/tx-run! cfg
                (fn [{:keys [::db/conn] :as cfg}]
                  (db/update! conn :project
                              {:modified-at (ct/now)}
                              {:id project-id}
                              {::db/return-keys false})

                  (doseq [file-id (:file-ids result)]
                    (audit/submit-file-created-event
                     cfg
                     (assoc params :profile-id profile-id)
                     file-id
                     {:team-id (:id team)}))))

    result))

(def ^:private
  schema:clone-template
  [:map {:title "clone-template"}
   [:project-id ::sm/uuid]
   [:template-id ::sm/word-string]])

(sv/defmethod ::clone-template
  "Clone into the specified project the template by its id."
  {::doc/added "1.16"
   ::sse/stream? true
   ::webhooks/event? true
   ::sm/params schema:clone-template}
  [{:keys [::db/pool] :as cfg} {:keys [::rpc/profile-id project-id template-id] :as params}]
  (let [_project  (db/get-by-id pool :project project-id {:columns [:id :team-id]})
        _         (proj/check-edition-permissions! pool profile-id project-id)
        template  (tmpl/get-template-stream cfg template-id)
        params    (assoc params :profile-id profile-id)]

    (when-not template
      (ex/raise :type :not-found
                :code :template-not-found
                :hint "template not found"))

    (sse/response #(clone-template cfg params template))))

;; --- COMMAND: Get list of builtin templates

(sv/defmethod ::get-builtin-templates
  {::doc/added "1.19"}
  [cfg _params]
  (mapv #(select-keys % [:id :name]) (::setup/templates cfg)))
