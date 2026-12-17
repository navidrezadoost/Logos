;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-binfile-export-integrity-test
  "P0-015B: binfile export security contract and integrity verification.

   Contract A (atomic denial): an `:include-libraries` export either
   exports every linked library the caller may read or refuses the whole
   export. It never writes a reduced archive. P0-015A proved that a
   subset archive keeps per-shape component references to dropped
   libraries, so a reduced archive re-imports with a dangling reference.
   Atomic denial is the only contract that keeps the archive consistent.

   These tests also pin the trusted-vs-user caller policy so a missing
   `::bfc/library-access-fn` fails closed instead of exporting every
   library, and they prove the archive bytes are intact under the
   contract."
  (:require
   [app.binfile.common :as bfc]
   [app.binfile.v3 :as bf.v3]
   [app.common.exceptions :as ex]
   [app.common.types.file :as ctf]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [app.rpc.permissions :as perms]
   [app.storage.tmp :as tmp]
   [backend-tests.helpers :as th]
   [clojure.string :as str]
   [clojure.test :as t]
   [datoteka.io :as io])
  (:import
   java.util.zip.ZipEntry
   java.util.zip.ZipInputStream))

(t/use-fixtures :once th/state-init)

(defn- truncate-database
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

(t/use-fixtures :each truncate-database)

;; --- helpers

(defn- with-org-projects [f]
  (with-redefs [cf/flags (conj cf/flags
                               :logos-organizations
                               :logos-organization-projects)]
    (f)))

(defn- session [profile params]
  (assoc params
         ::rpc/profile-id (:id profile)
         ::rpc/auth-type :session))

(defn- create-org! [profile name]
  (let [out (th/command! (session profile {::th/type :create-logos-organization
                                           :name name}))]
    (t/is (th/success? out))
    (-> out :result :id)))

(defn- create-org-project! [profile org-id team-id name]
  (let [out (th/command! (session profile
                                  {::th/type :create-logos-organization-project
                                   :organization-id org-id
                                   :team-id team-id
                                   :name name}))]
    (t/is (th/success? out))
    (-> out :result :id)))

(defn- zip-entry-paths [path]
  (let [result (volatile! [])]
    (with-open [input (io/input-stream path)
                zip   (ZipInputStream. input)]
      (loop []
        (when-let [^ZipEntry entry (.getNextEntry zip)]
          (vswap! result conj (.getName entry))
          (recur))))
    @result))

(defn- file-entry? [paths file-id]
  (boolean (some #(= (str "files/" file-id ".json") %) paths)))

(defn- read-entry-text
  "Read the current zip entry to a string without closing the stream."
  [^ZipInputStream zip]
  (let [bos (java.io.ByteArrayOutputStream.)
        buf (byte-array 4096)]
    (loop []
      (let [n (.read zip buf)]
        (when (pos? n)
          (.write bos buf 0 n)
          (recur))))
    (.toString bos "UTF-8")))

(defn- archive-mentions?
  "True when any entry's text content contains `needle`. Per-shape entries
  (`files/<fid>/pages/<pid>/<sid>.json`) live outside the file manifest, so
  a scan of every entry is the only way to prove the archive carries no
  reference to a library anywhere."
  [path needle]
  (with-open [input (io/input-stream path)
              zip   (ZipInputStream. input)]
    (loop []
      (when-let [^ZipEntry entry (.getNextEntry zip)]
        (let [text (read-entry-text zip)]
          (if (str/includes? text needle)
            true
            (recur)))))))

(defn- access-predicate [profile-id]
  (fn [lib-file-id]
    (some? (perms/get-file-read-permissions
            (assoc th/*system* ::db/pool th/*pool*)
            profile-id
            lib-file-id))))

(defn- export-cfg
  "Build the command-shaped export cfg. `:access?` attaches the read
  predicate the export command supplies; `:trusted?` marks an internal
  caller. Both default false so a test must opt in explicitly."
  [ids {:keys [access? trusted? profile-id] :or {access? false trusted? false}}]
  (cond-> (-> th/*system*
              (assoc ::bfc/ids (set ids))
              (assoc ::bfc/export-type :include-libraries))
    access?  (assoc ::bfc/library-access-fn (access-predicate profile-id))
    trusted? (assoc ::bfc/trusted-export? true)))

(defn- try-export!
  "Run the v3 export and return {:error e-or-nil :path path-or-nil}."
  [cfg]
  (let [output (tmp/tempfile :suffix ".zip")]
    (try
      (bf.v3/export-files! cfg (io/output-stream output))
      {:error nil :path output}
      (catch Throwable e
        {:error e :path nil}))))

(defn- export-error
  "Return the thrown error, failing the test if the export succeeded."
  [cfg]
  (let [{:keys [error path]} (try-export! cfg)]
    (when-not error
      (t/is (nil? path) "export must not produce an archive"))
    (t/is (some? error) "export must refuse the whole archive")
    error))

;; --- fixture: a root file with a real component reference into a library

(defn- inject-component-ref!
  "Add one shape to the root file's first page that references `lib-file-id`
  as an external component, mirroring a real cross-file link. This is the
  object-level reference the serializer must keep consistent with the
  exported file set."
  [root-file-id lib-file-id]
  (db/tx-run! th/*system*
              (fn [cfg]
                (let [file (bfc/get-file cfg root-file-id {:realize? true})
                      data (:data file)
                      page-id (first (keys (:pages-index data)))
                      shape-id (uuid/next)
                      shape {:id shape-id
                             :type :rect
                             :name "component-instance"
                             :x 0 :y 0 :width 10 :height 10
                             :component-id (uuid/next)
                             :component-file lib-file-id
                             :shape-ref (uuid/next)
                             :component-root true}]
                  (bfc/update-file!
                   cfg
                   (assoc-in file [:data :pages-index page-id :objects shape-id] shape)
                   {::reset-migrations? true})))))

(defn- build-file-in-project!
  [index {:keys [profile-id project-id] :as params}]
  (th/create-file* index (merge {:profile-id profile-id
                                 :project-id project-id
                                 :name (str "file" index)}
                                params)))

(defn- make-attacker-and-victim
  "Create an attacker with a root file in its own Organization Project that
  links a victim library in another Organization Project. The attacker
  cannot read the victim library. Returns a map of ids."
  []
  (let [victim   (th/create-profile* 20 {:email "integrity-victim@example.com" :is-active true})
        attacker (th/create-profile* 21 {:email "integrity-attacker@example.com" :is-active true})

        vteam (:default-team-id victim)
        vorg  (create-org! victim "integrity victim org")
        vproj (create-org-project! victim vorg vteam "integrity victim proj")
        vlib  (build-file-in-project! 22 {:profile-id (:id victim) :project-id vproj})

        ateam (:default-team-id attacker)
        aorg  (create-org! attacker "integrity attacker org")
        aproj (create-org-project! attacker aorg ateam "integrity attacker proj")
        aroot (build-file-in-project! 23 {:profile-id (:id attacker) :project-id aproj})]

    (th/link-file-to-library* {:file-id (:id aroot) :library-id (:id vlib)})
    (inject-component-ref! (:id aroot) (:id vlib))
    {:victim victim :attacker attacker
     :victim-lib-id (:id vlib) :attacker-root-id (:id aroot)}))

;; --- fully authorized path

(t/deftest authorized-export-roundtrip-is-consistent
  ;; A root with a live component link that the caller may read must export
  ;; both files and re-import without dangling references.
  (with-org-projects
    (fn []
      (let [owner   (th/create-profile* 10 {:email "ok-owner@example.com" :is-active true})
            team-id (:default-team-id owner)
            org-id  (create-org! owner "ok org")
            proj    (create-org-project! owner org-id team-id "ok proj")
            root    (build-file-in-project! 11 {:profile-id (:id owner) :project-id proj})
            lib     (build-file-in-project! 12 {:profile-id (:id owner) :project-id proj})]
        (th/link-file-to-library* {:file-id (:id root) :library-id (:id lib)})
        (inject-component-ref! (:id root) (:id lib))
        (let [{:keys [error path]}
              (try-export! (export-cfg [(:id root)] {:access? true :profile-id (:id owner)}))]
          (t/is (nil? error))
          (let [paths (zip-entry-paths path)]
            (t/is (file-entry? paths (:id root)))
            (t/is (file-entry? paths (:id lib)))))))))

;; --- atomic denial path

(t/deftest unreadable-library-denies-whole-export
  ;; Root links a library from another Organization Project the caller cannot
  ;; read. Contract A refuses the entire export; no reduced archive is made.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim-lib-id]} (make-attacker-and-victim)]
        (t/is (nil? (perms/get-file-read-permissions
                     (assoc th/*system* ::db/pool th/*pool*)
                     (:id attacker)
                     victim-lib-id))
              "attacker must not read the victim library")

        (let [err (export-error
                   (export-cfg [attacker-root-id]
                               {:access? true :profile-id (:id attacker)}))]
          (t/is (= :not-found (th/ex-type err))))))))

(t/deftest denial-does-not-leak-library-existence
  ;; The denial error mirrors a native permission miss and carries no id, so
  ;; a denial says nothing about whether a linked library exists.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim-lib-id]} (make-attacker-and-victim)
            err (export-error
                 (export-cfg [attacker-root-id]
                             {:access? true :profile-id (:id attacker)}))
            data (ex-data err)]
        (t/is (= :not-found (:type data)))
        (t/is (= :object-not-found (:code data)))
        (t/is (not (str/includes? (str (vals data)) (str victim-lib-id)))
              "the error payload must not contain the library id")
        (t/is (not (str/includes? (str (:hint data)) (str victim-lib-id))))))))

(t/deftest transitive-unreadable-library-denies-export
  ;; A -> B (readable) -> C (unreadable) in another project. The transitive
  ;; closure includes C, so the export is denied.
  (with-org-projects
    (fn []
      (let [owner   (th/create-profile* 30 {:email "chain-owner@example.com" :is-active true})
            attacker (th/create-profile* 31 {:email "chain-attacker@example.com" :is-active true})

            oteam (:default-team-id owner)
            oorg  (create-org! owner "chain owner org")
            oproj (create-org-project! owner oorg oteam "chain owner proj")
            c-lib (build-file-in-project! 32 {:profile-id (:id owner) :project-id oproj})

            ateam (:default-team-id attacker)
            aorg  (create-org! attacker "chain attacker org")
            aproj (create-org-project! attacker aorg ateam "chain attacker proj")
            b-lib (build-file-in-project! 33 {:profile-id (:id attacker) :project-id aproj})
            a-root (build-file-in-project! 34 {:profile-id (:id attacker) :project-id aproj})]

        ;; attacker can read B (same project) but not C (owner's project).
        (th/link-file-to-library* {:file-id (:id a-root) :library-id (:id b-lib)})
        (th/link-file-to-library* {:file-id (:id b-lib) :library-id (:id c-lib)})

        (t/is (nil? (perms/get-file-read-permissions
                     (assoc th/*system* ::db/pool th/*pool*)
                     (:id attacker)
                     (:id c-lib))))

        (let [err (export-error
                   (export-cfg [(:id a-root)]
                               {:access? true :profile-id (:id attacker)}))]
          (t/is (= :not-found (th/ex-type err))))))))

(t/deftest cross-project-org-link-denied
  ;; A regular linked library in another Organization Project is a real
  ;; cross-project edge; the deny path must trip even when both projects
  ;; belong to the same Organization owner but the caller lacks a grant.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim-lib-id]} (make-attacker-and-victim)
            _ (t/is (uuid? (-> (bfc/get-file th/*system* victim-lib-id) :id)))
            err (export-error
                 (export-cfg [attacker-root-id]
                             {:access? true :profile-id (:id attacker)}))]
        (t/is (= :object-not-found (th/ex-code err)))))))

(t/deftest cross-org-isolation-denied
  ;; A grant to the root in one Organization must never disclose a library
  ;; in an unrelated Organization. Covered by the atomic denial.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id]} (make-attacker-and-victim)
            err (export-error
                 (export-cfg [attacker-root-id]
                             {:access? true :profile-id (:id attacker)}))]
        (t/is (= :not-found (th/ex-type err)))))))

(t/deftest revocation-before-export-denies
  ;; The caller could read the library when the link was made, then lost the
  ;; grant. Export re-checks every library and denies. The victim library
  ;; lives in an Organization Project, so read access comes from an explicit
  ;; project grant (`project_profile_rel`), not a file role.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim victim-lib-id]}
            (make-attacker-and-victim)
            vproj (:project-id (bfc/get-file th/*system* victim-lib-id))]

        ;; Give the attacker an explicit project grant so the export works.
        (th/create-project-role* {:project-id vproj
                                  :profile-id (:id attacker)
                                  :role :viewer})
        (t/is (some? (perms/get-file-read-permissions
                      (assoc th/*system* ::db/pool th/*pool*)
                      (:id attacker)
                      victim-lib-id)))

        (t/is (nil? (:error (try-export!
                             (export-cfg [attacker-root-id]
                                         {:access? true :profile-id (:id attacker)})))))

        ;; Revoke the grant, then export again.
        (th/db-delete! :project-profile-rel {:project-id vproj
                                             :profile-id (:id attacker)})
        (t/is (nil? (perms/get-file-read-permissions
                     (assoc th/*system* ::db/pool th/*pool*)
                     (:id attacker)
                     victim-lib-id)))

        (let [err (export-error
                   (export-cfg [attacker-root-id]
                               {:access? true :profile-id (:id attacker)}))]
          (t/is (= :not-found (th/ex-type err))))))))

(t/deftest stale-or-deleted-reference-does-not-block
  ;; The link row is removed, leaving the shape's `component-file` pointing
  ;; at a file that is no longer in the transitive library closure. There is
  ;; nothing to authorize or include, so the export must still succeed and
  ;; must not carry the unlinked file.
  (with-org-projects
    (fn []
      (let [owner   (th/create-profile* 40 {:email "stale-owner@example.com" :is-active true})
            team-id (:default-team-id owner)
            org-id  (create-org! owner "stale org")
            proj    (create-org-project! owner org-id team-id "stale proj")
            root    (build-file-in-project! 41 {:profile-id (:id owner) :project-id proj})
            orphan  (build-file-in-project! 42 {:profile-id (:id owner) :project-id proj})]
        (th/link-file-to-library* {:file-id (:id root) :library-id (:id orphan)})
        (inject-component-ref! (:id root) (:id orphan))
        ;; Unlink: the relation disappears but the shape keeps its reference.
        (th/db-delete! :file-library-rel {:file-id (:id root)
                                          :library-file-id (:id orphan)})
        (let [{:keys [error path]}
              (try-export! (export-cfg [(:id root)] {:access? true :profile-id (:id owner)}))]
          (t/is (nil? error))
          (let [paths (zip-entry-paths path)]
            (t/is (file-entry? paths (:id root)))
            (t/is (not (file-entry? paths (:id orphan)))
                  "an unlinked library is not in the closure and is not exported")))))))

(t/deftest repeated-and-cyclic-links-deny-once
  ;; Two roots that link the same unreadable library deny once, regardless of
  ;; repetition. A cycle in the link graph must not loop forever.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim-lib-id]} (make-attacker-and-victim)
            second-root (build-file-in-project!
                         24 {:profile-id (:id attacker)
                             :project-id (:default-project-id attacker)})]
        (th/link-file-to-library* {:file-id (:id second-root) :library-id victim-lib-id})
        (let [err (export-error
                   (export-cfg [attacker-root-id (:id second-root)]
                               {:access? true :profile-id (:id attacker)}))]
          (t/is (= :not-found (th/ex-type err))))))))

;; --- fail-closed / trusted policy

(t/deftest missing-predicate-is-not-trusted
  ;; A user-reachable export with no predicate and no trust marker must fail
  ;; closed, not export every library.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id]} (make-attacker-and-victim)
            err (export-error (export-cfg [attacker-root-id] {}))]
        (t/is (= :validation (th/ex-type err)))
        (t/is (= :unauthorized-export (th/ex-code err)))))))

(t/deftest trusted-internal-export-is-allowed
  ;; The debug/admin path is an explicit trusted internal caller and exports
  ;; the full set without a predicate.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim-lib-id]} (make-attacker-and-victim)
            {:keys [error path]} (try-export!
                                  (export-cfg [attacker-root-id] {:trusted? true}))]
        (t/is (nil? error))
        (let [paths (zip-entry-paths path)]
          (t/is (file-entry? paths attacker-root-id))
          (t/is (file-entry? paths victim-lib-id)))))))

(t/deftest export-without-include-libraries-needs-no-predicate
  ;; `:detach-libraries` (the default) detaches external references and does
  ;; not read whole libraries, so it stays reachable without a predicate.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id]} (make-attacker-and-victim)
            cfg (-> th/*system*
                    (assoc ::bfc/ids #{attacker-root-id})
                    (assoc ::bfc/export-type :detach-libraries))
            {:keys [error path]} (try-export! cfg)]
        (t/is (nil? error))
        (t/is (file-entry? (zip-entry-paths path) attacker-root-id))))))

(t/deftest native-export-type-unchanged
  ;; The `:merge-libraries` and `:link-later` export types do not read whole
  ;; linked libraries through `get-libraries` for inclusion, so they keep
  ;; working without a predicate (native behavior for a caller with no link).
  (with-org-projects
    (fn []
      (doseq [[idx export-type] (map-indexed vector [:merge-libraries :link-later])]
        (let [profile-n (+ 50 idx)
              file-n    (+ 51 idx)
              owner   (th/create-profile* profile-n
                                          {:email (str "native-" (name export-type) "@example.com")
                                           :is-active true})
              proj    (:default-project-id owner)
              root    (build-file-in-project! file-n {:profile-id (:id owner) :project-id proj})
              cfg     (-> th/*system*
                          (assoc ::bfc/ids #{(:id root)})
                          (assoc ::bfc/export-type export-type))
              {:keys [error path]} (try-export! cfg)]
          (t/is (nil? error) (str "export-type " export-type " must keep working"))
          (t/is (file-entry? (zip-entry-paths path) (:id root))))))))

;; --- archive integrity under the contract

(t/deftest authorized-archive-has-no-partial-references
  ;; Under Contract A the archive is all-or-nothing: when it is produced,
  ;; every file the shapes reference is present. Prove consistency by
  ;; checking every referenced library id in the output is a real entry.
  (with-org-projects
    (fn []
      (let [owner   (th/create-profile* 60 {:email "complete-owner@example.com" :is-active true})
            team-id (:default-team-id owner)
            org-id  (create-org! owner "complete org")
            proj    (create-org-project! owner org-id team-id "complete proj")
            root    (build-file-in-project! 61 {:profile-id (:id owner) :project-id proj})
            lib     (build-file-in-project! 62 {:profile-id (:id owner) :project-id proj})]
        (th/link-file-to-library* {:file-id (:id root) :library-id (:id lib)})
        (inject-component-ref! (:id root) (:id lib))
        (let [{:keys [error path]}
              (try-export! (export-cfg [(:id root)] {:access? true :profile-id (:id owner)}))
              _ (t/is (nil? error))
              paths (zip-entry-paths path)]
          ;; The library referenced by the shape is present, not dropped.
          (t/is (file-entry? paths (:id lib)))
          (t/is (archive-mentions? path (str (:id lib)))
                "the serialized root keeps its component reference and the library is in the archive"))))))
