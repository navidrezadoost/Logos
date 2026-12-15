;; Run once against a newly created penpot_p014a_migration_r2 database.
;; This script refuses any other database and never clears application data.

(ns p014a-legacy-migration-rehearsal
  (:require
   [app.common.features :as features]
   [app.common.flags :as flags]
   [app.common.time :as time]
   [app.common.uri :as uri]
   [app.common.uuid :as uuid]
   [app.config :as config]
   [app.db :as db]
   [app.main :as main]
   [app.migrations :as migrations]
   [app.rpc :as-alias rpc]
   [app.storage :as storage]
   [backend-tests.helpers :as th]
   [integrant.core :as ig])
  (:import
   java.sql.DriverManager))

(def ^:private expected-database "penpot_p014a_migration_r2")
(def ^:private expected-database-uri
  "postgresql://127.0.0.1:5544/penpot_p014a_migration_r2")
(def ^:private expected-redis-uri "redis://127.0.0.1:6388/13")
(def ^:private pre-migrations
  (vec (take-while #(not= "0159-add-logos-organization-tables" (:name %))
                   migrations/migrations)))
(def ^:private pre-migration-names (set (map :name pre-migrations)))

(defn- validate-target!
  []
  (when-not (= "1" (System/getenv "PENPOT_P014A_MIGRATION_ENABLE"))
    (throw (ex-info "Set PENPOT_P014A_MIGRATION_ENABLE=1 to run the isolated rehearsal" {})))
  (when-not (= expected-database-uri (System/getenv "PENPOT_P014A_MIGRATION_DATABASE_URI"))
    (throw (ex-info "Migration rehearsal requires its designated loopback database" {})))
  (when-not (= expected-redis-uri (System/getenv "PENPOT_P014A_MIGRATION_REDIS_URI"))
    (throw (ex-info "Migration rehearsal requires its designated isolated Valkey DB" {})))
  (with-open [conn (DriverManager/getConnection
                    (str "jdbc:" expected-database-uri)
                    (or (System/getenv "PENPOT_P014A_MIGRATION_DATABASE_USERNAME")
                        "navidrezadoost")
                    (or (System/getenv "PENPOT_P014A_MIGRATION_DATABASE_PASSWORD")
                        ""))
              stmt (.createStatement conn)
              rs (.executeQuery stmt
                                "SELECT current_database() AS database,
                                        current_setting('server_version_num') AS version,
                                        EXISTS (SELECT 1 FROM information_schema.tables
                                                 WHERE table_schema = 'public'
                                                   AND table_name = 'migrations') AS has_registry")]
    (when-not (.next rs)
      (throw (ex-info "Could not verify the isolated migration database" {})))
    (when-not (= expected-database (.getString rs "database"))
      (throw (ex-info "Refusing an unexpected migration database" {})))
    (when-not (<= 180000 (Long/parseLong (.getString rs "version")) 180999)
      (throw (ex-info "Migration rehearsal requires PostgreSQL 18" {})))
    (if (.getBoolean rs "has_registry")
      (with-open [stmt (.createStatement conn)
                  rs (.executeQuery stmt
                                    "SELECT step FROM migrations WHERE module = 'main'")]
        (let [applied (loop [steps #{}]
                        (if (.next rs)
                          (recur (conj steps (.getString rs "step")))
                          steps))]
          (when-not (= pre-migration-names applied)
            (throw (ex-info "Refusing a database outside the verified pre-0159 state"
                            {:expected (count pre-migration-names)
                             :applied (count applied)})))
          (with-open [stmt (.createStatement conn)
                      rs (.executeQuery stmt
                                        "SELECT (SELECT count(*) FROM profile) AS profiles,
                                                (SELECT count(*) FROM team) AS teams,
                                                (SELECT count(*) FROM project) AS projects,
                                                (SELECT count(*) FROM file) AS files,
                                                (SELECT count(*) FROM storage_object) AS storage_objects,
                                                (SELECT count(*) FROM file_change) AS revisions,
                                                (SELECT count(*) FROM file_data) AS file_data")]
            (when (and (.next rs)
                       (some pos? (map #(.getLong rs %)
                                       ["profiles" "teams" "projects" "files"
                                        "storage_objects" "revisions" "file_data"])))
              (throw (ex-info "Refusing a pre-0159 database with existing application data"
                              {}))))))
      (with-open [stmt (.createStatement conn)
                  rs (.executeQuery stmt
                                    "SELECT count(*) AS tables
                                       FROM information_schema.tables
                                      WHERE table_schema = 'public'")]
        (when (and (.next rs) (pos? (.getLong rs "tables")))
          (throw (ex-info "Refusing a non-empty database without a migration registry" {})))))))

(defn- get-counts
  [pool]
  (db/exec-one!
   pool
   ["SELECT (SELECT count(*) FROM profile) AS profiles,
           (SELECT count(*) FROM team) AS teams,
           (SELECT count(*) FROM project) AS projects,
           (SELECT count(*) FROM file) AS files,
           (SELECT count(*) FROM team_profile_rel) AS team_memberships,
           (SELECT count(*) FROM project_profile_rel) AS project_grants,
           (SELECT count(*) FROM file_profile_rel) AS file_grants,
           (SELECT count(*) FROM file_change) AS revisions,
           (SELECT count(*) FROM file_data) AS file_data,
           (SELECT count(*) FROM file_library_rel) AS library_links,
           (SELECT count(*) FROM file_media_object) AS media_refs"]))

(defn- get-file-digests
  [pool]
  (db/exec!
   pool
   ["SELECT f.id::text AS id, f.revn,
           md5(encode(fd.data, 'hex')) AS digest
      FROM file AS f
      JOIN file_data AS fd
        ON fd.file_id = f.id AND fd.id = f.id AND fd.type = 'main'
     ORDER BY f.id"]))

(defn- get-project-grants
  [pool]
  (db/exec!
   pool
   ["SELECT project_id::text AS project_id, profile_id::text AS profile_id,
           is_owner, is_admin, can_edit
      FROM project_profile_rel
     ORDER BY project_id, profile_id"]))

(defn- get-revision-identities
  [pool]
  (db/exec!
   pool
   ["SELECT file_id::text AS file_id, id::text AS revision_id,
           label, created_by, deleted_at
      FROM file_change
     ORDER BY file_id, id"]))

(defn- create-runtime
  [migrations-to-run storage-dir]
  (let [redis-uri (uri/uri expected-redis-uri)
        db-uri (uri/uri expected-database-uri)
        raw (-> main/system-config
                (assoc-in [:app.redis/client :app.redis/uri] redis-uri)
                (assoc-in [:app.redis/client :app.redis/timeout]
                          (time/duration "10s"))
                (assoc-in [:app.db/pool :app.db/uri] db-uri)
                (assoc-in [:app.db/pool :app.db/username]
                          (or (System/getenv "PENPOT_P014A_MIGRATION_DATABASE_USERNAME")
                              "navidrezadoost"))
                (assoc-in [:app.db/pool :app.db/password]
                          (or (System/getenv "PENPOT_P014A_MIGRATION_DATABASE_PASSWORD")
                              ""))
                (assoc-in [:app.db/pool :app.db/min-size] 0)
                (assoc-in [:app.db/pool :app.db/max-size] 8)
                (assoc-in [:app.storage.s3/backend :app.storage.s3/region] :us-east-1)
                (assoc-in [:app.storage.s3/backend :app.storage.s3/bucket]
                          "logos-p014a-unused")
                (assoc-in [:app.storage.s3/backend :app.storage.s3/endpoint]
                          (uri/uri "http://127.0.0.1:9000"))
                (assoc-in [:app.storage.fs/backend :app.storage.fs/directory]
                          storage-dir)
                (assoc-in [:app.http.session.tasks/gc
                           :app.http.session.tasks/max-age]
                          (time/duration {:days 7}))
                (assoc-in [:app.http.session.tasks/gc
                           :app.http.session.tasks/max-age-absolute]
                          (time/duration {:days 30}))
                (dissoc :app.srepl/urepl
                        :app.srepl/prepl
                        :app.srepl/nrepl
                        :app.http/server
                        :app.http/route
                        :app.http.oauth/handler
                        :app.notifications/handler
                        :app.worker/cron
                        :app.worker/dispatcher
                        [:app.main/default :app.worker/runner]
                        [:app.main/webhook :app.worker/runner])
                (assoc :app.loggers.mattermost/reporter
                       {:app.http.client/client (ig/ref :app.http.client/client)}
                       :app.loggers.database/reporter
                       {:app.db/pool (ig/ref :app.db/pool)}
                       :app.loggers.metrics/reporter
                       {:app.metrics/metrics (ig/ref :app.metrics/metrics)})
                (update :app.rpc/rlimit assoc
                        :app.loggers.mattermost/reporter nil
                        :app.loggers.database/reporter nil))]
    (with-redefs [migrations/migrations migrations-to-run]
      (ig/load-namespaces raw)
      (ig/init raw))))

(defn- assert-result!
  [label result]
  (when-let [error (:error result)]
    (throw (ex-info (str label " failed") {:cause error}))))

(defn- install-main-guard-shim!
  [pool]
  ;; Current File write boundaries query this table even in a pre-0159
  ;; database. Keep an empty compatibility table only while creating legacy
  ;; rows, then remove it before applying the real 0159-0165 migrations.
  (db/exec! pool
            ["CREATE TABLE logos_branch (
                id uuid,
                file_id uuid,
                branch_file_id uuid,
                is_main boolean,
                source_branch_id uuid,
                status text
              )"]))

(defn -main
  [& _]
  (validate-target!)
  (let [post-migrations (vec (drop (count pre-migrations) migrations/migrations))
        storage-dir (str (java.nio.file.Files/createTempDirectory
                          (java.nio.file.Paths/get "/tmp" (make-array String 0))
                          "penpot-p014a-migration-"
                          (make-array java.nio.file.attribute.FileAttribute 0)))
        enabled-flags (flags/parse flags/default
                                   [:enable-quotes
                                    :disable-file-validation
                                    :disable-admin-console])]
    (with-redefs [config/flags enabled-flags
                  features/get-enabled-features
                  (fn [& _] features/supported-features)
                  app.loggers.audit/submit (fn [& _] nil)]
      (config/validate! :exit-on-error? false)
      (let [system (create-runtime pre-migrations storage-dir)]
        (try
          (binding [th/*system* system
                    th/*pool* (:app.db/pool system)]
            (install-main-guard-shim! th/*pool*)
            (let [owner (th/create-profile* 1 {:email "legacy-owner@example.test"
                                               :is-active true})
                  editor (th/create-profile* 2 {:email "legacy-editor@example.test"
                                                :is-active true})
                  outsider (th/create-profile* 3 {:email "legacy-outsider@example.test"
                                                  :is-active true})
                  project (th/create-project* 11 {:team-id (:default-team-id owner)
                                                  :profile-id (:id owner)
                                                  :name "Legacy Design Project"})
                  library (th/create-file* 101 {:project-id (:id project)
                                                :profile-id (:id owner)
                                                :name "Legacy Shared Library"
                                                :is-library true})
                  file (th/create-file* 102 {:project-id (:id project)
                                             :profile-id (:id owner)
                                             :name "Legacy Design File"})
                  deleted-file (th/create-file* 103 {:project-id (:id project)
                                                     :profile-id (:id owner)
                                                     :name "Legacy Deleted File"})
                  _ (th/create-project-role* {:project-id (:id project)
                                              :profile-id (:id editor)
                                              :role :editor})
                  _ (th/create-file-role* {:file-id (:id file)
                                           :profile-id (:id editor)
                                           :role :editor})
                  _ (th/link-file-to-library* {:file-id (:id file)
                                               :library-id (:id library)})
                  media-object (storage/put-object!
                                (::storage/storage system)
                                {::storage/content (storage/content "synthetic-media")
                                 :content-type "text/plain"
                                 :bucket "file-media-object"})
                  media-ref (th/create-file-media-object*
                             {:file-id (:id file)
                              :media-id (:id media-object)
                              :name "legacy-media-reference"})
                  snapshot (th/command! {::th/type :create-file-snapshot
                                         ::rpc/profile-id (:id owner)
                                         :file-id (:id file)
                                         :label "legacy-before-upgrade"})
                  page-id (uuid/random)
                  file-update (th/command!
                               {::th/type :update-file
                                ::rpc/profile-id (:id owner)
                                :id (:id file)
                                :session-id (uuid/random)
                                :revn 0
                                :vern 0
                                :features features/supported-features
                                :changes [{:type :add-page
                                           :id page-id
                                           :page {:id page-id
                                                  :name "Legacy Added Page"
                                                  :options {}
                                                  :objects {}}}]})
                  _ (th/mark-file-deleted* {:id (:id deleted-file)})
                  before-ledger (:n (db/exec-one! th/*pool*
                                                  ["SELECT count(*) AS n FROM migrations
                                                    WHERE module = 'main'"]))]
              (assert-result! "Legacy snapshot creation" snapshot)
              (assert-result! "Legacy File revision creation" file-update)
              (when-not (= (count pre-migrations) before-ledger)
                (throw (ex-info "Pre-upgrade ledger does not match migration 0158"
                                {:expected (count pre-migrations)
                                 :actual before-ledger})))
              (let [before-counts (get-counts th/*pool*)
                    before-content (get-file-digests th/*pool*)
                    before-revisions (get-revision-identities th/*pool*)
                    before-grants (get-project-grants th/*pool*)]
                (println "PRE-0159-LEDGER" before-ledger)
                (println "BEFORE-COUNTS" before-counts)
                (println "BEFORE-CONTENT" before-content)
                (println "BEFORE-REVISION-IDENTITIES" before-revisions)
                (println "BEFORE-PROJECT-GRANTS" before-grants)
                (println "FIXTURE-REFERENCES"
                         {:owner (:id owner)
                          :editor (:id editor)
                          :outsider (:id outsider)
                          :project (:id project)
                          :library-file (:id library)
                          :file (:id file)
                          :deleted-file (:id deleted-file)
                          :media-object (:id media-object)
                          :media-reference (:id media-ref)
                          :snapshot-id (get-in snapshot [:result :id])})
                (db/exec! th/*pool* ["DROP TABLE logos_branch"])
                (migrations/apply-migrations! (:app.db/pool system)
                                              "main"
                                              post-migrations)
                (let [after-counts (get-counts th/*pool*)
                      after-content (get-file-digests th/*pool*)
                      after-revisions (get-revision-identities th/*pool*)
                      after-grants (get-project-grants th/*pool*)
                      after-ledger (:n (db/exec-one! th/*pool*
                                                     ["SELECT count(*) AS n FROM migrations
                                                        WHERE module = 'main'"]))
                      logo-rows (db/exec-one! th/*pool*
                                              ["SELECT
                                                  (SELECT count(*) FROM logos_organization) AS organizations,
                                                  (SELECT count(*) FROM project WHERE organization_id IS NOT NULL) AS organization_projects,
                                                  (SELECT count(*) FROM logos_branch) AS branches,
                                                  (SELECT count(*) FROM logos_branch_merge) AS merges,
                                                  (SELECT count(*) FROM logos_branch_review) AS reviews,
                                                  (SELECT count(*) FROM logos_branch_review_event) AS review_events,
                                                  (SELECT count(*) FROM pg_constraint
                                                    WHERE connamespace = 'public'::regnamespace
                                                      AND convalidated = false
                                                      AND conrelid::regclass::text LIKE 'logos_%') AS unvalidated_constraints"])
                      owner-read (th/command! {::th/type :get-file
                                               ::rpc/profile-id (:id owner)
                                               :id (:id file)})
                      outsider-read (th/command! {::th/type :get-file
                                                  ::rpc/profile-id (:id outsider)
                                                  :id (:id file)})
                      next-page (uuid/random)
                      post-upgrade-edit
                      (th/command! {::th/type :update-file
                                    ::rpc/profile-id (:id owner)
                                    :id (:id file)
                                    :session-id (uuid/random)
                                    :revn 1
                                    :vern 0
                                    :features features/supported-features
                                    :changes [{:type :add-page
                                               :id next-page
                                               :page {:id next-page
                                                      :name "Post-Upgrade Edit"
                                                      :options {}
                                                      :objects {}}}]})
                      current-revn (:revn (db/exec-one! th/*pool*
                                                        ["SELECT revn FROM file WHERE id = ?"
                                                         (:id file)]))]
                  (println "POST-0165-LEDGER" after-ledger)
                  (println "AFTER-COUNTS" after-counts)
                  (println "AFTER-CONTENT" after-content)
                  (println "AFTER-REVISION-IDENTITIES" after-revisions)
                  (println "AFTER-PROJECT-GRANTS" after-grants)
                  (println "NEW-DOMAIN-INVENTORY" logo-rows)
                  (println "NATIVE-ACCESS"
                           {:owner-read? (nil? (:error owner-read))
                            :outsider-denied? (= :not-found
                                                 (:type (ex-data (:error outsider-read))))
                            :post-upgrade-edit-error (some-> post-upgrade-edit :error ex-data)
                            :resulting-revision current-revn})
                  (println "COMPARISON"
                           {:content-preserved (= before-content after-content)
                            :project-grants-preserved (= before-grants after-grants)
                            :revision-identities-preserved (= before-revisions after-revisions)
                            :legacy-counts-preserved (= before-counts after-counts)
                            :migration-count (count migrations/migrations)
                            :actual-ledger-count after-ledger})
                  (when (or (not= (count migrations/migrations) after-ledger)
                            (not= before-content after-content)
                            (not= before-revisions after-revisions)
                            (not= before-grants after-grants)
                            (not= before-counts after-counts)
                            (some pos? (vals (select-keys logo-rows
                                                          [:organizations
                                                           :organization_projects
                                                           :branches
                                                           :merges
                                                           :reviews
                                                           :review_events
                                                           :unvalidated_constraints])))
                            (:error owner-read)
                            (not= :not-found (:type (ex-data (:error outsider-read))))
                            (:error post-upgrade-edit)
                            (not= 2 current-revn))
                    (throw (ex-info "Populated legacy migration rehearsal failed" {})))))))
          (finally
            (ig/halt! system)))))))
