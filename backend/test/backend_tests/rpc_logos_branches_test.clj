;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-branches-test
  "P0-012A/B native File-scoped Branch foundation and ancestry.

  The tests run the real RPC command pipeline (schema validation, transaction
  wrapper and the native File permission resolver) against the isolated test
  PostgreSQL database."
  (:require
   [app.binfile.common :as bfc]
   [app.common.features :as cfeat]
   [app.common.time :as ct]
   [app.common.types.shape :as cts]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.file-snapshots :as fsnap]
   [app.features.logos-main-protection :as mp]
   [app.http.websocket :as ws]
   [app.rpc :as-alias rpc]
   [app.storage :as sto]
   [app.util.websocket :as util-ws]
   [backend-tests.helpers :as th]
   [clojure.string :as cstr]
   [clojure.test :as t]
   [promesa.exec.csp :as sp]))

(t/use-fixtures :once
  (partial th/init-config [:enable-logos-branches
                           :enable-logos-organizations
                           :enable-logos-organization-projects])
  th/init-system)

(defn- reset-database
  "Truncate every table except the migration ledger. The native reset helper
  deletes tables in discovery order, which a RESTRICT foreign key from
  project to logos_organization rejects; TRUNCATE ... CASCADE is order
  independent."
  [next]
  (th/verify-test-database-authorization! th/*pool*)
  (db/transact! th/*pool*
                (fn [conn]
                  (db/exec-one! conn ["SET LOCAL rules.deletion_protection TO off"])
                  (db/exec! conn ["DO $$ DECLARE t text; BEGIN
                                     FOR t IN SELECT table_name
                                                FROM information_schema.tables
                                               WHERE table_schema = 'public'
                                                 AND table_name <> 'migrations'
                                     LOOP EXECUTE format('TRUNCATE TABLE %I CASCADE', t);
                                     END LOOP; END $$;"])))
  (next))

(t/use-fixtures :each (th/serial reset-database th/clean-storage))

;; ---------------------------------------------------------------------------
;; Helpers
;; ---------------------------------------------------------------------------

(defn- exec! [sql & params]
  (db/exec! th/*pool* (into [sql] params)))

(defn- exec-one! [sql & params]
  (db/exec-one! th/*pool* (into [sql] params)))

(defn- create-file!
  [profile project-id name]
  (th/create-file* 1 {:id (uuid/next)
                      :profile-id (:id profile)
                      :project-id project-id
                      :name name}))

(defn- create-branch!
  ([profile file-id name]
   (create-branch! profile file-id name nil))
  ([profile file-id name source-branch-id]
   (th/command! (cond-> {::th/type :create-logos-branch
                         ::rpc/profile-id (:id profile)
                         :file-id file-id
                         :name name}
                  source-branch-id (assoc :source-branch-id source-branch-id)))))

(defn- get-branches! [profile file-id]
  (th/command! {::th/type :get-logos-branches
                ::rpc/profile-id (:id profile)
                :file-id file-id}))

(defn- get-branch! [profile branch-id]
  (th/command! {::th/type :get-logos-branch
                ::rpc/profile-id (:id profile)
                :branch-id branch-id}))

(defn- switch-branch! [profile branch-id]
  (th/command! {::th/type :switch-logos-branch
                ::rpc/profile-id (:id profile)
                :branch-id branch-id}))

(defn- get-merge-base! [profile branch-a-id branch-b-id]
  (th/command! {::th/type :get-logos-branch-merge-base
                ::rpc/profile-id (:id profile)
                :branch-a-id branch-a-id
                :branch-b-id branch-b-id}))

(defn- fork-snapshot-row
  [snapshot-id]
  (exec-one! "SELECT c.id, c.file_id, c.revn, c.label, c.created_by,
                     c.deleted_at, fd.id AS data_id,
                     fd.deleted_at AS data_deleted_at
                FROM file_change AS c
                LEFT JOIN file_data AS fd ON (fd.file_id = c.file_id
                                              AND fd.id = c.id
                                              AND fd.type = 'snapshot')
               WHERE c.id = ?" snapshot-id))

(defn- get-preview! [profile source-branch-id target-branch-id]
  (th/command! {::th/type :get-logos-branch-merge-preview
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(declare update-file!)

(defn- default-page-id
  [file-id]
  (-> (bfc/get-file th/*system* file-id :migrate? false :realize? true)
      :data :pages first))

(defn- add-rect-change
  [page-id shape-id name]
  {:type :add-obj
   :page-id page-id
   :id shape-id
   :parent-id uuid/zero
   :frame-id uuid/zero
   :components-v2 true
   :obj (cts/setup-shape {:id shape-id
                          :name name
                          :frame-id uuid/zero
                          :parent-id uuid/zero
                          :type :rect})})

(defn- set-attr-change
  [page-id shape-id attr val]
  {:type :mod-obj
   :id shape-id
   :page-id page-id
   :operations [{:type :set :attr attr :val val}]})

(defn- del-obj-change
  [page-id shape-id]
  {:type :del-obj
   :id shape-id
   :page-id page-id})

(defn- apply-changes!
  "Apply native file changes to a working file using its current revision."
  [profile file-id changes]
  (let [{:keys [revn vern]} (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                                       file-id)]
    (update-file! {:profile-id (:id profile)
                   :file-id file-id
                   :revn revn
                   :vern vern
                   :changes changes})))

(defn- advance-main!
  "Advance a protected Main the way only an approved merge may: under the
  server-owned Main write capability. Ordinary `update-file` is denied on a
  protected Main, so fixture code that needs Main to move after a fork binds
  the capability for this call only."
  [profile file-id changes]
  (mp/with-capability {:file-id file-id :purpose :review-merge}
    #(apply-changes! profile file-id changes)))

(defn- change-for
  "Return the preview change entry for an object id, or nil."
  [preview object-id]
  (some #(when (= object-id (:object-id %)) %) (:changes preview)))

(defn- db-fingerprint
  "Snapshot the mutable rows a preview must never touch."
  []
  {:files (exec! "SELECT id, revn, vern, modified_at FROM file ORDER BY id")
   :branches (exec-one! "SELECT count(*) AS n FROM logos_branch")
   :changes (exec-one! "SELECT count(*) AS n FROM file_change")
   :data (exec-one! "SELECT count(*) AS n FROM file_data")
   :media (exec-one! "SELECT count(*) AS n FROM file_media_object")})

(defn- main-file-snapshot
  [file-id]
  (exec-one! "SELECT f.revn, f.modified_at, md5(fd.data) AS hash
                FROM file AS f
                JOIN file_data AS fd ON (fd.file_id = f.id AND fd.id = f.id)
               WHERE f.id = ?" file-id))

(defn- update-file!
  [{:keys [profile-id file-id revn vern changes]}]
  (th/command! {::th/type :update-file
                ::rpc/profile-id profile-id
                :id file-id
                :session-id (uuid/next)
                :revn revn
                :vern vern
                :features cfeat/supported-features
                :changes changes}))

(defn- put-object!
  [bucket content]
  (sto/put-object! (:app.storage/storage th/*system*)
                   {::sto/content (sto/content content)
                    :bucket bucket
                    :content-type "application/octet-stream"}))

;; ---------------------------------------------------------------------------
;; Standalone lifecycle
;; ---------------------------------------------------------------------------

(t/deftest standalone-branch-lifecycle
  (let [profile    (th/create-profile* 1 {:is-active true})
        project-id (:default-project-id profile)
        file       (create-file! profile project-id "main-file")
        before     (main-file-snapshot (:id file))
        out        (create-branch! profile (:id file) "feature-a")
        branch     (:result out)]

    (t/is (nil? (:error out)))
    (t/is (= "feature-a" (:name branch)))
    (t/is (false? (:is-main branch)))
    (t/is (= (:id file) (:file-id branch)))
    (t/is (not= (:id file) (:branch-file-id branch)))
    (t/is (= (:id file) (:source-branch-id branch)))
    (t/is (= (:revn file) (:source-revn branch)))
    (t/is (= "active" (:status branch)))

    ;; Main is represented by exactly one row whose identity is the file id.
    (t/is (= 2 (:n (exec-one! "SELECT count(*) AS n FROM logos_branch
                                WHERE file_id = ?" (:id file)))))
    (t/is (= 1 (:n (exec-one! "SELECT count(*) AS n FROM logos_branch
                                WHERE file_id = ? AND is_main
                                  AND id = file_id
                                  AND branch_file_id = file_id" (:id file)))))

    ;; Creating the branch never wrote to the source file.
    (t/is (= before (main-file-snapshot (:id file))))

    ;; The branch owns a native working file in the same project.
    (let [working (exec-one! "SELECT name, project_id, revn, deleted_at
                                FROM file WHERE id = ?" (:branch-file-id branch))]
      (t/is (= "feature-a" (:name working)))
      (t/is (= project-id (:project-id working)))
      (t/is (= (:revn file) (:revn working)))
      (t/is (nil? (:deleted-at working))))

    (t/is (= 1 (:n (exec-one! "SELECT count(*) AS n FROM file_profile_rel
                                WHERE file_id = ? AND profile_id = ?
                                  AND is_owner AND is_admin AND can_edit"
                              (:branch-file-id branch) (:id profile)))))

    ;; Listing returns Main first plus the new branch.
    (let [listed (:result (get-branches! profile (:id file)))]
      (t/is (= 2 (count listed)))
      (t/is (true? (:is-main (first listed))))
      (t/is (= (:id file) (:id (first listed))))
      (t/is (= "feature-a" (:name (second listed))))
      (t/is (= (:id branch) (:id (second listed)))))

    ;; Read and switch resolve the same branch context.
    (t/is (= (:id branch) (:id (:result (get-branch! profile (:id branch))))))
    (let [context (:result (switch-branch! profile (:id branch)))]
      (t/is (= (:id branch) (:branch-id context)))
      (t/is (= (:branch-file-id branch) (:branch-file-id context)))
      (t/is (= (:revn file) (:working-revn context)))
      (t/is (true? (get-in context [:permissions :can-edit]))))

    ;; Branch working files stay out of the native dashboard listings.
    (let [files (:result (th/command! {::th/type :get-project-files
                                       ::rpc/profile-id (:id profile)
                                       :project-id project-id}))
          projects (:result (th/command! {::th/type :get-projects
                                          ::rpc/profile-id (:id profile)
                                          :team-id (:default-team-id profile)}))
          project  (some #(when (= project-id (:id %)) %) projects)]
      (t/is (= [(:id file)] (mapv :id files)))
      (t/is (= 1 (:count project))))

    ;; A native edit of the branch working file leaves Main untouched.
    (let [working (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                             (:branch-file-id branch))
          updated (update-file! {:profile-id (:id profile)
                                 :file-id (:branch-file-id branch)
                                 :revn (:revn working)
                                 :vern (:vern working)
                                 :changes [{:type :add-page
                                            :name "branch page"
                                            :id (uuid/next)}]})]
      (t/is (nil? (:error updated)))
      ;; update-file answers with the pre-update revision.
      (t/is (= (:revn working) (get-in updated [:result :revn])))
      (t/is (= before (main-file-snapshot (:id file))))
      (t/is (= (inc (:revn working))
               (:revn (exec-one! "SELECT revn FROM file WHERE id = ?"
                                 (:branch-file-id branch))))))))

;; ---------------------------------------------------------------------------
;; Authorization and forged identifiers
;; ---------------------------------------------------------------------------

(t/deftest branch-authorization-and-forgery
  (let [profile-a (th/create-profile* 1 {:is-active true})
        profile-b (th/create-profile* 2 {:is-active true})
        file-a    (create-file! profile-a (:default-project-id profile-a) "a-file")
        file-b    (create-file! profile-b (:default-project-id profile-b) "b-file")
        branch-a  (:result (create-branch! profile-a (:id file-a) "a-feature"))
        branch-b  (:result (create-branch! profile-b (:id file-b) "b-feature"))]

    (t/is (some? (:id branch-a)))
    (t/is (some? (:id branch-b)))

    ;; Another Team cannot read, list, switch or extend A's file.
    (doseq [[type params] [[:get-logos-branch {:branch-id (:id branch-a)}]
                           [:get-logos-branches {:file-id (:id file-a)}]
                           [:switch-logos-branch {:branch-id (:id branch-a)}]
                           [:create-logos-branch {:file-id (:id file-a)
                                                  :name "stolen"}]]]
      (let [out (th/command! (assoc params
                                    ::th/type type
                                    ::rpc/profile-id (:id profile-b)))]
        (t/is (th/ex-of-code? (:error out) :object-not-found)
              (str "expected denial for " type))))

    ;; And the reverse direction.
    (t/is (th/ex-of-code? (:error (get-branch! profile-a (:id branch-b)))
                          :object-not-found))
    (t/is (th/ex-of-code? (:error (switch-branch! profile-a (:id branch-b)))
                          :object-not-found))

    ;; A branch working file is not a valid branch source in this slice.
    (let [out (create-branch! profile-a (:branch-file-id branch-a) "nested")]
      (t/is (th/ex-of-code? (:error out) :object-not-found)))

    ;; Main is reserved and duplicate names are rejected case-insensitively.
    (t/is (th/ex-of-code? (:error (create-branch! profile-a (:id file-a) "main"))
                          :invalid-name))
    (t/is (th/ex-of-code? (:error (create-branch! profile-a (:id file-a) "MAIN"))
                          :invalid-name))
    (t/is (th/ex-of-code? (:error (create-branch! profile-a (:id file-a) "A-FEATURE"))
                          :branch-name-conflict))

    ;; The unknown branch id is not-found, never a different project's data.
    (t/is (th/ex-of-code? (:error (get-branch! profile-a (uuid/next)))
                          :object-not-found))))

;; ---------------------------------------------------------------------------
;; Organization Project authorization
;; ---------------------------------------------------------------------------

(defn- add-team-member!
  [team-id profile-id]
  (exec-one! "INSERT INTO team_profile_rel
                 (team_id, profile_id, is_owner, is_admin, can_edit)
              VALUES (?, ?, false, false, true)" team-id profile-id))

(defn- grant-project!
  [project-id profile-id can-edit]
  (exec-one! "INSERT INTO project_profile_rel
                 (profile_id, project_id, is_owner, is_admin, can_edit)
              VALUES (?, ?, false, false, ?)" profile-id project-id can-edit))

(t/deftest organization-project-branch-authorization
  (let [owner    (th/create-profile* 1 {:is-active true})
        grantee  (th/create-profile* 2 {:is-active true})
        member   (th/create-profile* 3 {:is-active true})
        team-id  (:default-team-id owner)
        org      (:result (th/command! {::th/type :create-logos-organization
                                        ::rpc/profile-id (:id owner)
                                        :name "Branch Org"}))
        project  (:result (th/command! {::th/type :create-logos-organization-project
                                        ::rpc/profile-id (:id owner)
                                        :organization-id (:id org)
                                        :team-id team-id
                                        :name "Branch Org Project"}))
        file     (create-file! owner (:id project) "org-main")
        branch   (:result (create-branch! owner (:id file) "org-feature"))]

    (t/is (some? (:id branch)))

    ;; Team membership without a Project grant is not content access.
    (add-team-member! team-id (:id member))
    (t/is (th/ex-of-code? (:error (get-branch! member (:id branch)))
                          :object-not-found))
    (t/is (th/ex-of-code? (:error (get-branches! member (:id file)))
                          :object-not-found))
    (t/is (th/ex-of-code? (:error (switch-branch! member (:id branch)))
                          :object-not-found))
    (t/is (th/ex-of-code? (:error (create-branch! member (:id file) "member-branch"))
                          :object-not-found))

    ;; An explicit read-only grant can read and switch but not create.
    (grant-project! (:id project) (:id grantee) false)
    (t/is (= (:id branch) (:id (:result (get-branch! grantee (:id branch))))))
    (t/is (= 2 (count (:result (get-branches! grantee (:id file))))))
    (let [context (:result (switch-branch! grantee (:id branch)))]
      (t/is (false? (get-in context [:permissions :can-edit]))))
    (t/is (th/ex-of-code? (:error (create-branch! grantee (:id file) "grantee-branch"))
                          :object-not-found))

    ;; An edit grant can create a branch.
    (exec-one! "UPDATE project_profile_rel SET can_edit = true
                 WHERE project_id = ? AND profile_id = ?" (:id project) (:id grantee))
    (t/is (some? (:id (:result (create-branch! grantee (:id file) "grantee-branch")))))

    ;; Revocation takes effect on the next request.
    (exec-one! "DELETE FROM project_profile_rel
                 WHERE project_id = ? AND profile_id = ?" (:id project) (:id grantee))
    (t/is (th/ex-of-code? (:error (get-branch! grantee (:id branch)))
                          :object-not-found))
    (t/is (th/ex-of-code? (:error (switch-branch! grantee (:id branch)))
                          :object-not-found))

    ;; A disabled Organization denies content access to everyone, including
    ;; the owner, without deleting any branch row.
    (exec-one! "UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
               (:id org))
    (t/is (th/ex-of-code? (:error (get-branch! owner (:id branch)))
                          :object-not-found))
    (t/is (= 1 (:n (exec-one! "SELECT count(*) AS n FROM logos_branch
                                WHERE id = ?" (:id branch)))))))

;; ---------------------------------------------------------------------------
;; Transactional rollback
;; ---------------------------------------------------------------------------

(t/deftest transaction-failure-leaves-no-partial-state
  (let [profile  (th/create-profile* 1 {:is-active true})
        file     (create-file! profile (:default-project-id profile) "main")
        _        (create-branch! profile (:id file) "duplicate")
        files    (exec-one! "SELECT count(*) AS n FROM file WHERE project_id = ?"
                            (:default-project-id profile))
        branches (exec-one! "SELECT count(*) AS n FROM logos_branch WHERE file_id = ?"
                            (:id file))
        forks    (exec-one! "SELECT count(*) AS n FROM file_change
                              WHERE file_id = ? AND created_by = 'branch'"
                            (:id file))
        fork-data (exec-one! "SELECT count(*) AS n FROM file_data
                               WHERE file_id = ? AND type = 'snapshot'"
                             (:id file))
        out      (create-branch! profile (:id file) "duplicate")]

    (t/is (th/ex-of-code? (:error out) :branch-name-conflict))
    (t/is (= files (exec-one! "SELECT count(*) AS n FROM file WHERE project_id = ?"
                              (:default-project-id profile))))
    (t/is (= branches (exec-one! "SELECT count(*) AS n FROM logos_branch WHERE file_id = ?"
                                 (:id file))))
    ;; The fork snapshot is written before the branch row; the failed insert
    ;; must roll both back, leaving no orphan snapshot payload behind.
    (t/is (= forks (exec-one! "SELECT count(*) AS n FROM file_change
                                WHERE file_id = ? AND created_by = 'branch'"
                              (:id file))))
    (t/is (= fork-data (exec-one! "SELECT count(*) AS n FROM file_data
                                    WHERE file_id = ? AND type = 'snapshot'"
                                  (:id file))))))

;; ---------------------------------------------------------------------------
;; Media and library references
;; ---------------------------------------------------------------------------

(t/deftest branch-copy-keeps-media-references-consistent
  (let [profile    (th/create-profile* 1 {:is-active true})
        file       (create-file! profile (:default-project-id profile) "media-main")
        storage    (put-object! "file-media-object" "media-bytes")
        media-id   (uuid/next)
        _          (exec-one! "INSERT INTO file_media_object
                                 (id, file_id, name, width, height, mtype,
                                  media_id, is_local)
                               VALUES (?, ?, 'media', 10, 10, 'image/svg+xml',
                                       ?, true)"
                              media-id (:id file) (:id storage))
        working    (exec-one! "SELECT revn, vern FROM file WHERE id = ?" (:id file))
        updated    (update-file! {:profile-id (:id profile)
                                  :file-id (:id file)
                                  :revn (:revn working)
                                  :vern (:vern working)
                                  :changes [{:type :add-media
                                             :object {:id media-id
                                                      :name "media"
                                                      :width 10
                                                      :height 10
                                                      :mtype "image/svg+xml"
                                                      :media-id (:id storage)
                                                      :is-local true}}]})]

    (t/is (nil? (:error updated)))

    (let [branch  (:result (create-branch! profile (:id file) "media-feature"))
          copied  (exec-one! "SELECT id, file_id, media_id FROM file_media_object
                               WHERE file_id = ?" (:branch-file-id branch))
          data    (bfc/get-file th/*system* (:branch-file-id branch))
          media   (get-in data [:data :media])]

      (t/is (some? (:id branch)))
      (t/is (= (:branch-file-id branch) (:file-id copied)))
      (t/is (= (:id storage) (:media-id copied)))
      (t/is (not= media-id (:id copied)))
      (t/is (= (:id storage) (get-in media [(:id copied) :media-id])))
      (t/is (nil? (get-in media [media-id]))))))

;; ---------------------------------------------------------------------------
;; Feature flag
;; ---------------------------------------------------------------------------

(t/deftest feature-flag-off-denies-every-branch-command
  (let [profile (th/create-profile* 1 {:is-active true})
        file    (create-file! profile (:default-project-id profile) "main")
        branch  (:result (create-branch! profile (:id file) "feature"))]
    (t/is (some? (:id branch)))
    (with-redefs [cf/flags (disj cf/flags :logos-branches)]
      (doseq [[type params] [[:create-logos-branch {:file-id (:id file)
                                                    :name "blocked"}]
                             [:get-logos-branches {:file-id (:id file)}]
                             [:get-logos-branch {:branch-id (:id branch)}]
                             [:switch-logos-branch {:branch-id (:id branch)}]]]
        (let [out (th/command! (assoc params
                                      ::th/type type
                                      ::rpc/profile-id (:id profile)))]
          (t/is (th/ex-of-code? (:error out) :feature-disabled)
                (str "expected feature-disabled for " type)))))))

;; ---------------------------------------------------------------------------
;; P0-012B — Branch ancestry
;; ---------------------------------------------------------------------------

(t/deftest branch-ancestry-from-another-branch
  (let [profile  (th/create-profile* 1 {:is-active true})
        project-id (:default-project-id profile)
        main     (create-file! profile project-id "main")
        a        (:result (create-branch! profile (:id main) "a"))
        b        (:result (create-branch! profile (:id main) "b" (:id a)))
        sibling  (:result (create-branch! profile (:id main) "c"))
        d        (:result (create-branch! profile (:id main) "d" (:id a)))
        a-working (exec-one! "SELECT revn FROM file WHERE id = ?"
                             (:branch-file-id a))]

    ;; Main -> A: the parent is Main (the source file id) and the lineage
    ;; root is the source file id.
    (t/is (= (:id main) (:source-branch-id a)))
    (t/is (= (:id main) (:file-id a)))

    ;; A -> B: the parent is A's branch id, not its working file id, and the
    ;; lineage root stays the original file id.
    (t/is (= (:id a) (:source-branch-id b)))
    (t/is (= (:id main) (:file-id b)))
    (t/is (= (:revn a-working) (:source-revn b)))

    ;; Siblings hang off the same parent and share the same lineage root.
    (t/is (= (:id main) (:source-branch-id sibling)))
    (t/is (= (:id a) (:source-branch-id d)))
    (t/is (= (:id main) (:file-id sibling)))
    (t/is (= (:id main) (:file-id d)))

    ;; Every branch owns an independent native working file.
    (t/is (= 5 (count (distinct [(:id main)
                                 (:branch-file-id a)
                                 (:branch-file-id b)
                                 (:branch-file-id sibling)
                                 (:branch-file-id d)]))))

    ;; Listing returns the whole lineage with Main first.
    (let [listed (:result (get-branches! profile (:id main)))]
      (t/is (= 5 (count listed)))
      (t/is (true? (:is-main (first listed))))
      (t/is (= (:id main) (:id (first listed)))))

    ;; The ancestry chain is traceable B -> A -> Main.
    (t/is (= (:id a) (:source-branch-id b)))
    (t/is (= (:id main) (:source-branch-id a)))))

(t/deftest branch-source-revision-advances-with-parent
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        working (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                           (:branch-file-id a))
        _       (update-file! {:profile-id (:id profile)
                               :file-id (:branch-file-id a)
                               :revn (:revn working)
                               :vern (:vern working)
                               :changes [{:type :add-page
                                          :name "advance"
                                          :id (uuid/next)}]})
        advanced (exec-one! "SELECT revn FROM file WHERE id = ?"
                            (:branch-file-id a))
        b       (:result (create-branch! profile (:id main) "b" (:id a)))]

    ;; A advanced past its fork revision.
    (t/is (= (inc (:revn working)) (:revn advanced)))
    ;; A branch created after the advance records the new source revision.
    (t/is (= (:revn advanced) (:source-revn b)))
    (t/is (= (:id a) (:source-branch-id b)))))

;; ---------------------------------------------------------------------------
;; P0-012B — Durable fork point
;; ---------------------------------------------------------------------------

(t/deftest durable-fork-point-is-immutable
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        snap-id (:source-snapshot-id a)
        row     (fork-snapshot-row snap-id)]

    (t/is (some? snap-id))
    (t/is (= "branch" (:created-by row)))
    (t/is (= (str "branch/fork/" (:id a)) (:label row)))
    (t/is (nil? (:deleted-at row)))
    (t/is (some? (:data-id row)))
    (t/is (nil? (:data-deleted-at row)))
    (t/is (= (:revn main) (:revn row)))

    ;; Advancing Main after the fork does not change the retained fork content.
    (let [hash-before (exec-one! "SELECT md5(data) AS hash FROM file_data
                                   WHERE file_id = ? AND id = ?"
                                 (:id main) snap-id)
          working     (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                                 (:id main))
          _           (update-file! {:profile-id (:id profile)
                                     :file-id (:id main)
                                     :revn (:revn working)
                                     :vern (:vern working)
                                     :changes [{:type :add-page
                                                :name "main advance"
                                                :id (uuid/next)}]})
          hash-after  (exec-one! "SELECT md5(data) AS hash FROM file_data
                                  WHERE file_id = ? AND id = ?"
                                 (:id main) snap-id)
          row-after   (fork-snapshot-row snap-id)]
      (t/is (= hash-before hash-after))
      (t/is (= "branch" (:created-by row-after)))
      (t/is (= (:revn row) (:revn row-after))))

    ;; The fork snapshot is invisible to the native snapshot RPCs and cannot be
    ;; deleted or locked through them.
    (t/is (th/ex-of-code?
           (:error (th/command! {::th/type :get-file-snapshot
                                 ::rpc/profile-id (:id profile)
                                 :file-id (:id main)
                                 :id snap-id}))
           :snapshot-not-found))
    (t/is (some? (:error (th/command! {::th/type :delete-file-snapshot
                                       ::rpc/profile-id (:id profile)
                                       :id snap-id}))))
    (t/is (some? (:error (th/command! {::th/type :lock-file-snapshot
                                       ::rpc/profile-id (:id profile)
                                       :id snap-id}))))
    (let [row-final (fork-snapshot-row snap-id)]
      (t/is (= "branch" (:created-by row-final)))
      (t/is (nil? (:deleted-at row-final))))))

;; ---------------------------------------------------------------------------
;; P0-012B — Merge base resolution
;; ---------------------------------------------------------------------------

(t/deftest merge-base-resolution
  (let [profile  (th/create-profile* 1 {:is-active true})
        main     (create-file! profile (:default-project-id profile) "main")
        a        (:result (create-branch! profile (:id main) "a"))
        b        (:result (create-branch! profile (:id main) "b" (:id a)))
        sibling  (:result (create-branch! profile (:id main) "c"))
        other    (create-file! profile (:default-project-id profile) "other")
        other-b  (:result (create-branch! profile (:id other) "x"))]

    (t/testing "same branch"
      (let [r (:result (get-merge-base! profile (:id a) (:id a)))]
        (t/is (= "same-branch" (:status r)))))

    (t/testing "parent and child resolve to the parent fork point"
      (let [r (:result (get-merge-base! profile (:id a) (:id b)))]
        (t/is (= "ok" (:status r)))
        (t/is (= (:id a) (:common-ancestor-branch-id r)))
        (t/is (= (:id b) (:fork-branch-id r)))
        (t/is (= (:branch-file-id a) (:merge-base-file-id r)))
        (t/is (= (:source-snapshot-id b) (:merge-base-snapshot-id r)))
        (t/is (= (:source-revn b) (:merge-base-revn r)))))

    (t/testing "the query is symmetric"
      (let [r (:result (get-merge-base! profile (:id b) (:id a)))]
        (t/is (= "ok" (:status r)))
        (t/is (= (:id a) (:common-ancestor-branch-id r)))))

    (t/testing "siblings share Main as the common ancestor"
      (let [r (:result (get-merge-base! profile (:id a) (:id sibling)))]
        (t/is (= "ok" (:status r)))
        (t/is (= (:id main) (:common-ancestor-branch-id r)))
        (t/is (= (:id main) (:merge-base-file-id r)))))

    (t/testing "branches of different files are unrelated"
      (let [r (:result (get-merge-base! profile (:id a) (:id other-b)))]
        (t/is (= "unrelated" (:status r)))))

    (t/testing "an archived branch is inactive"
      (exec-one! "UPDATE logos_branch SET status = 'archived' WHERE id = ?"
                 (:id a))
      (let [r (:result (get-merge-base! profile (:id a) (:id b)))]
        (t/is (= "inactive" (:status r)))
        (t/is (= (:id a) (:inactive-branch-id r))))
      (exec-one! "UPDATE logos_branch SET status = 'active' WHERE id = ?"
                 (:id a)))

    (t/testing "a caller without read access gets unavailable, not an error"
      (let [outsider (th/create-profile* 2 {:is-active true})
            r        (:result (get-merge-base! outsider (:id a) (:id b)))]
        (t/is (= "unavailable" (:status r)))))))

(t/deftest merge-base-missing-history
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b" (:id a)))]

    ;; The fork snapshot for B lives on A's working file.
    (t/is (= "ok" (:status (:result (get-merge-base! profile (:id a) (:id b))))))

    ;; Removing the retained payload must not silently invent a merge base.
    (exec-one! "DELETE FROM file_data WHERE file_id = ? AND id = ?"
               (:branch-file-id a) (:source-snapshot-id b))
    (let [r (:result (get-merge-base! profile (:id a) (:id b)))]
      (t/is (= "missing-history" (:status r)))
      (t/is (= (:id a) (:common-ancestor-branch-id r)))
      (t/is (= (:id b) (:fork-branch-id r))))

    ;; A soft-deleted payload is treated the same way.
    (let [c (:result (create-branch! profile (:id main) "c" (:id a)))]
      (exec-one! "UPDATE file_data SET deleted_at = now()
                   WHERE file_id = ? AND id = ?"
                 (:branch-file-id a) (:source-snapshot-id c))
      (t/is (= "missing-history"
               (:status (:result (get-merge-base! profile (:id a) (:id c)))))))))

;; ---------------------------------------------------------------------------
;; P0-012B — Ancestry forgery and cycles
;; ---------------------------------------------------------------------------

(t/deftest ancestry-forgery-and-cycles
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        other   (create-file! profile (:default-project-id profile) "other")
        a       (:result (create-branch! profile (:id main) "a"))
        other-b (:result (create-branch! profile (:id other) "x"))]

    (t/testing "cross-lineage source branch is rejected"
      (t/is (th/ex-of-code? (:error (create-branch! profile (:id main) "forged"
                                                    (:id other-b)))
                            :object-not-found)))

    (t/testing "an unknown source branch is not-found"
      (t/is (th/ex-of-code? (:error (create-branch! profile (:id main) "ghost"
                                                    (uuid/next)))
                            :object-not-found)))

    (t/testing "an archived parent is rejected explicitly"
      (exec-one! "UPDATE logos_branch SET status = 'archived' WHERE id = ?"
                 (:id a))
      (t/is (th/ex-of-code? (:error (create-branch! profile (:id main) "from-archived"
                                                    (:id a)))
                            :branch-archived))
      (exec-one! "UPDATE logos_branch SET status = 'active' WHERE id = ?"
                 (:id a)))

    (t/testing "a forged ancestry cycle is rejected"
      ;; Force A to point at its own descendant B, forming A -> B -> A.
      (let [b (:result (create-branch! profile (:id main) "b" (:id a)))]
        (exec-one! "UPDATE logos_branch SET source_branch_id = ? WHERE id = ?"
                   (:id b) (:id a))
        (t/is (th/ex-of-code? (:error (create-branch! profile (:id main) "cyclic"
                                                      (:id a)))
                              :branch-ancestry-cycle))
        (exec-one! "UPDATE logos_branch SET source_branch_id = ? WHERE id = ?"
                   (:id main) (:id a))))))

(t/deftest ancestry-cross-organization-isolation
  (let [owner-1 (th/create-profile* 1 {:is-active true})
        owner-2 (th/create-profile* 2 {:is-active true})
        org-1   (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner-1)
                                       :name "Org One"}))
        org-2   (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner-2)
                                       :name "Org Two"}))
        proj-1  (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner-1)
                                       :organization-id (:id org-1)
                                       :team-id (:default-team-id owner-1)
                                       :name "Project One"}))
        proj-2  (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner-2)
                                       :organization-id (:id org-2)
                                       :team-id (:default-team-id owner-2)
                                       :name "Project Two"}))
        file-1  (create-file! owner-1 (:id proj-1) "org1-file")
        file-2  (create-file! owner-2 (:id proj-2) "org2-file")
        branch-1 (:result (create-branch! owner-1 (:id file-1) "one"))
        branch-2 (:result (create-branch! owner-2 (:id file-2) "two"))]

    ;; A branch id from another Organization cannot be used as a source.
    (t/is (th/ex-of-code? (:error (create-branch! owner-1 (:id file-1)
                                                  "forged" (:id branch-2)))
                          :object-not-found))
    ;; Nor can the other Organization read or merge against it.
    (t/is (th/ex-of-code? (:error (get-branch! owner-1 (:id branch-2)))
                          :object-not-found))
    (t/is (= "unavailable"
             (:status (:result (get-merge-base! owner-1 (:id branch-1)
                                                (:id branch-2))))))))

;; ---------------------------------------------------------------------------
;; P0-012B — Native File authorization on branch working files
;; ---------------------------------------------------------------------------

(t/deftest branch-working-file-native-authorization
  (let [owner    (th/create-profile* 1 {:is-active true})
        grantee  (th/create-profile* 2 {:is-active true})
        team-id  (:default-team-id owner)
        org      (:result (th/command! {::th/type :create-logos-organization
                                        ::rpc/profile-id (:id owner)
                                        :name "Native Org"}))
        project  (:result (th/command! {::th/type :create-logos-organization-project
                                        ::rpc/profile-id (:id owner)
                                        :organization-id (:id org)
                                        :team-id team-id
                                        :name "Native Project"}))
        file     (create-file! owner (:id project) "native-main")
        branch   (:result (create-branch! owner (:id file) "native-branch"))
        wfid     (:branch-file-id branch)]

    (t/testing "read-only grant reads the branch working file and thumbnails"
      (grant-project! (:id project) (:id grantee) false)
      (t/is (nil? (:error (th/command! {::th/type :get-file
                                        ::rpc/profile-id (:id grantee)
                                        :id wfid}))))
      (t/is (nil? (:error (th/command! {::th/type :get-file-object-thumbnails
                                        ::rpc/profile-id (:id grantee)
                                        :file-id wfid}))))
      ;; A read-only grant cannot write the branch working file.
      (let [working (exec-one! "SELECT revn, vern FROM file WHERE id = ?" wfid)]
        (t/is (th/ex-of-code?
               (:error (update-file! {:profile-id (:id grantee)
                                      :file-id wfid
                                      :revn (:revn working)
                                      :vern (:vern working)
                                      :changes [{:type :add-page
                                                 :name "denied"
                                                 :id (uuid/next)}]}))
               :object-not-found))))

    (t/testing "edit grant writes the branch working file"
      (exec-one! "UPDATE project_profile_rel SET can_edit = true
                   WHERE project_id = ? AND profile_id = ?"
                 (:id project) (:id grantee))
      (let [working (exec-one! "SELECT revn, vern FROM file WHERE id = ?" wfid)]
        (t/is (nil? (:error (update-file! {:profile-id (:id grantee)
                                           :file-id wfid
                                           :revn (:revn working)
                                           :vern (:vern working)
                                           :changes [{:type :add-page
                                                      :name "granted"
                                                      :id (uuid/next)}]}))))))

    (t/testing "revocation denies reads, writes and assets on the next request"
      (exec-one! "DELETE FROM project_profile_rel
                   WHERE project_id = ? AND profile_id = ?"
                 (:id project) (:id grantee))
      (t/is (th/ex-of-code? (:error (th/command! {::th/type :get-file
                                                  ::rpc/profile-id (:id grantee)
                                                  :id wfid}))
                            :object-not-found))
      (t/is (th/ex-of-code? (:error (th/command! {::th/type :get-file-object-thumbnails
                                                  ::rpc/profile-id (:id grantee)
                                                  :file-id wfid}))
                            :object-not-found))
      (let [working (exec-one! "SELECT revn, vern FROM file WHERE id = ?" wfid)]
        (t/is (th/ex-of-code?
               (:error (update-file! {:profile-id (:id grantee)
                                      :file-id wfid
                                      :revn (:revn working)
                                      :vern (:vern working)
                                      :changes [{:type :add-page
                                                 :name "revoked"
                                                 :id (uuid/next)}]}))
               :object-not-found))))

    (t/testing "a disabled Organization denies even the owner"
      (exec-one! "UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
                 (:id org))
      (t/is (th/ex-of-code? (:error (th/command! {::th/type :get-file
                                                  ::rpc/profile-id (:id owner)
                                                  :id wfid}))
                            :object-not-found))
      (exec-one! "UPDATE logos_organization SET status = 'active' WHERE id = ?"
                 (:id org)))

    (t/testing "standalone branch working files keep native permissions"
      (let [sa-owner   (th/create-profile* 3 {:is-active true})
            outsider   (th/create-profile* 4 {:is-active true})
            sa-file    (create-file! sa-owner (:default-project-id sa-owner)
                                     "sa-main")
            sa-branch  (:result (create-branch! sa-owner (:id sa-file) "sa-branch"))
            sa-wfid    (:branch-file-id sa-branch)]
        (t/is (nil? (:error (th/command! {::th/type :get-file
                                          ::rpc/profile-id (:id sa-owner)
                                          :id sa-wfid}))))
        (t/is (th/ex-of-code? (:error (th/command! {::th/type :get-file
                                                    ::rpc/profile-id (:id outsider)
                                                    :id sa-wfid}))
                              :object-not-found))))))

(t/deftest branch-working-file-subscription-revocation
  (let [owner     (th/create-profile* 1 {:is-active true})
        grantee   (th/create-profile* 2 {:is-active true})
        team-id   (:default-team-id owner)
        org       (:result (th/command! {::th/type :create-logos-organization
                                         ::rpc/profile-id (:id owner)
                                         :name "Sub Org"}))
        project   (:result (th/command! {::th/type :create-logos-organization-project
                                         ::rpc/profile-id (:id owner)
                                         :organization-id (:id org)
                                         :team-id team-id
                                         :name "Sub Project"}))
        file      (create-file! owner (:id project) "sub-main")
        branch    (:result (create-branch! owner (:id file) "sub-branch"))
        wfid      (:branch-file-id branch)
        state     (atom {})
        output-ch (sp/chan :buf (sp/dropping-buffer 8))
        wsp       {::util-ws/id (uuid/next)
                   ::util-ws/state state
                   ::util-ws/output-ch output-ch
                   ::ws/profile-id (:id grantee)
                   ::ws/session-id (uuid/next)}]
    (grant-project! (:id project) (:id grantee) true)
    ((get-method ws/handle-message :subscribe-file)
     th/*system* wsp {:file-id wfid})

    (t/is (= wfid (get-in @state [::ws/file-subscription :file-id])))

    ;; While authorized, a file message is delivered.
    (sp/put! (get-in @state [::ws/file-subscription :channel])
             {:type :file-change :file-id wfid})
    (t/is (= {:type :file-change :file-id wfid}
             (sp/take! output-ch 2000 ::timeout)))

    ;; Revoking the grant stops delivery and removes the subscription.
    (exec-one! "DELETE FROM project_profile_rel
                 WHERE project_id = ? AND profile_id = ?"
               (:id project) (:id grantee))
    (sp/put! (get-in @state [::ws/file-subscription :channel])
             {:type :file-change :file-id wfid})
    (t/is (= ::timeout (sp/take! output-ch 400 ::timeout)))

    (let [deadline (+ (System/currentTimeMillis) 2000)]
      (loop []
        (when (and (some? (::ws/file-subscription @state))
                   (< (System/currentTimeMillis) deadline))
          (Thread/sleep 25)
          (recur))))
    (t/is (nil? (::ws/file-subscription @state)))
    (sp/close! output-ch)))

;; ---------------------------------------------------------------------------
;; P0-012C — Three-way merge preview
;; ---------------------------------------------------------------------------

(t/deftest merge-preview-source-and-target-only
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        page    (default-page-id (:branch-file-id a))
        rect-id (uuid/next)
        _       (apply-changes! profile (:branch-file-id a)
                                [(add-rect-change page rect-id "rect")])
        pab     (:result (get-preview! profile (:id a) (:id b)))
        pba     (:result (get-preview! profile (:id b) (:id a)))]

    (t/is (= "ok" (:status pab)))
    (t/is (= "ok" (:status pba)))

    (t/testing "source-only addition"
      (let [c (change-for pab rect-id)]
        (t/is (= "source-only" (:kind c)))
        (t/is (= "added" (:op c)))))

    (t/testing "reversed direction is target-only"
      (let [c (change-for pba rect-id)]
        (t/is (= "target-only" (:kind c)))
        (t/is (= "added" (:op c)))))

    (t/testing "exact revisions compared"
      (t/is (= (:revn (exec-one! "SELECT revn FROM file WHERE id = ?"
                                 (:branch-file-id a)))
               (:source-revn pab)))
      (t/is (= (:revn (exec-one! "SELECT revn FROM file WHERE id = ?"
                                 (:branch-file-id b)))
               (:target-revn pab))))))

(t/deftest merge-preview-identical-change
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        new-id  (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 50)
                                 (add-rect-change page new-id "same")])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :x 50)
                                 (add-rect-change page new-id "same")])
        preview (:result (get-preview! profile (:id a) (:id b)))]

    (t/is (= "ok" (:status preview)))
    (t/testing "same property change on both sides is identical"
      (t/is (= "identical" (:kind (change-for preview rect-id)))))
    (t/testing "same addition on both sides is identical"
      (t/is (= "identical" (:kind (change-for preview new-id)))))))

(t/deftest merge-preview-independent-property-changes
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 100)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :name "renamed")])
        preview (:result (get-preview! profile (:id a) (:id b)))
        c       (change-for preview rect-id)]

    (t/is (= "ok" (:status preview)))
    (t/is (= "compatible" (:kind c)))
    (t/is (= #{:x :name} (set (:changed-keys c))))
    (t/is (empty? (:conflict-keys c)))))

(t/deftest merge-preview-conflicting-change
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 100)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :x 200)])
        preview (:result (get-preview! profile (:id a) (:id b)))
        c       (change-for preview rect-id)]

    (t/is (= "ok" (:status preview)))
    (t/is (= "conflict" (:kind c)))
    (t/is (= [:x] (vec (:conflict-keys c))))))

(t/deftest merge-preview-delete-edit-conflict
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(del-obj-change page rect-id)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :x 300)])
        preview (:result (get-preview! profile (:id a) (:id b)))
        c       (change-for preview rect-id)]

    (t/is (= "ok" (:status preview)))
    (t/is (= "conflict" (:kind c)))
    (t/is (= "delete-edit" (:op c)))))

(t/deftest merge-preview-nested-ancestry-and-base
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b" (:id a)))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 10)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :y 20)])
        preview (:result (get-preview! profile (:id a) (:id b)))
        base    (fsnap/get-branch-snapshot th/*system*
                                           (:merge-base-file-id preview)
                                           (:merge-base-snapshot-id preview))
        base-rect (get-in base [:data :pages-index page :objects rect-id])
        c       (change-for preview rect-id)]

    (t/is (= "ok" (:status preview)))
    (t/is (= (:id a) (:common-ancestor-branch-id preview)))

    (t/testing "the merge base is A's state when B forked, not A's current state"
      (t/is (= 0 (:x base-rect)))
      (t/is (= 0 (:y base-rect)))
      (t/is (= (:source-revn b) (:base-revn preview))))

    (t/testing "A changed x and B changed y after the fork: compatible"
      (t/is (= "compatible" (:kind c)))
      (t/is (= #{:x :y} (set (:changed-keys c)))))))

(t/deftest merge-preview-deterministic-and-stale
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        page    (default-page-id (:branch-file-id a))
        rect-id (uuid/next)
        _       (apply-changes! profile (:branch-file-id a)
                                [(add-rect-change page rect-id "rect")])
        p1      (:result (get-preview! profile (:id a) (:id b)))
        p2      (:result (get-preview! profile (:id a) (:id b)))]

    (t/testing "repeated requests on unchanged revisions are equivalent"
      (t/is (= p1 p2)))

    (t/testing "a branch change makes the earlier preview stale"
      (apply-changes! profile (:branch-file-id a)
                      [(set-attr-change page rect-id :x 500)])
      (let [p3 (:result (get-preview! profile (:id a) (:id b)))]
        (t/is (not= (:source-revn p1) (:source-revn p3)))
        (t/is (not= p1 p3))))))

(t/deftest merge-preview-missing-history
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        mb      (:result (get-merge-base! profile (:id a) (:id b)))
        _       (exec-one! "DELETE FROM file_data WHERE file_id = ? AND id = ?"
                           (:merge-base-file-id mb)
                           (:merge-base-snapshot-id mb))
        preview (:result (get-preview! profile (:id a) (:id b)))]

    (t/is (= "missing-history" (:status preview)))
    (t/is (= (:merge-base-snapshot-id mb) (:merge-base-snapshot-id preview)))))

(t/deftest merge-preview-inactive
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (exec-one! "UPDATE logos_branch SET status = 'archived' WHERE id = ?"
                           (:id a))
        preview (:result (get-preview! profile (:id a) (:id b)))]

    (t/is (= "inactive" (:status preview)))
    (t/is (= (:id a) (:inactive-branch-id preview)))))

(t/deftest merge-preview-unsupported-page-attribute
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        page    (default-page-id (:branch-file-id a))
        _       (apply-changes! profile (:branch-file-id a)
                                [{:type :mod-page :id page :background "#ff0000"}])
        preview (:result (get-preview! profile (:id a) (:id b)))
        entry   (some #(when (= "page" (:scope %)) %) (:changes preview))]

    (t/is (= "ok" (:status preview)))
    (t/is (= "unsupported" (:kind entry)))
    (t/is (contains? (set (:unsupported-keys entry)) :background))))

(t/deftest merge-preview-no-mutation
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        page    (default-page-id (:branch-file-id a))
        rect-id (uuid/next)
        _       (apply-changes! profile (:branch-file-id a)
                                [(add-rect-change page rect-id "rect")])
        before  (db-fingerprint)
        preview (:result (get-preview! profile (:id a) (:id b)))
        after   (db-fingerprint)]

    (t/is (= "ok" (:status preview)))
    (t/is (= before after))))

(t/deftest merge-preview-unauthorized-and-revocation
  (let [owner   (th/create-profile* 1 {:is-active true})
        grantee (th/create-profile* 2 {:is-active true})
        member  (th/create-profile* 3 {:is-active true})
        team-id (:default-team-id owner)
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name "Preview Org"}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name "Preview Project"}))
        file    (create-file! owner (:id project) "org-main")
        a       (:result (create-branch! owner (:id file) "a"))
        b       (:result (create-branch! owner (:id file) "b"))]

    (t/testing "team membership without a grant is denied"
      (add-team-member! team-id (:id member))
      (t/is (th/ex-of-code? (:error (get-preview! member (:id a) (:id b)))
                            :object-not-found)))

    (t/testing "an explicit project grant can preview"
      (grant-project! (:id project) (:id grantee) true)
      (t/is (= "ok" (:status (:result (get-preview! grantee (:id a) (:id b)))))))

    (t/testing "revocation denies on the next request"
      (exec-one! "DELETE FROM project_profile_rel
                   WHERE project_id = ? AND profile_id = ?"
                 (:id project) (:id grantee))
      (t/is (th/ex-of-code? (:error (get-preview! grantee (:id a) (:id b)))
                            :object-not-found)))

    (t/testing "an unrelated profile cannot probe the branches"
      (let [other (th/create-profile* 4 {:is-active true})]
        (t/is (th/ex-of-code? (:error (get-preview! other (:id a) (:id b)))
                              :object-not-found))))))

(t/deftest branch-create-records-consistent-source-revision
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page (uuid/next) "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        fork    (fork-snapshot-row (:source-snapshot-id a))
        working (exec-one! "SELECT revn FROM file WHERE id = ?"
                           (:branch-file-id a))
        snap    (fsnap/get-branch-snapshot th/*system*
                                           (:id main)
                                           (:source-snapshot-id a))]

    ;; The recorded source revision, the fork snapshot and the copied working
    ;; file all describe one logical source state.
    (t/is (= (:source-revn a) (:revn fork)))
    (t/is (= (:source-revn a) (:revn working)))
    (t/is (= (:source-revn a) (:revn snap)))
    (t/is (some? (:data snap)))))

(t/deftest fork-snapshot-retention-survives-gc-selection
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        snap-id (:source-snapshot-id a)]

    ;; The file_data and file_change GC queries only select dated rows; the
    ;; durable fork snapshot is never selected.
    (t/is (nil? (exec-one! "SELECT file_id FROM file_data
                             WHERE deleted_at IS NOT NULL
                               AND deleted_at <= now()
                               AND id = ?" snap-id)))
    (t/is (nil? (exec-one! "SELECT id FROM file_change
                             WHERE deleted_at IS NOT NULL
                               AND deleted_at <= now()
                               AND id = ?" snap-id)))

    ;; The payload still loads and decodes.
    (let [snap (fsnap/get-branch-snapshot th/*system* (:id main) snap-id)]
      (t/is (some? (:data snap)))
      (t/is (= (:revn snap) (:source-revn a))))))

(t/deftest merge-preview-different-fork-revisions
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        ;; Advance Main after A forked, then branch B from the newer state.
        _       (advance-main! profile (:id main)
                               [(set-attr-change page rect-id :x 99)])
        b       (:result (create-branch! profile (:id main) "b"))
        preview (:result (get-preview! profile (:id a) (:id b)))
        c       (change-for preview rect-id)]

    (t/is (= "ok" (:status preview)))

    (t/testing "the merge base is the older fork (A's), not the newer one"
      (t/is (= 1 (:base-revn preview)))
      (t/is (= (:source-revn a) (:base-revn preview))))

    (t/testing "B carries the post-fork Main change as a target-only change"
      (t/is (= "target-only" (:kind c)))
      (t/is (= [:x] (vec (:changed-keys c)))))))

(t/deftest merge-preview-unsupported-shape-reference
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :applied-tokens
                                                  {:x "spacing.small"})])
        preview (:result (get-preview! profile (:id a) (:id b)))
        c       (change-for preview rect-id)]

    (t/is (= "ok" (:status preview)))
    (t/is (= "unsupported" (:kind c)))
    (t/is (contains? (set (:unsupported-keys c)) :applied-tokens))))

(t/deftest merge-preview-same-branch-and-unrelated
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        other   (create-file! profile (:default-project-id profile) "other")
        a       (:result (create-branch! profile (:id main) "a"))
        x       (:result (create-branch! profile (:id other) "x"))]

    (t/is (= "same-branch"
             (:status (:result (get-preview! profile (:id a) (:id a))))))
    (t/is (= "unrelated"
             (:status (:result (get-preview! profile (:id a) (:id x))))))))

;; ---------------------------------------------------------------------------
;; P0-012D merge apply
;; ---------------------------------------------------------------------------

(defn- merge!
  ([profile preview]
   (merge! profile preview (:digest preview)))
  ([profile preview digest]
   (th/command! {::th/type :merge-logos-branch
                 ::rpc/profile-id (:id profile)
                 :source-branch-id (:source-branch-id preview)
                 :target-branch-id (:target-branch-id preview)
                 :source-revn (:source-revn preview)
                 :target-revn (:target-revn preview)
                 :base-revn (:base-revn preview)
                 :preview-digest digest})))

(defn- file-data
  [file-id]
  (:data (bfc/get-file th/*system* file-id :migrate? false :realize? true)))

(defn- obj-in
  [file-id page-id object-id]
  (get-in (file-data file-id) [:pages-index page-id :objects object-id]))

(defn- target-state
  "The mutable rows a failed or no-op merge must not change for a file."
  [file-id]
  {:file (main-file-snapshot file-id)
   :changes (exec-one! "SELECT count(*) AS n FROM file_change WHERE file_id = ?" file-id)
   :snapshots (exec-one! "SELECT count(*) AS n FROM file_change
                           WHERE file_id = ? AND created_by = 'system'" file-id)})

(t/deftest merge-apply-source-only-and-target-only
  (let [profile  (th/create-profile* 1 {:is-active true})
        main     (create-file! profile (:default-project-id profile) "main")
        a        (:result (create-branch! profile (:id main) "a"))
        b        (:result (create-branch! profile (:id main) "b"))
        page     (default-page-id (:branch-file-id a))
        rect-a   (uuid/next)
        rect-b   (uuid/next)
        _        (apply-changes! profile (:branch-file-id a)
                                 [(add-rect-change page rect-a "from-a")])
        _        (apply-changes! profile (:branch-file-id b)
                                 [(add-rect-change page rect-b "from-b")])
        before-a (main-file-snapshot (:branch-file-id a))
        b-revn   (:revn (exec-one! "SELECT revn FROM file WHERE id = ?"
                                   (:branch-file-id b)))
        preview  (:result (get-preview! profile (:id a) (:id b)))
        out      (merge! profile preview)
        result   (:result out)]

    (t/is (nil? (:error out)))
    (t/is (= "ok" (:status result)))
    (t/is (= (inc b-revn) (:new-target-revn result)))

    (t/testing "source-only addition applied"
      (t/is (some? (obj-in (:branch-file-id b) page rect-a))))

    (t/testing "target-only addition preserved"
      (t/is (some? (obj-in (:branch-file-id b) page rect-b))))

    (t/testing "source branch untouched"
      (t/is (= before-a (main-file-snapshot (:branch-file-id a)))))

    (t/testing "readable through the native get-file command"
      (let [got (:result (th/command! {::th/type :get-file
                                       ::rpc/profile-id (:id profile)
                                       :id (:branch-file-id b)}))]
        (t/is (some? (get-in got [:data :pages-index page :objects rect-a])))
        (t/is (some? (get-in got [:data :pages-index page :objects rect-b])))))))

(t/deftest merge-compatible-independent-changes
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 100)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :name "renamed")])
        preview (:result (get-preview! profile (:id a) (:id b)))
        out     (merge! profile preview)
        merged  (obj-in (:branch-file-id b) page rect-id)]

    (t/is (nil? (:error out)))
    (t/is (= "ok" (:status (:result out))))
    (t/is (= 100 (:x merged)))
    (t/is (= "renamed" (:name merged)))))

(t/deftest merge-identical-is-noop
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        new-id  (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 50)
                                 (add-rect-change page new-id "same")])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :x 50)
                                 (add-rect-change page new-id "same")])
        before  (target-state (:branch-file-id b))
        preview (:result (get-preview! profile (:id a) (:id b)))
        out     (merge! profile preview)]

    (t/is (nil? (:error out)))
    (t/is (= "no-op" (:status (:result out))))
    (t/is (= (:target-revn preview) (:new-target-revn (:result out))))

    (t/testing "a no-op merge writes nothing"
      (t/is (= before (target-state (:branch-file-id b)))))))

(t/deftest merge-conflict-rejected-without-writes
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 100)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :x 200)])
        preview (:result (get-preview! profile (:id a) (:id b)))
        before  (target-state (:branch-file-id b))
        out     (merge! profile preview)]

    (t/is (= 1 (get-in preview [:summary :conflict])))
    (t/is (th/ex-of-code? (:error out) :merge-preview-conflict))
    (t/is (= before (target-state (:branch-file-id b))))))

(t/deftest merge-unsupported-rejected
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        page    (default-page-id (:branch-file-id a))
        _       (apply-changes! profile (:branch-file-id a)
                                [{:type :mod-page :id page :background "#ff0000"}])
        preview (:result (get-preview! profile (:id a) (:id b)))
        before  (target-state (:branch-file-id b))
        out     (merge! profile preview)]

    (t/is (= 1 (get-in preview [:summary :unsupported])))
    (t/is (th/ex-of-code? (:error out) :merge-preview-unsupported))
    (t/is (= before (target-state (:branch-file-id b))))))

(t/deftest merge-truncated-preview-rejected
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        page    (default-page-id (:branch-file-id a))
        changes (mapv (fn [i] (add-rect-change page (uuid/next) (str "r" i)))
                      (range 501))
        _       (apply-changes! profile (:branch-file-id a) changes)
        preview (:result (get-preview! profile (:id a) (:id b)))
        before  (target-state (:branch-file-id b))
        out     (merge! profile preview)]

    (t/is (true? (:truncated? preview)))
    (t/is (th/ex-of-code? (:error out) :merge-preview-truncated))
    (t/is (= before (target-state (:branch-file-id b))))))

(t/deftest merge-stale-source-and-target
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 1)])
        preview (:result (get-preview! profile (:id a) (:id b)))]

    (t/testing "source advances after preview"
      (apply-changes! profile (:branch-file-id a)
                      [(set-attr-change page rect-id :y 2)])
      (let [before (target-state (:branch-file-id b))
            out    (merge! profile preview)]
        (t/is (th/ex-of-code? (:error out) :merge-preview-stale))
        (t/is (= before (target-state (:branch-file-id b))))))

    (t/testing "target advances after preview"
      (let [preview2 (:result (get-preview! profile (:id a) (:id b)))]
        (apply-changes! profile (:branch-file-id b)
                        [(set-attr-change page rect-id :opacity 0.5)])
        (let [before (target-state (:branch-file-id b))
              out    (merge! profile preview2)]
          (t/is (th/ex-of-code? (:error out) :merge-preview-stale))
          (t/is (= before (target-state (:branch-file-id b)))))))))

(t/deftest merge-concurrent-update-rejected
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 10)])
        preview (:result (get-preview! profile (:id a) (:id b)))]

    ;; A concurrent client edits the target through the native update path.
    (apply-changes! profile (:branch-file-id b)
                    [(set-attr-change page rect-id :name "concurrent")])
    (let [before (target-state (:branch-file-id b))
          out    (merge! profile preview)]
      (t/is (th/ex-of-code? (:error out) :merge-preview-stale))
      (t/is (= before (target-state (:branch-file-id b)))))))

(t/deftest merge-unauthorized-and-revocation
  (let [owner   (th/create-profile* 1 {:is-active true})
        grantee (th/create-profile* 2 {:is-active true})
        member  (th/create-profile* 3 {:is-active true})
        team-id (:default-team-id owner)
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name "Merge Org"}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name "Merge Project"}))
        file    (create-file! owner (:id project) "org-main")
        a       (:result (create-branch! owner (:id file) "a"))
        b       (:result (create-branch! owner (:id file) "b"))
        page    (default-page-id (:branch-file-id a))
        _       (apply-changes! owner (:branch-file-id a)
                                [(add-rect-change page (uuid/next) "rect")])
        preview (:result (get-preview! owner (:id a) (:id b)))]

    (t/testing "team membership without a grant is denied"
      (add-team-member! team-id (:id member))
      (t/is (th/ex-of-code? (:error (merge! member preview)) :object-not-found)))

    (t/testing "a read-only grant can preview but cannot merge"
      (grant-project! (:id project) (:id grantee) false)
      (t/is (= "ok" (:status (:result (get-preview! grantee (:id a) (:id b))))))
      (t/is (th/ex-of-code? (:error (merge! grantee preview)) :object-not-found)))

    (t/testing "an edit grant can merge"
      (exec-one! "UPDATE project_profile_rel SET can_edit = true
                   WHERE project_id = ? AND profile_id = ?"
                 (:id project) (:id grantee))
      (let [out (merge! grantee preview)]
        (t/is (nil? (:error out)))
        (t/is (= "ok" (:status (:result out))))))

    (t/testing "revocation denies the next merge"
      (exec-one! "DELETE FROM project_profile_rel
                   WHERE project_id = ? AND profile_id = ?"
                 (:id project) (:id grantee))
      (t/is (th/ex-of-code? (:error (merge! grantee preview)) :object-not-found)))

    (t/testing "a disabled Organization denies everyone"
      (exec-one! "UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
                 (:id org))
      (t/is (th/ex-of-code? (:error (merge! owner preview)) :object-not-found)))))

(t/deftest merge-main-target-rejected
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        a       (:result (create-branch! profile (:id main) "a"))
        page    (default-page-id (:branch-file-id a))
        _       (apply-changes! profile (:branch-file-id a)
                                [(add-rect-change page (uuid/next) "rect")])
        preview (:result (get-preview! profile (:id a) (:id main)))]

    (t/is (= "ok" (:status preview)))
    (t/is (th/ex-of-code? (:error (merge! profile preview)) :merge-target-is-main))))

(t/deftest merge-native-revision-snapshot-audit
  (let [profile   (th/create-profile* 1 {:is-active true})
        main      (create-file! profile (:default-project-id profile) "main")
        a         (:result (create-branch! profile (:id main) "a"))
        b         (:result (create-branch! profile (:id main) "b"))
        page      (default-page-id (:branch-file-id a))
        rect-id   (uuid/next)
        _         (apply-changes! profile (:branch-file-id a)
                                  [(add-rect-change page rect-id "rect")])
        preview   (:result (get-preview! profile (:id a) (:id b)))
        out       (merge! profile preview)
        result    (:result out)
        b-file-id (:branch-file-id b)
        new-revn  (:new-target-revn result)
        file-row  (exec-one! "SELECT revn FROM file WHERE id = ?" b-file-id)
        xlog      (exec-one! "SELECT revn, changes FROM file_change
                               WHERE file_id = ? AND revn = ? AND changes IS NOT NULL"
                             b-file-id new-revn)
        snap      (exec-one! "SELECT id, revn, label, created_by, deleted_at
                               FROM file_change
                              WHERE file_id = ? AND id = ?"
                             b-file-id (:merge-snapshot-id result))
        snap-file (fsnap/get-merge-result th/*system* b-file-id (:id snap))]

    (t/is (nil? (:error out)))

    (t/testing "native revision increments by one"
      (t/is (= new-revn (:revn file-row)))
      (t/is (= (inc (:target-revn result)) new-revn)))

    (t/testing "the change xlog records the merge at the new revision"
      (t/is (= new-revn (:revn xlog)))
      (t/is (some? (:changes xlog))))

    (t/testing "a durable merge result captures the merged state"
      (t/is (= "merge" (:created-by snap)))
      (t/is (= new-revn (:revn snap)))
      (t/is (nil? (:deleted-at snap)))
      (t/is (some? (get-in (:data snap-file) [:pages-index page :objects rect-id]))))

    (t/testing "the snapshot label records source and target identity"
      (t/is (cstr/includes? (:label snap) (str (:id a))))
      (t/is (cstr/includes? (:label snap) (str (:id b)))))))

(t/deftest merge-deletion-and-page-changes
  (let [profile  (th/create-profile* 1 {:is-active true})
        main     (create-file! profile (:default-project-id profile) "main")
        page     (default-page-id (:id main))
        rect-id  (uuid/next)
        _        (apply-changes! profile (:id main)
                                 [(add-rect-change page rect-id "rect")])
        a        (:result (create-branch! profile (:id main) "a"))
        b        (:result (create-branch! profile (:id main) "b"))
        new-page (uuid/next)
        _        (apply-changes! profile (:branch-file-id a)
                                 [(del-obj-change page rect-id)
                                  {:type :add-page :id new-page :name "extra"}])
        preview  (:result (get-preview! profile (:id a) (:id b)))
        out      (merge! profile preview)
        b-data   (file-data (:branch-file-id b))]

    (t/is (nil? (:error out)))
    (t/is (= "ok" (:status (:result out))))

    (t/testing "source deletion applied"
      (t/is (nil? (get-in b-data [:pages-index page :objects rect-id]))))

    (t/testing "source page addition applied"
      (t/is (some? (get-in b-data [:pages-index new-page])))
      (t/is (some (fn [p] (= p new-page)) (:pages b-data))))))

(t/deftest merge-standalone-file-behavior-preserved
  (let [profile (th/create-profile* 1 {:is-active true})
        file    (create-file! profile (:default-project-id profile) "solo")
        page    (default-page-id (:id file))
        rect-id (uuid/next)
        out     (apply-changes! profile (:id file)
                                [(add-rect-change page rect-id "rect")])]

    (t/is (nil? (:error out)))
    (t/is (some? (obj-in (:id file) page rect-id)))

    (t/testing "native get-file still returns the updated standalone file"
      (let [got (:result (th/command! {::th/type :get-file
                                       ::rpc/profile-id (:id profile)
                                       :id (:id file)}))]
        (t/is (some? (get-in got [:data :pages-index page :objects rect-id])))))))

;; ---------------------------------------------------------------------------
;; P0-013A — Durable merge history and repeatable merge
;; ---------------------------------------------------------------------------

(defn- merge-ledger-rows
  [file-id]
  (exec! "SELECT id, base_kind, base_merge_id, base_snapshot_id,
                 checkpoint_snapshot_id, result_snapshot_id,
                 source_revn, target_revn, base_revn,
                 new_target_revn, kind
            FROM logos_branch_merge
           WHERE file_id = ?
           ORDER BY created_at ASC, id ASC" file-id))

(defn- merge-snapshot-count
  "Count durable source checkpoints and target results across the isolated DB."
  []
  (:n (exec-one! "SELECT count(*) AS n FROM file_change
                   WHERE created_by = 'merge'")))

(defn- ledger-count
  [file-id]
  (:n (exec-one! "SELECT count(*) AS n FROM logos_branch_merge
                   WHERE file_id = ?" file-id)))

(t/deftest durable-first-and-repeat-merge
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        first-preview (:result (get-preview! profile (:id a) (:id b)))
        first-out     (merge! profile first-preview)]

    (t/testing "first merge uses the original fork base"
      (t/is (nil? (:error first-out)))
      (t/is (= "ok" (:status (:result first-out))))
      (t/is (= "fork" (:base-kind (:result first-out))))
      (t/is (nil? (:merge-history-id (:result first-out))))
      (t/is (= 2 (:x (obj-in (:branch-file-id b) page rect-id)))))

    (t/testing "a no-change repeat preview uses the durable checkpoint"
      (let [preview (:result (get-preview! profile (:id a) (:id b)))]
        (t/is (= "ok" (:status preview)))
        (t/is (= "merge" (:base-kind preview)))
        (t/is (= (:merge-id (:result first-out)) (:merge-history-id preview)))
        (t/is (nil? (get-in preview [:summary :conflict])))
        (t/is (nil? (get-in preview [:summary :source-only])))
        (let [out (merge! profile preview)]
          (t/is (nil? (:error out)))
          (t/is (= "no-op" (:status (:result out)))))))

    (t/testing "a no-op merge creates no misleading history"
      (t/is (= 1 (ledger-count (:id main))))
      (t/is (= 2 (merge-snapshot-count)))
      (t/is (some? (:result-snapshot-id (first (merge-ledger-rows (:id main)))))))

    (t/testing "advancing the source merges only the new change"
      (apply-changes! profile (:branch-file-id a)
                      [(set-attr-change page rect-id :x 3)])
      (let [preview (:result (get-preview! profile (:id a) (:id b)))
            out     (merge! profile preview)]
        (t/is (= "merge" (:base-kind preview)))
        (t/is (nil? (get-in preview [:summary :conflict])))
        (t/is (= 1 (get-in preview [:summary :source-only])))
        (t/is (nil? (:error out)))
        (t/is (= "ok" (:status (:result out))))
        (t/is (= 3 (:x (obj-in (:branch-file-id b) page rect-id))))))

    (t/testing "the ledger records a directed chain of merges"
      (let [rows (merge-ledger-rows (:id main))]
        (t/is (= 2 (count rows)))
        (t/is (= "fork" (:base-kind (first rows))))
        (t/is (= "merge" (:base-kind (second rows))))
        (t/is (= (:id (first rows)) (:base-merge-id (second rows))))
        (t/is (every? (comp some? :checkpoint-snapshot-id) rows))))))

(t/deftest repeat-merge-preserves-target-only-changes
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :y 5)])
        out1    (merge! profile (:result (get-preview! profile (:id a) (:id b))))]

    (t/is (nil? (:error out1)))
    (t/is (= 2 (:x (obj-in (:branch-file-id b) page rect-id))))
    (t/is (= 5 (:y (obj-in (:branch-file-id b) page rect-id))))

    (t/testing "a later source advance keeps the target-only edit"
      (apply-changes! profile (:branch-file-id a)
                      [(set-attr-change page rect-id :x 3)])
      (let [out (merge! profile (:result (get-preview! profile (:id a) (:id b))))]
        (t/is (nil? (:error out)))
        (t/is (= 3 (:x (obj-in (:branch-file-id b) page rect-id))))
        (t/is (= 5 (:y (obj-in (:branch-file-id b) page rect-id))))))

    (t/testing "a target edit after the merge survives the next merge"
      (apply-changes! profile (:branch-file-id b)
                      [(set-attr-change page rect-id :y 6)])
      (apply-changes! profile (:branch-file-id a)
                      [(set-attr-change page rect-id :x 4)])
      (let [preview (:result (get-preview! profile (:id a) (:id b)))
            out     (merge! profile preview)]
        (t/is (nil? (:error out)))
        (t/is (= 4 (:x (obj-in (:branch-file-id b) page rect-id))))
        (t/is (= 6 (:y (obj-in (:branch-file-id b) page rect-id))))))))

(t/deftest repeat-merge-conflict-is-blocked
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (merge! profile (:result (get-preview! profile (:id a) (:id b))))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 3)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :x 9)])
        before  (target-state (:branch-file-id b))
        preview (:result (get-preview! profile (:id a) (:id b)))
        out     (merge! profile preview)]

    (t/is (= "merge" (:base-kind preview)))
    (t/is (= 1 (get-in preview [:summary :conflict])))
    (t/is (th/ex-of-code? (:error out) :merge-preview-conflict))
    (t/is (= before (target-state (:branch-file-id b))))
    (t/is (= 1 (ledger-count (:id main))))))

(t/deftest reversed-merge-direction-is-correct
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :y 5)])
        _       (merge! profile (:result (get-preview! profile (:id a) (:id b))))
        preview (:result (get-preview! profile (:id b) (:id a)))
        out     (merge! profile preview)]

    (t/testing "the reverse direction uses the pair's last shared checkpoint"
      (t/is (= "merge" (:base-kind preview)))
      (t/is (nil? (:error out)))
      (t/is (= "ok" (:status (:result out)))))

    (t/testing "the reverse merge brings only the target branch's change"
      (t/is (= 2 (:x (obj-in (:branch-file-id a) page rect-id))))
      (t/is (= 5 (:y (obj-in (:branch-file-id a) page rect-id)))))))

(t/deftest repeat-merge-survives-system-snapshot-expiry
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (merge! profile (:result (get-preview! profile (:id a) (:id b))))]

    ;; Simulate the native retention window expiring every system snapshot.
    (exec! "UPDATE file_change SET deleted_at = now() - interval '1 day'
             WHERE created_by = 'system'")

    (t/testing "the durable checkpoint survives system snapshot expiry"
      (apply-changes! profile (:branch-file-id a)
                      [(set-attr-change page rect-id :x 3)])
      (let [preview (:result (get-preview! profile (:id a) (:id b)))
            out     (merge! profile preview)]
        (t/is (= "merge" (:base-kind preview)))
        (t/is (nil? (:error out)))
        (t/is (= 3 (:x (obj-in (:branch-file-id b) page rect-id))))))))

(t/deftest missing-merge-checkpoint-blocks-the-merge
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (merge! profile (:result (get-preview! profile (:id a) (:id b))))
        row     (first (merge-ledger-rows (:id main)))
        before  (target-state (:branch-file-id b))]

    ;; Mark the durable checkpoint unavailable.
    (exec! "UPDATE file_change SET deleted_at = now() WHERE id = ?"
           (:checkpoint-snapshot-id row))

    (let [preview (:result (get-preview! profile (:id a) (:id b)))
          ;; A missing-history preview carries no revisions or digest, so
          ;; submit the merge directly; the status check fires first.
          out     (th/command! {::th/type :merge-logos-branch
                                ::rpc/profile-id (:id profile)
                                :source-branch-id (:id a)
                                :target-branch-id (:id b)
                                :source-revn 0
                                :target-revn 0
                                :base-revn 0
                                :preview-digest "missing-history"})]
      (t/is (= "missing-history" (:status preview)))
      (t/is (th/ex-of-code? (:error out) :merge-missing-history))
      (t/is (= before (target-state (:branch-file-id b)))))))

(t/deftest stale-preview-after-new-merge-is-rejected
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (merge! profile (:result (get-preview! profile (:id a) (:id b))))
        stale   (:result (get-preview! profile (:id a) (:id b)))]
    ;; A second merge moves the durable history forward.
    (apply-changes! profile (:branch-file-id a)
                    [(set-attr-change page rect-id :x 3)])
    (merge! profile (:result (get-preview! profile (:id a) (:id b))))

    (let [fresh (:result (get-preview! profile (:id a) (:id b)))
          out   (merge! profile stale)]
      (t/is (not= (:digest stale) (:digest fresh)))
      (t/is (th/ex-of-code? (:error out) :merge-preview-stale)))))

;; ---------------------------------------------------------------------------
;; P0-013A-R1 — Merge history safety and integration cursor
;; ---------------------------------------------------------------------------

(t/deftest reverse-merge-after-revert-preserves-the-revert
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (merge! profile (:result (get-preview! profile (:id a) (:id b))))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 1)])
        preview (:result (get-preview! profile (:id b) (:id a)))
        out     (merge! profile preview)]

    (t/testing "the reverse base is the pair's last shared checkpoint"
      (t/is (= "merge" (:base-kind preview)))
      (t/is (nil? (get-in preview [:summary :conflict]))))

    (t/testing "the revert is a target-only change, not a source overwrite"
      (t/is (nil? (get-in preview [:summary :source-only])))
      (t/is (= 1 (get-in preview [:summary :target-only])))
      (t/is (nil? (:error out)))
      (t/is (= "no-op" (:status (:result out)))))

    (t/testing "the intentional revert survives the reverse merge"
      (t/is (= 1 (:x (obj-in (:branch-file-id a) page rect-id))))
      (t/is (= 2 (:x (obj-in (:branch-file-id b) page rect-id))))
      ;; A true no-change retry records no new history.
      (t/is (= 1 (ledger-count (:id main)))))))

(t/deftest noop-acknowledgement-advances-the-integration-cursor
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (apply-changes! profile (:branch-file-id b)
                                [(set-attr-change page rect-id :x 2)])
        first-preview (:result (get-preview! profile (:id a) (:id b)))
        first-out     (merge! profile first-preview)
        b-revn        (:revn (exec-one! "SELECT revn FROM file WHERE id = ?"
                                        (:branch-file-id b)))]

    (t/testing "an identical change merges as a no-op but is acknowledged"
      (t/is (= 1 (get-in first-preview [:summary :identical])))
      (t/is (nil? (:error first-out)))
      (t/is (= "no-op" (:status (:result first-out))))
      (t/is (= "no-op" (:kind (:result first-out))))
      (t/is (some? (:checkpoint-snapshot-id (:result first-out))))
      (let [rows (merge-ledger-rows (:id main))]
        (t/is (= 1 (count rows)))
        (t/is (= "no-op" (:kind (first rows))))))

    (t/testing "the no-op acknowledgement never bumps the target revision"
      (t/is (= b-revn (:revn (exec-one! "SELECT revn FROM file WHERE id = ?"
                                        (:branch-file-id b))))))

    (t/testing "a fresh retry is a true no-change no-op with no new history"
      (let [preview (:result (get-preview! profile (:id a) (:id b)))
            out     (merge! profile preview)]
        (t/is (= "merge" (:base-kind preview)))
        (t/is (nil? (get-in preview [:summary :conflict])))
        (t/is (= "no-op" (:status (:result out))))
        (t/is (= 1 (ledger-count (:id main))))))

    (t/testing "a stale preview from before the acknowledgement is rejected"
      (let [out (merge! profile first-preview)]
        (t/is (th/ex-of-code? (:error out) :merge-preview-stale))
        (t/is (= 1 (ledger-count (:id main))))))

    (t/testing "advancing the source merges only the new change, no conflict"
      (apply-changes! profile (:branch-file-id a)
                      [(set-attr-change page rect-id :x 3)])
      (let [preview (:result (get-preview! profile (:id a) (:id b)))
            out     (merge! profile preview)]
        (t/is (= "merge" (:base-kind preview)))
        (t/is (nil? (get-in preview [:summary :conflict])))
        (t/is (= 1 (get-in preview [:summary :source-only])))
        (t/is (nil? (:error out)))
        (t/is (= "ok" (:status (:result out))))
        (t/is (= 3 (:x (obj-in (:branch-file-id b) page rect-id))))
        (t/is (= 2 (ledger-count (:id main))))))))

(t/deftest three-branch-history-blocks-an-unprovable-base
  (let [profile (th/create-profile* 1 {:is-active true})
        main    (create-file! profile (:default-project-id profile) "main")
        page    (default-page-id (:id main))
        rect-id (uuid/next)
        _       (apply-changes! profile (:id main)
                                [(add-rect-change page rect-id "rect")])
        a       (:result (create-branch! profile (:id main) "a"))
        b       (:result (create-branch! profile (:id main) "b"))
        c       (:result (create-branch! profile (:id main) "c"))
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 2)])
        _       (merge! profile (:result (get-preview! profile (:id a) (:id b))))
        _       (merge! profile (:result (get-preview! profile (:id b) (:id c))))
        ;; A reverts, so a fork-base merge C -> A would silently overwrite it.
        _       (apply-changes! profile (:branch-file-id a)
                                [(set-attr-change page rect-id :x 1)])
        before  (target-state (:branch-file-id a))
        preview (:result (get-preview! profile (:id c) (:id a)))
        ;; An unsafe-base preview carries no revisions or digest, so submit
        ;; the merge directly; the status check fires before the stale check.
        out     (th/command! {::th/type :merge-logos-branch
                              ::rpc/profile-id (:id profile)
                              :source-branch-id (:id c)
                              :target-branch-id (:id a)
                              :source-revn 0
                              :target-revn 0
                              :base-revn 0
                              :preview-digest "unsafe-base"})]

    (t/testing "the pair has no direct history but both branches merged"
      (t/is (= "unsafe-base" (:status preview)))
      (t/is (nil? (:digest preview))))

    (t/testing "the unsafe reverse merge is rejected before any mutation"
      (t/is (th/ex-of-code? (:error out) :merge-unsafe-base))
      (t/is (= before (target-state (:branch-file-id a))))
      (t/is (= 1 (:x (obj-in (:branch-file-id a) page rect-id)))))))
