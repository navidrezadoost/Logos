;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-binfile-library-export-authorization-test
  "P0-015A (updated by P0-015B): cross-project library export authorization.

   An `export-binfile` call with `:include-libraries` authorizes only the
   root file. The export then follows `file_library_rel` edges and serializes
   every linked library. For Logos Organization Projects, where content read
   requires an explicit project grant and has no Team fallback, a grant to
   the root project must not disclose a linked library that lives in another
   project.

   P0-015A dropped the ungranted library and shipped a reduced archive.
   P0-015B showed that a reduced archive keeps per-shape component
   references into the dropped library, so it re-imports with a dangling
   reference. The contract is now atomic denial: if any linked library is
   unreadable, the whole export is refused. See
   `rpc-binfile-export-integrity-test` for the integrity proof. The
   disclosure tests below now assert that denial.

   The tests call the internal export path (`bf.v3/export-files!`) with the
   exact cfg the `export-binfile` command builds, so they exercise the same
   serializer the RPC method streams."
  (:require
   [app.binfile.common :as bfc]
   [app.binfile.v3 :as bf.v3]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.binfile :as binfile]
   [app.rpc.commands.files :as files]
   [app.rpc.permissions :as perms]
   [app.storage.tmp :as tmp]
   [backend-tests.helpers :as th]
   [clojure.test :as t]
   [datoteka.io :as io])
  (:import
   java.io.File
   java.util.zip.ZipEntry
   java.util.zip.ZipInputStream))

(t/use-fixtures :once th/state-init)

