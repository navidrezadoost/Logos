;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-main-protection-test
  "P0-013C protected Main.

  Runs the real RPC pipeline against isolated PostgreSQL. A File becomes a
  protected Main when its lineage row exists; every native content write and
  every destructive File command must then fail closed, including for the
  Project owner and admin, and regardless of the feature flag state."
  (:require
   [app.binfile.common :as bfc]
   [app.common.features :as cfeat]
   [app.common.flags :as flags]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.fdata :as fdata]
   [app.features.logos-main-protection :as mp]
   [app.rpc :as-alias rpc]
   [app.rpc.permissions :as perms]
   [app.srepl.helpers :as srepl.helpers]
   [backend-tests.helpers :as th]
   [clojure.test :as t]))

(t/use-fixtures :once
  (partial th/init-config [:enable-logos-branches
                           :enable-logos-organizations
                           :enable-logos-organization-projects
                           :enable-logos-branch-reviews])
  th/init-system)

(defn- reset-database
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

(defn- exec-one! [sql & params]
  (db/exec-one! th/*pool* (into [sql] params)))

(defn- create-file!
  [profile project-id name]
  (th/create-file* 1 {:id (uuid/next)
                      :profile-id (:id profile)
                      :project-id project-id
                      :name name}))

(defn- create-branch!
  [profile file-id name]
  (th/command! {::th/type :create-logos-branch
                ::rpc/profile-id (:id profile)
                :file-id file-id
                :name name}))

(defn- grant-project!
  [project-id profile-id role]
  (let [flags (case role
                "project-owner"  [true true true]
                "project-admin"  [false true true]
                "project-editor" [false false true])]
    (exec-one! "INSERT INTO project_profile_rel
                   (profile_id, project_id, is_owner, is_admin, can_edit)
                VALUES (?, ?, ?, ?, ?)"
               profile-id project-id (nth flags 0) (nth flags 1) (nth flags 2))))

(defn- create-org-project!
  [owner]
  (let [team-id (:default-team-id owner)
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name (str "Protect Org " (uuid/next))}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name (str "Protect Project " (uuid/next))}))]
    {:org org :project project :team-id team-id}))

(defn- default-page-id
  [file-id]
  (-> (bfc/get-file th/*system* file-id :migrate? false :realize? true)
      :data :pages first))

(defn- update-file!
  ([profile file-id changes] (update-file! profile file-id changes {}))
  ([profile file-id changes extra]
   (let [{:keys [revn vern]} (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                                        file-id)]
     (th/command! (merge {::th/type :update-file
                          ::rpc/profile-id (:id profile)
                          :id file-id
                          :session-id (uuid/next)
                          :revn revn
                          :vern vern
                          :features cfeat/supported-features
                          :changes changes}
                         extra)))))

(defn- rename-page!
  [profile file-id page-id name]
  (update-file! profile file-id [{:type :mod-page :id page-id :name name}]))

(defn- main-state
  [file-id]
  (exec-one! "SELECT f.revn, f.modified_at, md5(fd.data) AS hash
                FROM file AS f
                JOIN file_data AS fd ON (fd.file_id = f.id AND fd.id = f.id)
               WHERE f.id = ?" file-id))

(defn- change-count
  [file-id]
  (:n (exec-one! "SELECT count(*) AS n FROM file_change WHERE file_id = ?" file-id)))

(defn- org-fixture
  []
  (let [owner (th/create-profile* 1 {:is-active true})
        {:keys [org project team-id]} (create-org-project! owner)
        file  (create-file! owner (:id project) "protected-main")]
    {:owner owner :org org :project project :team-id team-id :file file}))

;; ---------------------------------------------------------------------------
;; The durable marker
;; ---------------------------------------------------------------------------

(t/deftest protection-follows-the-lineage-row
  (let [{:keys [owner file]} (org-fixture)]
    (t/is (nil? (mp/main-branch-id th/*pool* (:id file))))
    (t/is (false? (mp/protected-main? th/*pool* (:id file))))

    (let [branch (:result (create-branch! owner (:id file) "feature"))]
      (t/is (some? branch))
      ;; The Main row is written in the same transaction as the branch, so
      ;; the File is protected from the moment the lineage exists.
      (t/is (= (:id file) (mp/main-branch-id th/*pool* (:id file))))
      (t/is (true? (mp/protected-main? th/*pool* (:id file))))
      (t/is (nil? (mp/main-branch-id th/*pool* (:branch-file-id branch)))))))

;; ---------------------------------------------------------------------------
;; Direct native writes
;; ---------------------------------------------------------------------------

(t/deftest direct-update-to-protected-main-is-denied
  (let [{:keys [owner file]} (org-fixture)
        page-id (default-page-id (:id file))]
    (create-branch! owner (:id file) "feature")
    (let [before (main-state (:id file))
          count-before (change-count (:id file))
          out    (rename-page! owner (:id file) page-id "blocked")]
      (t/is (th/ex-of-code? (:error out) :main-protected))
      (t/is (= before (main-state (:id file))))
      (t/is (= count-before (change-count (:id file)))))))

(t/deftest project-owner-and-admin-cannot-bypass
  (let [{:keys [owner project file]} (org-fixture)
        admin  (th/create-profile* 2 {:is-active true})
        page-id (default-page-id (:id file))]
    (grant-project! (:id project) (:id admin) "project-admin")
    (create-branch! owner (:id file) "feature")
    (let [before (main-state (:id file))]
      ;; The owner created the lineage and still cannot edit Main.
      (t/is (th/ex-of-code? (:error (rename-page! owner (:id file) page-id "owner"))
                            :main-protected))
      ;; A direct Project admin cannot either.
      (t/is (th/ex-of-code? (:error (rename-page! admin (:id file) page-id "admin"))
                            :main-protected))
      (t/is (= before (main-state (:id file)))))))

(t/deftest non-main-branch-editing-remains-functional
  (let [{:keys [owner file]} (org-fixture)
        branch (:result (create-branch! owner (:id file) "feature"))
        page-id (default-page-id (:id file))
        out (rename-page! owner (:branch-file-id branch) page-id "branch edit")]
    (t/is (nil? (:error out)) (pr-str out))
    (t/is (= "branch edit"
             (-> (bfc/get-file th/*system* (:branch-file-id branch)
                               :migrate? false :realize? true)
                 :data :pages-index (get page-id) :name)))))

(t/deftest standalone-file-without-lineage-remains-editable
  (let [owner (th/create-profile* 1 {:is-active true})
        team-id (:default-team-id owner)
        project (:result (th/command! {::th/type :create-project
                                       ::rpc/profile-id (:id owner)
                                       :team-id team-id
                                       :name (str "Standalone " (uuid/next))}))
        file  (create-file! owner (:id project) "standalone")
        page-id (default-page-id (:id file))
        out   (rename-page! owner (:id file) page-id "native edit")]
    (t/is (nil? (:error out)) (pr-str out))
    (t/is (= "native edit"
             (-> (bfc/get-file th/*system* (:id file) :migrate? false :realize? true)
                 :data :pages-index (get page-id) :name)))))

(t/deftest feature-flag-state-cannot-remove-protection
  (let [{:keys [owner file]} (org-fixture)
        page-id (default-page-id (:id file))]
    (create-branch! owner (:id file) "feature")
    (let [before (main-state (:id file))]
      ;; Turning the Branch and Review gates off must not re-open Main.
      (with-redefs [cf/flags (flags/parse flags/default [])]
        (t/is (th/ex-of-code? (:error (rename-page! owner (:id file) page-id "off"))
                              :object-not-found)))
      (t/is (= before (main-state (:id file)))))))

(t/deftest disabled-organization-and-branch-gates-hide-scoped-files
  (let [{:keys [owner file]} (org-fixture)
        branch (:result (create-branch! owner (:id file) "feature"))
        profile-id (:id owner)]
    (with-redefs [cf/flags (disj cf/flags :logos-organizations)]
      (t/is (nil? (perms/get-file-read-permissions th/*pool* profile-id (:id file))))
      (t/is (nil? (perms/get-file-read-permissions th/*pool* profile-id
                                                   (:branch-file-id branch)))))
    (with-redefs [cf/flags (disj cf/flags :logos-organization-projects)]
      (t/is (nil? (perms/get-file-read-permissions th/*pool* profile-id (:id file)))))
    (with-redefs [cf/flags (disj cf/flags :logos-branches)]
      (t/is (some? (perms/get-file-read-permissions th/*pool* profile-id (:id file))))
      (t/is (nil? (perms/get-file-read-permissions th/*pool* profile-id
                                                   (:branch-file-id branch)))))))

;; ---------------------------------------------------------------------------
;; Alternative native content writes
;; ---------------------------------------------------------------------------

(t/deftest version-restore-cannot-bypass-protection
  (let [{:keys [owner file]} (org-fixture)
        page-id (default-page-id (:id file))]
    ;; A user version exists from before the lineage was created.
    (let [snapshot (:result (th/command! {::th/type :create-file-snapshot
                                          ::rpc/profile-id (:id owner)
                                          :file-id (:id file)
                                          :label "before branch"}))]
      (create-branch! owner (:id file) "feature")
      (let [name-before (-> (bfc/get-file th/*system* (:id file)
                                          :migrate? false :realize? true)
                            :data :pages-index (get page-id) :name)
            before      (main-state (:id file))
            out         (th/command! {::th/type :restore-file-snapshot
                                      ::rpc/profile-id (:id owner)
                                      :file-id (:id file)
                                      :id (:id snapshot)})]
        (t/is (th/ex-of-code? (:error out) :main-protected))
        (t/is (= before (main-state (:id file)))
              "the restore transaction rolled back completely")
        (t/is (= name-before
                 (-> (bfc/get-file th/*system* (:id file) :migrate? false :realize? true)
                     :data :pages-index (get page-id) :name)))))))

(t/deftest library-absorption-into-protected-main-is-denied
  (let [{:keys [owner project file]} (org-fixture)
        team-id (:default-team-id owner)
        library (create-file! owner (:id project) "shared-library")]
    (create-branch! owner (:id file) "feature")
    ;; Make `library` a shared library used by the protected Main.
    (exec-one! "UPDATE file SET is_shared = true WHERE id = ?" (:id library))
    (exec-one! "INSERT INTO file_library_rel (file_id, library_file_id, created_at)
                VALUES (?, ?, ?)" (:id file) (:id library) (ct/now))
    (let [before (main-state (:id file))
          out    (th/command! {::th/type :set-file-shared
                               ::rpc/profile-id (:id owner)
                               :id (:id library)
                               :is-shared false})]
      (t/is (th/ex-of-code? (:error out) :main-protected))
      (t/is (= before (main-state (:id file))))
      (t/is (true? (:is-shared (exec-one! "SELECT is_shared FROM file WHERE id = ?"
                                          (:id library))))
            (t/is (some? team-id))))))

;; ---------------------------------------------------------------------------
;; Destructive operations
;; ---------------------------------------------------------------------------

(t/deftest delete-file-is-denied-for-protected-main
  (let [{:keys [owner file]} (org-fixture)]
    (create-branch! owner (:id file) "feature")
    (let [out (th/command! {::th/type :delete-file
                            ::rpc/profile-id (:id owner)
                            :id (:id file)})]
      (t/is (th/ex-of-code? (:error out) :main-protected))
      (t/is (nil? (:deleted-at (exec-one! "SELECT deleted_at FROM file WHERE id = ?"
                                          (:id file))))))))

(t/deftest destructive-guard-covers-permanent-delete
  (let [{:keys [owner project file]} (org-fixture)]
    (create-branch! owner (:id file) "feature")
    (t/is (thrown? clojure.lang.ExceptionInfo
                   (mp/assert-not-destroyed! th/*pool* (:id file)
                                             :permanently-delete-file)))
    ;; A File without a lineage passes the same guard.
    (let [other (create-file! owner (:id project) "other")]
      (t/is (= (:id other)
               (mp/assert-not-destroyed! th/*pool* (:id other)))))))

(t/deftest direct-file-data-write-is-denied-for-protected-main
  (let [{:keys [owner file]} (org-fixture)]
    (create-branch! owner (:id file) "feature")
    (let [before (:n (exec-one! "SELECT count(*) AS n FROM file_data
                                  WHERE file_id = ? AND type = 'fragment'"
                                (:id file)))]
      (t/is (thrown? clojure.lang.ExceptionInfo
                     (db/tx-run! th/*pool*
                                 (fn [conn]
                                   (fdata/upsert! {::db/conn conn}
                                                  {:id (uuid/next)
                                                   :file-id (:id file)
                                                   :type "fragment"
                                                   :backend "db"
                                                   :data (byte-array 0)})))))
      (t/is (= before (:n (exec-one! "SELECT count(*) AS n FROM file_data
                               WHERE file_id = ? AND type = 'fragment'"
                                     (:id file))))))))

(t/deftest srepl-file-reset-cannot-replace-protected-main
  (let [{:keys [owner file]} (org-fixture)]
    (create-branch! owner (:id file) "feature")
    (let [before (main-state (:id file))]
      (t/is (thrown? clojure.lang.ExceptionInfo
                     (srepl.helpers/reset-file-data! th/*system* (:id file)
                                                     (byte-array 0))))
      (t/is (= before (main-state (:id file)))))))

(t/deftest project-and-team-cascades-preserve-branch-history
  (let [{:keys [owner project team-id file]} (org-fixture)]
    (create-branch! owner (:id file) "feature")
    (let [project-delete (th/command! {::th/type :delete-project
                                       ::rpc/profile-id (:id owner)
                                       :id (:id project)})
          team-delete    (th/command! {::th/type :delete-team
                                       ::rpc/profile-id (:id owner)
                                       :id team-id})]
      (t/is (th/ex-of-code? (:error project-delete) :branch-governance-active))
      (t/is (th/ex-of-code? (:error team-delete) :branch-governance-active))
      (t/is (nil? (:deleted-at (exec-one! "SELECT deleted_at FROM project WHERE id = ?"
                                          (:id project)))))
      (t/is (nil? (:deleted-at (exec-one! "SELECT deleted_at FROM team WHERE id = ?"
                                          team-id))))
      (t/is (= 2 (:n (exec-one! "SELECT count(*) AS n FROM logos_branch WHERE file_id = ?"
                                (:id file))))))))

;; ---------------------------------------------------------------------------
;; The capability is server-owned
;; ---------------------------------------------------------------------------

(t/deftest capability-is-scoped-to-one-file
  (let [{:keys [owner project file]} (org-fixture)
        other (create-file! owner (:id project) "second")]
    (create-branch! owner (:id file) "feature")
    (create-branch! owner (:id other) "feature-2")
    (t/is (thrown? clojure.lang.ExceptionInfo
                   (mp/with-capability {:file-id (:id other)
                                        :purpose :review-merge}
                     #(mp/assert-writable! th/*pool* (:id file)))))
    (t/is (= (:id file)
             (mp/with-capability {:file-id (:id file)
                                  :purpose :review-merge}
               #(mp/assert-writable! th/*pool* (:id file) :update-file))))
    (t/is (thrown? clojure.lang.ExceptionInfo
                   (mp/with-capability {:file-id (:id file)
                                        :purpose :media-gc}
                     #(mp/assert-writable! th/*pool* (:id file))))
          "media GC authority cannot be used for a direct File update")
    ;; The capability does not survive its dynamic extent.
    (t/is (thrown? clojure.lang.ExceptionInfo
                   (mp/assert-writable! th/*pool* (:id file))))))