(defn- truncate-database
  "Reset every table with CASCADE. The stock `database-reset` fixture deletes
  rows one table at a time in an unordered sweep, which trips the RESTRICT
  foreign keys that tie Organization Projects to their Organization. A
  TRUNCATE ... CASCADE clears them atomically."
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

;; --- Helpers

(defn- with-org-projects
  "Enable the Organization + Organization Project flags for the duration of
  `f`, matching the production gating of the scoped permission path."
  [f]
  (with-redefs [cf/flags (conj cf/flags
                               :logos-organizations
                               :logos-organization-projects)]
    (f)))

(defn- session
  [profile params]
  (assoc params
         ::rpc/profile-id (:id profile)
         ::rpc/auth-type :session))

(defn- create-org!
  [profile name]
  (let [out (th/command! (session profile {::th/type :create-logos-organization
                                           :name name}))]
    (t/is (th/success? out))
    (-> out :result :id)))

(defn- create-org-project!
  [profile org-id team-id name]
  (let [out (th/command! (session profile
                                  {::th/type :create-logos-organization-project
                                   :organization-id org-id
                                   :team-id team-id
                                   :name name}))]
    (t/is (th/success? out))
    (-> out :result :id)))

(defn- zip-entry-paths
  "Read every entry path from an exported penpot zip file on disk."
  [path]
  (let [result (volatile! [])]
    (with-open [input  (io/input-stream path)
                zip    (ZipInputStream. input)]
      (loop []
        (when-let [^ZipEntry entry (.getNextEntry zip)]
          (vswap! result conj (.getName entry))
          (recur))))
    @result))

(defn- export-to-file!
  "Run the export path with the same `::bfc/library-access-fn` predicate the
  `export-binfile` command attaches, so the test exercises the real filter.
  `profile-id` is the caller whose grants decide which linked libraries are
  kept."
  [profile-id ids]
  (let [cfg      (-> th/*system*
                     (assoc ::bfc/ids (set ids))
                     (assoc ::bfc/export-type :include-libraries)
                     (assoc ::bfc/library-access-fn
                            (fn [lib-file-id]
                              (some? (perms/get-file-read-permissions
                                      (assoc th/*system* ::db/pool th/*pool*)
                                      profile-id
                                      lib-file-id)))))
        output (tmp/tempfile :suffix ".zip")]
    (bf.v3/export-files! cfg (io/output-stream output))
    output))

(defn- try-export!
  "Run the export path and return {:error e :path p}. Under Contract A an
  unreadable linked library makes the whole export throw."
  [profile-id ids]
  (let [cfg      (-> th/*system*
                     (assoc ::bfc/ids (set ids))
                     (assoc ::bfc/export-type :include-libraries)
                     (assoc ::bfc/library-access-fn
                            (fn [lib-file-id]
                              (some? (perms/get-file-read-permissions
                                      (assoc th/*system* ::db/pool th/*pool*)
                                      profile-id
                                      lib-file-id)))))
        output   (tmp/tempfile :suffix ".zip")]
    (try
      (bf.v3/export-files! cfg (io/output-stream output))
      {:error nil :path output}
      (catch Throwable e
        {:error e :path nil}))))

(defn- file-entry?
  [paths file-id]
  (boolean (some #(= (str "files/" file-id ".json") %) paths)))

;; --- Scenario builders

(defn- build-org-file!
  "Create a profile, an Organization, an Organization Project it owns, and a
  file inside it. Returns the ids needed by the tests."
  [index email file-name]
  (let [profile  (th/create-profile* index {:email email :is-active true})
        team-id  (:default-team-id profile)
        org-id   (create-org! profile (str email " org"))
        project-id (create-org-project! profile org-id team-id (str file-name " proj"))
        file     (th/create-file* (inc index) {:profile-id (:id profile)
                                               :project-id project-id
                                               :name file-name})]
    {:profile profile
     :team-id team-id
     :org-id org-id
     :project-id project-id
     :file-id (:id file)}))

;; --- Pre-fix reproduction / post-fix guard
;;
;; The attacker owns a project P_A and an Organization Project grant to it.
;; Their file A links to a library L that lives in a *different* Organization
;; Project P_V owned by the victim. The attacker has no grant on P_V, so the
;; runtime read check denies them the library directly. If the exporter
;; follows the link and serializes L, the leak is real.

(t/deftest include-libraries-does-not-disclose-ungranted-library
  (with-org-projects
    (fn []
      (let [victim   (build-org-file! 10 "victim-a@example.com" "victim-secret-lib")
            attacker (build-org-file! 20 "attacker-a@example.com" "attacker-root")

            victim-file-id (:file-id victim)
            attacker-pid   (-> attacker :profile :id)

            ;; The attacker builds their own standalone project so their root
            ;; file is legitimately readable, then links it to the victim's
            ;; library.
            attacker-project (th/create-project* 42 {:profile-id attacker-pid
                                                     :team-id (:team-id attacker)})
            attacker-root    (th/create-file* 41 {:profile-id attacker-pid
                                                  :project-id (:id attacker-project)
                                                  :name "attacker-root-file"})]

        (th/link-file-to-library* {:file-id (:id attacker-root)
                                   :library-id victim-file-id})

        ;; Sanity: the runtime read check denies the attacker the victim's
        ;; library directly. This is the invariant the export must honour.
        (t/is (thrown? Exception
                       (files/check-read-permissions!
                        (-> th/*system* (assoc ::db/pool th/*pool*)
                            (assoc ::rpc/profile-id attacker-pid))
                        attacker-pid
                        victim-file-id))
              "attacker must not read the victim library directly")

        ;; Exercise the include-libraries export of the attacker's root.
        ;; Contract A: the unreadable linked library denies the whole export,
        ;; so no reduced archive is produced at all.
        (let [{:keys [error path]} (try-export! attacker-pid [(:id attacker-root)])]
          (t/is (some? error) "export must be refused, not reduced")
          (t/is (nil? path) "no archive is produced on denial")
          (t/is (= :not-found (th/ex-type error))))

        ;; Root export of the victim file by its owner must still include its
        ;; own content (no regression on legitimate exports).
        (let [paths (zip-entry-paths (export-to-file! (:id (:profile victim))
                                                      [victim-file-id]))]
          (t/is (file-entry? paths victim-file-id)))))))

(t/deftest include-libraries-still-includes-authorized-library
  (with-org-projects
    (fn []
      ;; A single Organization Project owned by one profile contains both the
      ;; root file and the linked library. The same grant authorizes both, so
      ;; the library must still be exported.
      (let [owner      (th/create-profile* 30 {:email "same-grant@example.com"
                                               :is-active true})
            team-id    (:default-team-id owner)
            org-id     (create-org! owner "same-grant org")
            project-id (create-org-project! owner org-id team-id "same-grant proj")
            root       (th/create-file* 31 {:profile-id (:id owner)
                                            :project-id project-id
                                            :name "root-file"})
            library    (th/create-file* 32 {:profile-id (:id owner)
                                            :project-id project-id
                                            :name "library-file"})]
        (th/link-file-to-library* {:file-id (:id root) :library-id (:id library)})
        (let [paths (zip-entry-paths (export-to-file! (:id owner) [(:id root)]))]
          (t/is (file-entry? paths (:id root)))
          (t/is (file-entry? paths (:id library))
                "a linked library the caller can read must be included"))))))

(t/deftest export-binfile-command-attaches-library-access-predicate
  ;; The command, not the serializer, owns the authorization decision. This
  ;; guards the wiring: `export-binfile` must attach a `::bfc/library-access-fn`
  ;; built from the caller's profile-id so `export-files` can drop
  ;; ungranted libraries even when the command is the entry point.
  (with-org-projects
    (fn []
      (let [victim   (build-org-file! 50 "victim-wire@example.com" "wire-victim-lib")
            attacker (build-org-file! 60 "attacker-wire@example.com" "wire-attacker")
            victim-file-id (:file-id victim)
            attacker-pid   (-> attacker :profile :id)
            captured (atom nil)]
        ;; Capture the cfg handed to the serializer and keep a real output
        ;; stream so the command's storage step still has a valid file.
        (with-redefs [bf.v3/export-files!
                      (fn [cfg output]
                        (reset! captured cfg)
                        (.close (io/output-stream output)))]
          (#'binfile/export-binfile
           (-> th/*system*
               (assoc ::db/pool th/*pool*)
               (assoc ::rpc/profile-id attacker-pid)
               (assoc ::bfc/ids #{victim-file-id}))
           {:file-id (:file-id attacker) :type :include-libraries}))

        (let [access-fn (::bfc/library-access-fn @captured)]
          (t/is (fn? access-fn) "command must attach a library access predicate")
          (t/is (not (access-fn victim-file-id))
                "predicate must reject a library the caller cannot read")
          (t/is (true? (access-fn (:file-id attacker)))
                "predicate must accept a library the caller can read"))))))

;; --- Regression suite
;;
;; These pin the behavior of the fix across the ways a linked library can be
;; read or not, and across the two export entry points (command and raw
;; serializer), so the change does not break legitimate sharing.

(defn- create-standalone-file!
  "Create a standalone (non-Organization) Team + project + file for `profile`.
  Used to model native Team sharing, which has no project grant and relies on
  Team membership."
  [profile index name]
  (let [team-id    (or (:default-team-id profile)
                       (:id (th/create-team* index {:profile-id (:id profile)})))
        project    (th/create-project* index {:profile-id (:id profile)
                                              :team-id team-id})
        file       (th/create-file* (inc index) {:profile-id (:id profile)
                                                 :project-id (:id project)
                                                 :name name})]
    {:team-id team-id
     :project-id (:id project)
     :file-id (:id file)}))

(defn- add-team-member!
  [team-id profile-id]
  (th/create-team-role* {:team-id team-id :profile-id profile-id :role :editor}))

(t/deftest root-only-export-unaffected-by-fix
  ;; `:detach-libraries` (the default) and `:merge-libraries` never expand to
  ;; libraries, so the library filter must not change them. The root file is
  ;; present and no linked library is pulled in.
  (with-org-projects
    (fn []
      (let [owner   (th/create-profile* 70 {:email "rootonly-owner@example.com" :is-active true})
            root    (build-org-file! 71 "rootonly-owner2@example.com" "rootonly-root")
            ;; Build one more file in the same project to link as a library.
            lib     (th/create-file* 79 {:profile-id (:id (:profile root))
                                         :project-id (:project-id root)
                                         :name "rootonly-lib"})
            _       (th/link-file-to-library* {:file-id (:file-id root)
                                               :library-id (:id lib)})]
        (doseq [export-type [:detach-libraries :merge-libraries]]
          (let [path (tmp/tempfile :suffix ".zip")]
            (bf.v3/export-files!
             (-> th/*system*
                 (assoc ::bfc/ids #{(:file-id root)})
                 (assoc ::bfc/export-type export-type)
                 (assoc ::bfc/library-access-fn (constantly true)))
             (io/output-stream path))
            (let [paths (zip-entry-paths path)]
              (t/is (file-entry? paths (:file-id root))
                    (str "root file must be exported for " export-type))
              (t/is (not (file-entry? paths (:id lib)))
                    (str "linked library must not be expanded for " export-type))
              (.delete (File. (str path))))))))))

(t/deftest standalone-team-sharing-still-includes-readable-library
  ;; Two members of the same standalone Team share both files through Team
  ;; membership (no project grant). Exporting the root must still include the
  ;; linked library: the fix must not break native Team sharing.
  (let [owner   (th/create-profile* 80 {:email "team-owner@example.com" :is-active true})
        member  (th/create-profile* 81 {:email "team-member@example.com" :is-active true})
        root    (create-standalone-file! owner 82 "team-root")
        lib     (create-standalone-file! owner 84 "team-lib")
        _       (add-team-member! (:team-id root) (:id member))
        _       (th/link-file-to-library* {:file-id (:file-id root)
                                           :library-id (:file-id lib)})]
    (let [paths (zip-entry-paths (export-to-file! (:id member) [(:file-id root)]))]
      (t/is (file-entry? paths (:file-id root)))
      (t/is (file-entry? paths (:file-id lib))
            "a Team member reads the linked library and must get it exported"))))

(t/deftest cross-team-standalone-library-denied
  ;; A profile with no membership in the library's Team cannot read it. Under
  ;; Contract A the export of a linked library it cannot read is refused.
  (let [owner     (th/create-profile* 90 {:email "xteam-owner@example.com" :is-active true})
        outsider  (th/create-profile* 91 {:email "xteam-outsider@example.com" :is-active true})
        root      (create-standalone-file! owner 92 "xteam-root")
        lib       (create-standalone-file! owner 94 "xteam-lib")
        _         (th/link-file-to-library* {:file-id (:file-id root)
                                             :library-id (:file-id lib)})]
    (let [{:keys [error path]} (try-export! (:id outsider) [(:file-id root)])]
      (t/is (some? error)
            "a cross-team library the outsider cannot read denies the export")
      (t/is (nil? path))
      (t/is (= :not-found (th/ex-type error))))))

(t/deftest relations-never-reference-a-dropped-library
  ;; The manifest relations must stay consistent with the exported file set.
  ;; Under Contract A the archive is all-or-nothing: an unreadable linked
  ;; library refuses the export, so there is never a relation pointing at a
  ;; library that was not written.
  (with-org-projects
    (fn []
      (let [victim   (build-org-file! 100 "rel-victim@example.com" "rel-victim-lib")
            attacker (build-org-file! 102 "rel-attacker@example.com" "rel-attacker")
            attacker-pid (-> attacker :profile :id)
            root     (th/create-file* 109 {:profile-id attacker-pid
                                           :project-id (:project-id attacker)
                                           :name "rel-root"})
            _        (th/link-file-to-library* {:file-id (:id root)
                                                :library-id (:file-id victim)})
            {:keys [error path]} (try-export! attacker-pid [(:id root)])]
        (t/is (some? error)
              "unreadable linked library refuses the export")
        (t/is (nil? path) "no partial archive is produced")))))

(t/deftest include-libraries-with-flags-off-keeps-native-behavior
  ;; With the Organization flags off (the shipped default), content access is
  ;; decided by native Team membership, and links are only made between files
  ;; the caller can already read. The export therefore keeps the linked
  ;; library, exactly as before the fix.
  (let [owner  (th/create-profile* 110 {:email "flagsoff-owner@example.com" :is-active true})
        root   (create-standalone-file! owner 111 "flagsoff-root")
        lib    (create-standalone-file! owner 113 "flagsoff-lib")
        _      (th/link-file-to-library* {:file-id (:file-id root)
                                          :library-id (:file-id lib)})]
    (let [paths (zip-entry-paths (export-to-file! (:id owner) [(:file-id root)]))]
      (t/is (file-entry? paths (:file-id root)))
      (t/is (file-entry? paths (:file-id lib))
            "flags off: native behavior keeps linked readable libraries"))))
