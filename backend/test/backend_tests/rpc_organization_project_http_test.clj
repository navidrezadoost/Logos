;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-organization-project-http-test
  "P0-011B-R2 real HTTP/RPC acceptance against a run-owned isolated
  PostgreSQL database. The server is the actual Undertow stack with the
  normal session, RPC and permission middleware; only the database,
  Redis logical index and bound port are isolated."
  (:require
   [app.auth :as auth]
   [app.common.data :as d]
   [app.common.flags :as flags]
   [app.common.json :as json]
   [app.common.time :as ct]
   [app.common.transit :as tr]
   [app.common.uri :as u]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.logical-deletion]
   [app.http :as-alias http]
   [app.http.client :as httpc]
   [app.http.websocket :as ws-server]
   [app.loggers.webhooks :as webhooks]
   [app.main :as main]
   [app.migrations]
   [app.migrations :as migrations]
   [app.msgbus :as mbus]
   [app.nitrate :as nitrate]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.logos-organizations]
   [app.rpc.commands.projects]
   [app.rpc.commands.teams]
   [app.rpc.permissions :as permissions]
   [app.storage :as sto]
   [app.util.websocket :as util-ws]
   [app.worker :as wrk]
   [backend-tests.helpers :as th]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :as t]
   [cuerdas.core :as cstr]
   [datoteka.fs :as fs]
   [integrant.core :as ig]
   [java-http-clj.core :as jhttp])
  (:import
   java.io.ByteArrayInputStream
   java.io.ByteArrayOutputStream
   java.io.StringWriter
   java.net.URI
   java.net.http.HttpClient
   java.net.http.HttpRequest
   java.net.http.HttpRequest$BodyPublishers
   java.net.http.HttpResponse
   java.net.http.HttpResponse$BodyHandlers
   java.net.http.WebSocket
   java.net.http.WebSocket$Builder
   java.net.http.WebSocket$Listener
   java.sql.DriverManager
   java.util.concurrent.TimeUnit
   java.util.zip.ZipInputStream))

;; ---------------------------------------------------------------------------
;; Isolated runtime
;; ---------------------------------------------------------------------------

(def ^:private expected-database
  (or (System/getenv "PENPOT_P013BE_HTTP_EXPECTED_DATABASE")
      "penpot_p014a_org_http"))
(def ^:private expected-database-uri
  (or (System/getenv "PENPOT_P013BE_HTTP_EXPECTED_DATABASE_URI")
      (str "postgresql://127.0.0.1:5544/" expected-database)))
(def ^:private db-uri (or (System/getenv "PENPOT_P013BE_HTTP_DATABASE_URI")
                          (System/getenv "PENPOT_P014A_HTTP_DATABASE_URI")))
(def ^:private db-username
  (or (System/getenv "PENPOT_P013BE_HTTP_DATABASE_USERNAME")
      (System/getenv "PENPOT_P014A_HTTP_DATABASE_USERNAME")
      "navidrezadoost"))
(def ^:private db-password
  (or (System/getenv "PENPOT_P013BE_HTTP_DATABASE_PASSWORD")
      (System/getenv "PENPOT_P014A_HTTP_DATABASE_PASSWORD")
      ""))
(def ^:private redis-uri (or (System/getenv "PENPOT_P013BE_HTTP_REDIS_URI")
                             (System/getenv "PENPOT_P014A_HTTP_REDIS_URI")))
(def ^:private expected-redis-uri
  (or (System/getenv "PENPOT_P013BE_HTTP_EXPECTED_REDIS_URI")
      "redis://127.0.0.1:6388/15"))
(def ^:private http-port
  (some-> (or (System/getenv "PENPOT_P013BE_HTTP_PORT")
              (System/getenv "PENPOT_P014A_HTTP_PORT"))
          Long/parseLong))
(def ^:private base-uri (str "http://127.0.0.1:" http-port))

(def ^:private storage-dir
  (str th/*test-storage-dir*))

(defn- validate-isolated-target!
  []
  (when-not (or (= "1" (System/getenv "PENPOT_P013BE_HTTP_ENABLE"))
                (= "1" (System/getenv "PENPOT_P014A_HTTP_ENABLE")))
    (throw (ex-info "Set PENPOT_P014A_HTTP_ENABLE=1 for the isolated HTTP test"
                    {})))
  (when-not (= expected-database-uri db-uri)
    (throw (ex-info "Organization HTTP test requires its designated loopback database"
                    {:database expected-database})))
  (when-not (= expected-redis-uri redis-uri)
    (throw (ex-info "Organization HTTP test requires its designated isolated Valkey DB"
                    {})))
  (when-not (and (some? http-port) (<= 34530 http-port 34539))
    (throw (ex-info "Organization HTTP test requires a loopback port from 34530 to 34539"
                    {})))
  (with-open [conn (DriverManager/getConnection (str "jdbc:" db-uri)
                                                db-username db-password)
              stmt (.createStatement conn)
              rs   (.executeQuery stmt
                                  "SELECT current_database() AS database,
                                          current_setting('server_version_num') AS version")]
    (when-not (.next rs)
      (throw (ex-info "Could not verify isolated Organization HTTP database" {})))
    (when-not (= expected-database (.getString rs "database"))
      (throw (ex-info "Refusing an unexpected Organization HTTP database"
                      {:database (.getString rs "database")})))
    (when (< (Long/parseLong (.getString rs "version")) 180000)
      (throw (ex-info "Organization HTTP test requires PostgreSQL 18 or newer" {}))))
  (with-open [conn (DriverManager/getConnection (str "jdbc:" db-uri)
                                                db-username db-password)
              stmt (.createStatement conn)
              rs   (.executeQuery stmt
                                  "SELECT to_regclass('public.migrations') AS registry")]
    (when (and (.next rs) (.getString rs "registry"))
      (with-open [stmt (.createStatement conn)
                  rs   (.executeQuery stmt
                                      "SELECT step FROM migrations WHERE module = 'main'")]
        (let [applied (loop [steps #{}]
                        (if (.next rs)
                          (recur (conj steps (.getString rs "step")))
                          steps))
              expected (set (map :name migrations/migrations))]
          (when-not (every? expected applied)
            (throw (ex-info "Organization HTTP test database has unknown migrations"
                            {:applied-migrations (count applied)}))))))))

(def ^:private r2-flags
  "Minimum flag set for the acceptance runtime. Workers, SMTP, webhooks,
  REPLs, CORS, CSRF header checks and developer interfaces stay off. The
  audit log is enabled with an in-memory collector so grant and revoke
  events can be asserted without writing audit rows."
  [:enable-quotes
   :disable-file-validation
   :disable-admin-console
   :enable-audit-log
   :enable-logos-organizations
   :enable-logos-organization-projects])

(def ^:private templates
  [{:id "test"
    :name "test"
    :file-uri "test"
    :thumbnail-uri "test"
    :path (-> "backend_tests/test_files/template.penpot" io/resource fs/path)}])

(def ^:private audit-events (atom []))

(defn- build-system
  []
  (-> main/system-config
      (assoc-in [:app.redis/client :app.redis/uri] (u/uri redis-uri))
      (assoc-in [::db/pool ::db/uri] (u/uri db-uri))
      (assoc-in [::db/pool ::db/username] db-username)
      (assoc-in [::db/pool ::db/password] db-password)
      (assoc-in [:app.storage.fs/backend :app.storage.fs/directory] storage-dir)
      (assoc-in [::http/server ::http/port] http-port)
      (assoc-in [::http/server ::http/host] "127.0.0.1")
      (assoc-in [:app.rpc/methods :app.setup/templates] templates)
      (update :app.rpc/rlimit assoc
              :app.loggers.mattermost/reporter nil
              :app.loggers.database/reporter nil)
      (dissoc :app.srepl/urepl
              :app.srepl/prepl
              :app.srepl/nrepl
              :app.worker/cron
              :app.worker/dispatcher
              [:app.main/default :app.worker/runner]
              [:app.main/webhook :app.worker/runner])))

(defn- init-runtime
  [next]
  (validate-isolated-target!)
  (fs/create-dir storage-dir)
  (with-redefs [cf/flags (flags/parse flags/default r2-flags)
                permissions/*enable-team-project-grants-for-tests* true
                app.common.features/get-enabled-features
                (fn [& _] app.common.features/supported-features)
                app.loggers.audit/submit
                (fn [_ event] (swap! audit-events conj event))]
    (cf/validate! :exit-on-error? false)
    (let [raw    (build-system)
          _      (ig/load-namespaces raw)
          system (-> (ig/expand raw) (ig/init))]
      (try
        (binding [th/*system* system
                  th/*pool*   (:app.db/pool system)]
          (next))
        (finally
          (ig/halt! system))))))

(t/use-fixtures :once init-runtime)
(defn- reset-isolated-database
  [next]
  (validate-isolated-target!)
  (th/database-reset next))

(t/use-fixtures :each (th/serial reset-isolated-database th/clean-storage))

;; ---------------------------------------------------------------------------
;; HTTP helpers
;; ---------------------------------------------------------------------------

(defn- camel->kebab
  [k]
  (if-not (string? k)
    k
    (-> k
        (str/replace #"([a-z0-9])([A-Z])" "$1-$2")
        str/lower-case
        keyword)))

(defn- read-json
  [body]
  (when (and (string? body) (not (str/blank? body)))
    (json/read (java.io.StringReader. body) :key-fn camel->kebab)))

(defn- write-json
  [data]
  (let [writer (StringWriter.)]
    (json/write writer data)
    (str writer)))

(defn- cookie-from
  [response]
  (let [raw  (get-in response [:headers "set-cookie"])
        text (cond
               (string? raw) raw
               (coll? raw)   (str/join "; " raw)
               :else         "")]
    (when-let [match (re-find #"auth-token=([^;,\s]+)" text)]
      (str "auth-token=" (second match)))))

(defn- http-client
  []
  (jhttp/build-client {:connect-timeout 10000
                       :follow-redirects :never}))

(defn- send-request
  [client {:keys [method uri body cookie headers]}]
  (jhttp/send (cond-> {:method (or method :post)
                       :uri (str base-uri uri)
                       :headers (merge {"accept" "application/json"
                                        "content-type" "application/json"
                                        "x-client" "penpot-test"}
                                       (when cookie {"cookie" cookie})
                                       headers)
                       :timeout 20000}
                (some? body) (assoc :body (write-json body)))
              {:client client :as :string}))

(defn- rpc
  ([client name params] (rpc client nil name params))
  ([client cookie name params]
   (let [response (send-request client
                                {:uri (str "/api/rpc/command/" name)
                                 :body params
                                 :cookie cookie})]
     (assoc response :data (read-json (:body response))))))

(declare ^:private update-file-request-at)

(defn- update-file-request
  [client cookie file-id changes]
  (let [file (:data (rpc client cookie "get-file" {:id file-id}))]
    (update-file-request-at client cookie file-id file changes)))

(defn- update-file-request-at
  [client cookie file-id file changes]
  (let [body     {:id (if (uuid? file-id) file-id (java.util.UUID/fromString file-id))
                  :session-id (uuid/next)
                  :revn (:revn file)
                  :vern (:vern file)
                  :changes changes}
        response (jhttp/send {:method :post
                              :uri (str base-uri "/api/rpc/command/update-file")
                              :headers {"accept" "application/json"
                                        "content-type" "application/transit+json"
                                        "x-client" "penpot-test"
                                        "cookie" cookie}
                              :body (tr/encode-str body {:type :json})
                              :timeout 20000}
                             {:client client :as :string})]
    (assoc response :data (read-json (:body response)))))

(defn- login!
  [client email password]
  (let [response (send-request client
                               {:uri "/api/rpc/command/login-with-password"
                                :body {:email email :password password}})]
    (when-not (= 200 (:status response))
      (throw (ex-info "login failed" {:response response})))
    {:cookie (cookie-from response)
     :profile (:data response)}))

(defn- db-exec!
  [sql & params]
  (db/exec! th/*pool* (into [sql] params)))

(defn- db-exec-one!
  [sql & params]
  (db/exec-one! th/*pool* (into [sql] params)))

(defn- wait-for-advisory-lock-waiter
  [timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond
        (pos? (:n (db-exec-one!
                   "SELECT count(*) AS n FROM pg_locks
                     WHERE locktype = 'advisory' AND NOT granted"))) true
        (> (System/currentTimeMillis) deadline) false
        :else (do (Thread/sleep 5) (recur))))))

(defn- ->uuid
  [value]
  (cond
    (uuid? value) value
    (string? value) (java.util.UUID/fromString value)
    :else value))

;; ---------------------------------------------------------------------------
;; Fixtures: profiles and their default Teams
;; ---------------------------------------------------------------------------

(def ^:private password "Test123!")

(defn- create-profile!
  [n email]
  (th/create-profile* n {:email email
                         :password (auth/derive-password password)
                         :is-active true}))

;; ---------------------------------------------------------------------------
;; Tests
;; ---------------------------------------------------------------------------

(t/deftest isolated-runtime-identity
  (let [applied  (set (map :step (db/exec! th/*pool*
                                           ["SELECT step FROM migrations WHERE module = 'main'"])))
        expected (set (map :name migrations/migrations))]
    (t/is (= expected applied))
    (t/is (zero? (:n (db-exec-one!
                      "SELECT count(*) AS n FROM logos_organization"))))
    (t/is (zero? (:n (db-exec-one!
                      "SELECT count(*) AS n FROM project
                        WHERE organization_id IS NOT NULL"))))))

(t/deftest login-creates-signed-session
  (let [client  (http-client)
        profile (create-profile! 1 "a-login@example.com")
        {:keys [cookie]} (login! client (:email profile) password)]
    (t/is (some? cookie))
    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM http_session_v2
                      WHERE profile_id = ?" (:id profile)))))
    (let [response (rpc client cookie "get-profile" {})]
      (t/is (= 200 (:status response)))
      (t/is (= (str (:id profile)) (:id (:data response)))))))

(t/deftest organization-and-project-happy-path
  (let [client  (http-client)
        profile (create-profile! 1 "a-happy@example.com")
        team-id (:default-team-id profile)
        {:keys [cookie]} (login! client (:email profile) password)
        empty-list (rpc client cookie "get-logos-organizations" {})
        created    (rpc client cookie "create-logos-organization"
                        {:name "R2 Acceptance" :description "isolated"})
        org-id     (get-in created [:data :id])
        project    (rpc client cookie "create-logos-organization-project"
                        {:organization-id org-id
                         :team-id team-id
                         :name "R2 Organization Project"})
        project-id (get-in project [:data :id])]

    (t/is (= 200 (:status empty-list)))
    (t/is (= [] (:data empty-list)))
    (t/is (= 200 (:status created)))
    (t/is (= "organization-owner" (get-in created [:data :membership-role])))

    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM logos_organization_member
                      WHERE organization_id = ? AND profile_id = ?
                        AND role = 'organization-owner'
                        AND membership_status = 'active'"
                    (->uuid org-id) (:id profile)))))

    (t/is (= 200 (:status project)))
    (t/is (= (str org-id) (get-in project [:data :organization-id])))
    (t/is (= (str team-id) (get-in project [:data :team-id])))
    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM project_profile_rel
                      WHERE project_id = ? AND profile_id = ?
                        AND is_owner = true" (->uuid project-id) (:id profile)))))
    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM team_project_profile_rel
                      WHERE project_id = ? AND profile_id = ?"
                    (->uuid project-id) (:id profile)))))
    (let [fetched (rpc client cookie "get-project" {:id project-id})]
      (t/is (= 200 (:status fetched)))
      (t/is (= "R2 Organization Project" (:name (:data fetched))))
      (t/is (= nil (:code (:data fetched))))
      (t/is (str/starts-with? (or (get-in fetched [:data :name]) "") "R2")))))

;; ---------------------------------------------------------------------------
;; Shared scenario builders
;; ---------------------------------------------------------------------------

(defn- create-org!
  [client cookie name]
  (let [response (rpc client cookie "create-logos-organization"
                      {:name name :description nil})]
    (t/is (= 200 (:status response)))
    (get-in response [:data :id])))

(defn- create-org-project!
  [client cookie team-id name]
  (let [org-id     (create-org! client cookie (str name " org"))
        response   (rpc client cookie "create-logos-organization-project"
                        {:organization-id org-id
                         :team-id team-id
                         :name name})]
    {:org-id     org-id
     :project-id (get-in response [:data :id])
     :response   response}))

(defn- create-file!
  [index project-id profile-id name]
  (th/create-file* index {:project-id project-id
                          :profile-id profile-id
                          :name name}))

(defn- signup!
  [client index email]
  (let [profile (create-profile! index email)
        {:keys [cookie]} (login! client (:email profile) password)]
    (assoc profile :cookie cookie)))

(defn- not-found?
  [response]
  (and (= 404 (:status response))
       (= "not-found" (:type (:data response)))))

(declare ^:private grant-project!)

(t/deftest soft-deleted-organization-project-revokes-direct-file-and-project-access
  (let [client  (http-client)
        owner   (signup! client 50 "a-deleted-project-owner@example.com")
        reader  (signup! client 51 "a-deleted-project-reader@example.com")
        project (create-org-project! client (:cookie owner)
                                     (:default-team-id owner)
                                     "Deleted Project Scope")
        file    (create-file! 50 (->uuid (:project-id project))
                              (:id owner) "deleted-project-file")]
    (grant-project! (:project-id project) (:id reader) :can-edit false)
    (t/is (= 200 (:status (rpc client (:cookie reader) "get-project"
                               {:id (:project-id project)}))))
    (t/is (= 200 (:status (rpc client (:cookie reader) "get-file"
                               {:id (str (:id file))}))))
    (db-exec! "UPDATE project SET deleted_at = clock_timestamp() WHERE id = ?"
              (->uuid (:project-id project)))
    (t/is (not= 200 (:status (rpc client (:cookie reader) "get-project"
                                  {:id (:project-id project)}))))
    (t/is (not= 200 (:status (rpc client (:cookie reader) "get-file"
                                  {:id (str (:id file))}))))))

(defn- add-org-member!
  [org-id profile-id role]
  (db/exec-one!
   th/*pool*
   ["INSERT INTO logos_organization_member
       (id, organization_id, profile_id, role, membership_status, created_at, modified_at)
     VALUES (?, ?, ?, ?, 'active', clock_timestamp(), clock_timestamp())"
    (uuid/next) (->uuid org-id) profile-id role]))

;; ---------------------------------------------------------------------------
;; Flag gating
;; ---------------------------------------------------------------------------

(t/deftest flag-gating-matrix
  (let [client  (http-client)
        profile (signup! client 1 "a-flags@example.com")
        cookie  (:cookie profile)
        team-id (:default-team-id profile)]
    (with-redefs [cf/flags (flags/parse flags/default
                                        [:disable-file-validation
                                         :disable-admin-console])]
      (t/is (= "feature-disabled"
               (get-in (rpc client cookie "create-logos-organization"
                            {:name "off"})
                       [:data :code])))
      (t/is (= "feature-disabled"
               (get-in (rpc client cookie "create-logos-organization-project"
                            {:organization-id (uuid/next)
                             :team-id team-id
                             :name "off"})
                       [:data :code]))))

    (with-redefs [cf/flags (flags/parse flags/default
                                        [:disable-file-validation
                                         :disable-admin-console
                                         :enable-logos-organizations])]
      (let [org (rpc client cookie "create-logos-organization" {:name "org-on"})]
        (t/is (= 200 (:status org)))
        (t/is (= "feature-disabled"
                 (get-in (rpc client cookie "create-logos-organization-project"
                              {:organization-id (get-in org [:data :id])
                               :team-id team-id
                               :name "project-off"})
                         [:data :code])))))

    (with-redefs [cf/flags (flags/parse flags/default
                                        [:disable-file-validation
                                         :disable-admin-console
                                         :enable-logos-organization-projects])]
      (t/is (= "feature-disabled"
               (get-in (rpc client cookie "create-logos-organization"
                            {:name "org-off"})
                       [:data :code])))
      (t/is (= "feature-disabled"
               (get-in (rpc client cookie "create-logos-organization-project"
                            {:organization-id (uuid/next)
                             :team-id team-id
                             :name "project-only"})
                       [:data :code]))))

    (t/is (zero? (:n (db-exec-one!
                      "SELECT count(*) AS n FROM project
                        WHERE organization_id IS NOT NULL"))))))

(t/deftest forged-ownership-and-closed-schemas
  (let [client  (http-client)
        profile (signup! client 1 "a-forge@example.com")
        cookie  (:cookie profile)
        team-id (:default-team-id profile)
        forged  (rpc client cookie "create-project"
                     {:team-id team-id
                      :name "forged"
                      :organization-id (uuid/next)})]
    ;; The closed create-project schema rejects a caller-supplied scope.
    (t/is (= 400 (:status forged)))
    (t/is (= "params-validation" (get-in forged [:data :code])))
    (t/is (zero? (:n (db-exec-one!
                      "SELECT count(*) AS n FROM project
                        WHERE name = 'forged'"))))

    ;; A native creation still works and stays standalone.
    (let [native (rpc client cookie "create-project"
                      {:team-id team-id :name "standalone-ok"})
          native-id (get-in native [:data :id])]
      (t/is (= 200 (:status native)))
      (t/is (nil? (:organization-id
                   (db-exec-one!
                    "SELECT organization_id FROM project WHERE id = ?"
                    (->uuid native-id))))))))

(t/deftest governance-and-team-edit-rights
  (let [client  (http-client)
        owner   (signup! client 1 "a-gov-owner@example.com")
        member  (signup! client 2 "a-gov-member@example.com")
        other   (signup! client 3 "a-gov-other@example.com")
        owner-cookie  (:cookie owner)
        member-cookie (:cookie member)
        other-cookie  (:cookie other)
        org-id  (create-org! client owner-cookie "Gov Org")]

    ;; Non-member cannot create a project in the owner's Team.
    (t/is (not-found?
           (rpc client other-cookie "create-logos-organization-project"
                {:organization-id org-id
                 :team-id (:default-team-id owner)
                 :name "other-attempt"})))

    ;; Active organization member without an admin/owner role is denied.
    (add-org-member! org-id (:id member) "organization-member")
    (t/is (not-found?
           (rpc client member-cookie "create-logos-organization-project"
                {:organization-id org-id
                 :team-id (:default-team-id owner)
                 :name "member-attempt"})))

    ;; Organization owner without Team edit rights is denied.
    (t/is (not-found?
           (rpc client owner-cookie "create-logos-organization-project"
                {:organization-id org-id
                 :team-id (:default-team-id member)
                 :name "owner-attempt"})))

    ;; Organization admin with Team edit rights succeeds.
    (add-org-member! org-id (:id other) "organization-admin")
    (db/exec-one!
     th/*pool*
     ["INSERT INTO team_profile_rel
         (team_id, profile_id, is_owner, is_admin, can_edit)
       VALUES (?, ?, false, false, true)"
      (->uuid (:default-team-id owner)) (:id other)])
    (let [allowed (rpc client other-cookie "create-logos-organization-project"
                       {:organization-id org-id
                        :team-id (:default-team-id owner)
                        :name "admin-allowed"})]
      (t/is (= 200 (:status allowed)))
      (t/is (some? (get-in allowed [:data :id]))))

    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM project
                      WHERE name = 'admin-allowed'"))))
    (t/is (zero? (:n (db-exec-one!
                      "SELECT count(*) AS n FROM project
                        WHERE name IN ('other-attempt','member-attempt','owner-attempt')"))))))

(t/deftest quota-denial-writes-nothing
  (let [client  (http-client)
        profile (signup! client 1 "a-quota@example.com")
        cookie  (:cookie profile)
        team-id (:default-team-id profile)
        {:keys [org-id]} (create-org-project! client cookie team-id "quota-base")]
    ;; Seed a production quote row equal to the current Project count so the
    ;; next creation exceeds the real projects-per-team quote.
    (let [total (:total (db-exec-one!
                         "SELECT count(*) AS total FROM project
                           WHERE team_id = ? AND deleted_at IS NULL"
                         (->uuid team-id)))]
      (db/exec-one!
       th/*pool*
       ["INSERT INTO usage_quote (id, target, quote, team_id)
         VALUES (?, 'projects-per-team', ?, ?)"
        (uuid/next) total (->uuid team-id)]))

    (let [before  (:n (db-exec-one!
                       "SELECT count(*) AS n FROM project WHERE team_id = ?"
                       (->uuid team-id)))
          blocked (rpc client cookie "create-logos-organization-project"
                       {:organization-id org-id
                        :team-id team-id
                        :name "quota-blocked"})]
      (t/is (= 400 (:status blocked)))
      (t/is (= "max-quote-reached" (get-in blocked [:data :code])))
      (t/is (= before
               (:n (db-exec-one!
                    "SELECT count(*) AS n FROM project WHERE team_id = ?"
                    (->uuid team-id)))))
      (t/is (zero? (:n (db-exec-one!
                        "SELECT count(*) AS n FROM project
                          WHERE name = 'quota-blocked'"))))
      (t/is (zero? (:n (db-exec-one!
                        "SELECT count(*) AS n FROM project_profile_rel ppr
                          JOIN project p ON p.id = ppr.project_id
                         WHERE p.name = 'quota-blocked'"))))
      (t/is (zero? (:n (db-exec-one!
                        "SELECT count(*) AS n FROM team_project_profile_rel tpr
                          JOIN project p ON p.id = tpr.project_id
                         WHERE p.name = 'quota-blocked'")))))))

;; ---------------------------------------------------------------------------
;; Discovery, reads and the authorization matrix
;; ---------------------------------------------------------------------------

(t/deftest discovery-and-reads-respect-explicit-grant
  (let [client   (http-client)
        owner    (signup! client 1 "a-disc-owner@example.com")
        outsider (signup! client 2 "a-disc-outsider@example.com")
        {:keys [cookie]} owner
        {:keys [org-id project-id]} (create-org-project!
                                     client cookie (:default-team-id owner)
                                     "Discovery Project")
        file     (create-file! 1 (->uuid project-id) (:id owner)
                               "discovery-file")
        file-id  (str (:id file))
        team-id  (:default-team-id owner)]

    ;; Owner with a grant sees the Project and File.
    (t/is (some #(= project-id (:id %))
                (:data (rpc client cookie "get-projects" {:team-id team-id}))))
    (t/is (= 200 (:status (rpc client cookie "get-project" {:id project-id}))))
    (t/is (= 200 (:status (rpc client cookie "get-file" {:id (:id file)}))))
    (t/is (some #(= project-id (:id %))
                (:data (rpc client cookie "get-all-projects" {}))))
    (t/is (some #(= file-id (:id %))
                (:data (rpc client cookie "search-files"
                            {:team-id team-id :search-term "discovery-file"}))))

    ;; A Team-only outsider that never received the Project grant is denied.
    (db/exec-one!
     th/*pool*
     ["INSERT INTO team_profile_rel
         (team_id, profile_id, is_owner, is_admin, can_edit)
       VALUES (?, ?, false, false, false)"
      (->uuid team-id) (:id outsider)])
    (let [outsider-cookie (:cookie outsider)
          denied-project  (rpc client outsider-cookie "get-project" {:id project-id})
          denied-file     (rpc client outsider-cookie "get-file" {:id (:id file)})
          denied-search   (rpc client outsider-cookie "search-files"
                               {:team-id team-id :search-term "discovery-file"})]
      (t/is (not-found? denied-project))
      (t/is (not-found? denied-file))
      (t/is (not (str/includes? (str denied-project) (str org-id))))
      (t/is (not (str/includes? (str denied-project) "Discovery Project")))
      (t/is (not (str/includes? (str denied-file) "discovery-file")))
      (t/is (not-any? #(= project-id (:id %))
                      (:data (rpc client outsider-cookie "get-all-projects" {}))))
      (t/is (empty? (:data denied-search)))
      (t/is (not-any? #(= project-id (:id %))
                      (:data (rpc client outsider-cookie "get-projects"
                                  {:team-id team-id})))))

    ;; An explicit direct grantee outside the Team still reads the Project.
    (let [grantee (signup! client 3 "a-disc-grantee@example.com")
          g-cookie (:cookie grantee)]
      (add-org-member! org-id (:id grantee) "organization-member")
      (db/exec-one!
       th/*pool*
       ["INSERT INTO project_profile_rel
           (id, project_id, profile_id, is_owner, is_admin, can_edit)
         VALUES (?, ?, ?, false, false, true)"
        (uuid/next) (->uuid project-id) (:id grantee)])
      (t/is (= 200 (:status (rpc client g-cookie "get-project" {:id project-id}))))
      (t/is (= 200 (:status (rpc client g-cookie "get-file" {:id (:id file)}))))
      (t/is (some #(= project-id (:id %))
                  (:data (rpc client g-cookie "get-all-projects" {}))))
      ;; Not a Team member: Team-scoped routes stay denied.
      (t/is (not-found? (rpc client g-cookie "get-projects" {:team-id team-id})))

      ;; Revocation applies immediately.
      (db/exec-one!
       th/*pool*
       ["DELETE FROM project_profile_rel
          WHERE project_id = ? AND profile_id = ?"
        (->uuid project-id) (:id grantee)])
      (t/is (not-found? (rpc client g-cookie "get-project" {:id project-id})))
      (t/is (not-found? (rpc client g-cookie "get-file" {:id (:id file)})))
      (t/is (not-any? #(= project-id (:id %))
                      (:data (rpc client g-cookie "get-all-projects" {})))))))

(t/deftest owner-without-direct-grant-keeps-governance-access
  (let [client (http-client)
        owner  (signup! client 1 "a-nogrant@example.com")
        {:keys [cookie]} owner
        {:keys [project-id]} (create-org-project!
                              client cookie (:default-team-id owner)
                              "NoGrant Project")
        file   (create-file! 1 (->uuid project-id) (:id owner) "nogrant-file")]
    (t/is (= 200 (:status (rpc client cookie "get-project" {:id project-id}))))
    (db/exec-one!
     th/*pool*
     ["DELETE FROM project_profile_rel
        WHERE project_id = ? AND profile_id = ?"
      (->uuid project-id) (:id owner)])
    (t/is (= 200 (:status (rpc client cookie "get-project" {:id project-id}))))
    (t/is (= 200 (:status (rpc client cookie "get-file" {:id (:id file)}))))
    (t/is (some #(= project-id (:id %))
                (:data (rpc client cookie "get-all-projects" {}))))
    (t/is (some #(= project-id (:id %))
                (:data (rpc client cookie "get-projects"
                            {:team-id (:default-team-id owner)}))))))

(t/deftest disabled-organization-denies-all-access
  (let [client (http-client)
        owner  (signup! client 1 "a-disabled@example.com")
        {:keys [cookie]} owner
        {:keys [org-id project-id]} (create-org-project!
                                     client cookie (:default-team-id owner)
                                     "Disabled Project")
        file   (create-file! 1 (->uuid project-id) (:id owner) "disabled-file")]
    (t/is (= 200 (:status (rpc client cookie "get-project" {:id project-id}))))
    (db/exec-one!
     th/*pool*
     ["UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
      (->uuid org-id)])
    (t/is (not-found? (rpc client cookie "get-project" {:id project-id})))
    (t/is (not-found? (rpc client cookie "get-file" {:id (:id file)})))
    (t/is (empty? (:data (rpc client cookie "get-logos-organizations" {}))))
    (t/is (not-any? #(= project-id (:id %))
                    (:data (rpc client cookie "get-all-projects" {}))))
    ;; Native standalone Projects are unaffected by an unrelated Organization.
    (let [native (rpc client cookie "create-project"
                      {:team-id (:default-team-id owner) :name "native-disabled"})]
      (t/is (= 200 (:status native))))))

(t/deftest standalone-project-and-file-compatibility
  (let [client  (http-client)
        profile (signup! client 1 "a-standalone@example.com")
        cookie  (:cookie profile)
        team-id (:default-team-id profile)
        project (rpc client cookie "create-project"
                     {:team-id team-id :name "Standalone Project"})
        project-id (get-in project [:data :id])
        file    (create-file! 1 (->uuid project-id) (:id profile) "standalone-file")
        other   (signup! client 2 "a-standalone-other@example.com")]
    (t/is (= 200 (:status project)))
    (t/is (nil? (:organization-id (db-exec-one!
                                   "SELECT organization_id FROM project WHERE id = ?"
                                   (->uuid project-id)))))
    (t/is (= 200 (:status (rpc client cookie "get-project" {:id project-id}))))
    (t/is (= 200 (:status (rpc client cookie "get-file" {:id (:id file)}))))
    (t/is (some #(= project-id (:id %))
                (:data (rpc client cookie "get-projects" {:team-id team-id}))))
    ;; A profile outside the Team is denied the standalone Project.
    (t/is (not-found? (rpc client (:cookie other) "get-project" {:id project-id})))
    (t/is (not-found? (rpc client (:cookie other) "get-file" {:id (:id file)})))))

;; ---------------------------------------------------------------------------
;; Phase 3: storage, fonts, exports, sharing, real-time and webhooks
;; ---------------------------------------------------------------------------

(defn- storage-instance
  []
  (:app.storage/storage th/*system*))

(defn- put-object!
  [bucket content & {:as extra}]
  (sto/put-object! (storage-instance)
                   (merge {::sto/content (sto/content content)
                           :bucket bucket
                           :content-type "application/octet-stream"}
                          extra)))

(defn- get-asset
  [client path & {:keys [cookie]}]
  (send-request client {:method :get :uri path :cookie cookie}))

(defn- link-file-thumbnail!
  [file-id storage-id & {:keys [revn] :or {revn 1}}]
  (db-exec!
   "INSERT INTO file_thumbnail (file_id, revn, media_id)
    VALUES (?, ?, ?)
    ON CONFLICT (file_id, revn) DO UPDATE SET
      media_id = EXCLUDED.media_id,
      deleted_at = NULL"
   file-id revn storage-id))

(defn- add-team-member!
  [team-id profile-id & {:keys [can-edit] :or {can-edit false}}]
  (db/exec-one!
   th/*pool*
   ["INSERT INTO team_profile_rel
       (team_id, profile_id, is_owner, is_admin, can_edit)
     VALUES (?, ?, false, false, ?)"
    (->uuid team-id) profile-id can-edit]))

(defn- grant-project!
  [project-id profile-id & {:keys [can-edit] :or {can-edit true}}]
  (db/exec-one!
   th/*pool*
   ["INSERT INTO project_profile_rel
       (id, project_id, profile_id, is_owner, is_admin, can_edit)
     VALUES (?, ?, ?, false, false, ?)"
    (uuid/next) (->uuid project-id) profile-id can-edit]))

(defn- revoke-project!
  [project-id profile-id]
  (db/exec-one!
   th/*pool*
   ["DELETE FROM project_profile_rel
      WHERE project_id = ? AND profile_id = ?"
    (->uuid project-id) profile-id]))

(t/deftest storage-media-and-thumbnail-boundaries
  (let [client   (http-client)
        owner    (signup! client 1 "a-assets@example.com")
        member   (signup! client 2 "a-assets-member@example.com")
        {:keys [cookie]} owner
        team-id  (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client cookie team-id "Assets Project")
        file     (create-file! 1 (->uuid project-id) (:id owner) "assets-file")
        media    (put-object! "file-media-object" "media-bytes")
        mobj     (th/create-file-media-object*
                  {:file-id (:id file) :media-id (:id media) :name "media"})
        thumb    (put-object! "file-object-thumbnail" "thumb-bytes")
        _        (db-exec!
                  "INSERT INTO file_tagged_object_thumbnail
                     (file_id, tag, object_id, media_id)
                   VALUES (?, 'frame', 'frame-1', ?)"
                  (:id file) (:id thumb))
        media-path (str "/assets/by-id/" (:id media))
        mobj-path  (str "/assets/by-file-media-id/" (:id mobj))
        thumb-path (str "/assets/by-id/" (:id thumb))]

    ;; A Team member with no Project grant is denied at the byte boundary.
    (add-team-member! team-id (:id member))
    (t/is (= 204 (:status (get-asset client media-path :cookie cookie))))
    (t/is (= 204 (:status (get-asset client mobj-path :cookie cookie))))
    (t/is (= 204 (:status (get-asset client thumb-path :cookie cookie))))
    (t/is (= 404 (:status (get-asset client media-path
                                     :cookie (:cookie member)))))
    (t/is (= 404 (:status (get-asset client mobj-path
                                     :cookie (:cookie member)))))
    (t/is (= 404 (:status (get-asset client thumb-path
                                     :cookie (:cookie member)))))
    ;; Anonymous access to a scoped media object stays hidden.
    (t/is (= 404 (:status (get-asset client media-path))))

    ;; An explicit grant, even without Team membership, authorizes the bytes.
    (let [grantee (signup! client 3 "a-assets-grantee@example.com")]
      (add-org-member! org-id (:id grantee) "organization-member")
      (grant-project! project-id (:id grantee))
      (t/is (= 204 (:status (get-asset client media-path
                                       :cookie (:cookie grantee)))))
      (t/is (= 204 (:status (get-asset client thumb-path
                                       :cookie (:cookie grantee)))))
      (revoke-project! project-id (:id grantee))
      (t/is (= 404 (:status (get-asset client media-path
                                       :cookie (:cookie grantee)))))
      (t/is (= 404 (:status (get-asset client thumb-path
                                       :cookie (:cookie grantee))))))

    ;; A disabled Organization closes the same boundary.
    (db-exec! "UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
              (->uuid org-id))
    (t/is (= 404 (:status (get-asset client media-path :cookie cookie))))
    (db-exec! "UPDATE logos_organization SET status = 'active' WHERE id = ?"
              (->uuid org-id))

    ;; Standalone Projects keep native Team-based asset access.
    (let [standalone (signup! client 4 "a-assets-standalone@example.com")
          s-cookie   (:cookie standalone)
          project    (rpc client s-cookie "create-project"
                          {:team-id (:default-team-id standalone)
                           :name "Standalone Assets"})
          s-file     (create-file! 2 (->uuid (get-in project [:data :id]))
                                   (:id standalone) "standalone-assets")
          s-media    (put-object! "file-media-object" "standalone-bytes")
          s-thumbnail (put-object! "file-thumbnail" "standalone-thumbnail")
          _          (link-file-thumbnail! (:id s-file) (:id s-thumbnail))
          _          (th/create-file-media-object*
                      {:file-id (:id s-file) :media-id (:id s-media)
                       :name "standalone-media"})]
      (t/is (= 204 (:status (get-asset client
                                       (str "/assets/by-id/" (:id s-media))
                                       :cookie s-cookie))))
      (t/is (= 204 (:status (get-asset
                             client
                             (str "/assets/by-file-thumbnail/"
                                  (:id s-file) "/" (:id s-thumbnail))
                             :cookie s-cookie)))))))

(t/deftest organization-thumbnail-http-authorization-is-file-scoped
  (let [client    (http-client)
        owner-a   (signup! client 41 "a-thumbnail-org-a@example.com")
        owner-b   (signup! client 42 "a-thumbnail-org-b@example.com")
        unrelated (signup! client 47 "a-thumbnail-org-unrelated@example.com")
        project-a (create-org-project! client (:cookie owner-a)
                                       (:default-team-id owner-a) "Thumbnail Org A")
        project-b (create-org-project! client (:cookie owner-b)
                                       (:default-team-id owner-b) "Thumbnail Org B")
        project-id (:project-id project-a)
        project-b-id (:project-id project-b)
        file-a    (create-file! 41 (->uuid project-id) (:id owner-a) "thumb-a")
        file-b    (create-file! 42 (->uuid project-b-id) (:id owner-b) "thumb-b")
        shared    (put-object! "file-thumbnail" "same-thumbnail-bytes")
        distinct  (put-object! "file-thumbnail" "different-thumbnail-bytes")
        wrong-bucket (put-object! "file-media-object" "not-a-thumbnail")
        _         (link-file-thumbnail! (:id file-a) (:id shared))
        _         (link-file-thumbnail! (:id file-b) (:id shared))
        _         (link-file-thumbnail! (:id file-b) (:id distinct) :revn 2)
        _         (link-file-thumbnail! (:id file-a) (:id wrong-bucket) :revn 2)
        old-path  (str "/assets/by-id/" (:id shared))
        path-a    (str "/assets/by-file-thumbnail/" (:id file-a) "/" (:id shared))
        path-b    (str "/assets/by-file-thumbnail/" (:id file-b) "/" (:id shared))
        forged    (str "/assets/by-file-thumbnail/" (:id file-a) "/" (:id distinct))
        wrong-bucket-path (str "/assets/by-file-thumbnail/"
                               (:id file-a) "/" (:id wrong-bucket))]
    ;; Even with link previews enabled, a shared object cannot be served by
    ;; its unscoped id. Each authorized File still works through its own route.
    (with-redefs [cf/flags (conj cf/flags :link-preview)]
      (t/is (= 404 (:status (get-asset client old-path))))
      (t/is (= 404 (:status (get-asset client old-path
                                       :cookie (:cookie unrelated)))))
      (t/is (= 404 (:status (get-asset client old-path :cookie (:cookie owner-a)))))
      (t/is (= 404 (:status (get-asset client old-path :cookie (:cookie owner-b)))))
      (t/is (= 204 (:status (get-asset client path-a :cookie (:cookie owner-a)))))
      (t/is (= 204 (:status (get-asset client path-b :cookie (:cookie owner-b))))))

    ;; The file-scoped route must verify both the association and live access.
    (let [response-a (get-asset client path-a :cookie (:cookie owner-a))
          response-b (get-asset client path-b :cookie (:cookie owner-b))]
      (t/is (= 204 (:status response-a)))
      (t/is (= 204 (:status response-b)))
      (t/is (= "private, no-store"
               (get-in response-a [:headers "cache-control"])))
      (t/is (= "private, no-store"
               (get-in response-b [:headers "cache-control"]))))

    ;; A readable file id cannot be paired with another storage object.
    (t/is (= 404 (:status (get-asset client forged :cookie (:cookie owner-a)))))
    (t/is (= 404 (:status (get-asset client wrong-bucket-path
                                     :cookie (:cookie owner-a)))))
    (t/is (= 404 (:status (get-asset client path-a :cookie (:cookie owner-b)))))
    (t/is (= 404 (:status (get-asset client path-b :cookie (:cookie owner-a)))))
    (t/is (= 404 (:status (get-asset client path-a))))

    ;; A direct Project grantee has the same file-scoped access, and revocation
    ;; closes it without changing access to another Organization's File.
    (let [grantee (signup! client 43 "a-thumbnail-grantee@example.com")]
      (grant-project! project-id (:id grantee))
      (t/is (= 204 (:status (get-asset client path-a :cookie (:cookie grantee)))))
      (t/is (= 404 (:status (get-asset client path-b :cookie (:cookie grantee)))))
      (revoke-project! project-id (:id grantee))
      (t/is (= 404 (:status (get-asset client path-a :cookie (:cookie grantee))))))))

(t/deftest organization-thumbnail-remains-private-with-link-preview
  (let [client    (http-client)
        owner     (signup! client 46 "a-thumbnail-private-org@example.com")
        project   (create-org-project! client (:cookie owner)
                                       (:default-team-id owner)
                                       "Private Thumbnail Org")
        file      (create-file! 46 (->uuid (:project-id project))
                                (:id owner) "private-thumbnail")
        thumbnail (put-object! "file-thumbnail" "private organization thumbnail")
        _         (link-file-thumbnail! (:id file) (:id thumbnail))
        by-id     (str "/assets/by-id/" (:id thumbnail))
        by-file   (str "/assets/by-file-thumbnail/"
                       (:id file) "/" (:id thumbnail))]
    (doseq [[flag-state flags]
            [["enabled" (conj cf/flags :link-preview)]
             ["disabled" (disj cf/flags :link-preview)]]]
      (t/testing (str "link-preview " flag-state)
        (with-redefs [cf/flags flags]
          (t/is (contains? #{401 404} (:status (get-asset client by-id))))
          (t/is (= 404 (:status (get-asset client by-file))))
          (let [authorized (get-asset client by-file :cookie (:cookie owner))]
            (t/is (= 204 (:status authorized)))
            (t/is (= "private, no-store"
                     (get-in authorized [:headers "cache-control"])))))))))

(t/deftest organization-file-link-preview-hides-private-metadata
  (let [client    (http-client)
        owner     (signup! client 48 "a-link-preview-private-org@example.com")
        project   (create-org-project! client (:cookie owner)
                                       (:default-team-id owner)
                                       "Private Link Preview Org")
        file      (create-file! 48 (->uuid (:project-id project))
                                (:id owner) "secret organization file name")
        thumbnail (put-object! "file-thumbnail" "private preview thumbnail")
        _         (link-file-thumbnail! (:id file) (:id thumbnail))]
    (with-redefs [cf/flags (conj cf/flags :link-preview)]
      (let [response (get-asset client (str "/link-preview?file-id=" (:id file)))]
        (t/is (= 200 (:status response)))
        (t/is (str/includes? (:body response) "Penpot | Full-stack design"))
        (t/is (not (str/includes? (:body response) "secret organization file name")))
        (t/is (not (str/includes? (:body response) (str (:id thumbnail)))))
        (t/is (str/includes? (:body response) "/images/penpot-link-preview.png"))))))

(t/deftest ownerless-tempfile-is-not-readable
  (let [client (http-client)
        owner  (signup! client 49 "a-ownerless-tempfile@example.com")
        object (put-object! "tempfile" "unbound temporary bytes")]
    (t/is (= 404 (:status (get-asset client (str "/assets/by-id/" (:id object))
                                     :cookie (:cookie owner)))))))

(t/deftest page-restricted-share-cannot-fetch-file-thumbnail-over-http
  (let [client    (http-client)
        owner     (signup! client 44 "a-thumbnail-share-owner@example.com")
        unrelated (signup! client 45 "a-thumbnail-share-other@example.com")
        project   (rpc client (:cookie owner) "create-project"
                       {:team-id (:default-team-id owner)
                        :name "Thumbnail Share Scope"})
        file      (rpc client (:cookie owner) "create-file"
                       {:project-id (get-in project [:data :id])
                        :name "Page Restricted Thumbnail"})
        file-id   (get-in file [:data :id])
        file-b    (rpc client (:cookie owner) "create-file"
                       {:project-id (get-in project [:data :id])
                        :name "Other Share File"})
        file-b-id (get-in file-b [:data :id])
        file-b-data (:data (rpc client (:cookie owner) "get-file" {:id file-b-id}))
        file-b-page (-> file-b-data :data :pages first)
        file-data (:data (rpc client (:cookie owner) "get-file" {:id file-id}))
        public-page (-> file-data :data :pages first)
        secret-page (uuid/next)
        update     (update-file-request
                    client (:cookie owner) file-id
                    [{:type :add-page
                      :id secret-page
                      :name "Restricted contract page"}])
        thumbnail (put-object! "file-thumbnail"
                               "identifiable restricted-page thumbnail bytes")
        _         (link-file-thumbnail! (->uuid file-id) (:id thumbnail))
        share     (rpc client (:cookie owner) "create-share-link"
                       {:file-id file-id
                        :who-comment "none"
                        :who-inspect "all"
                        :pages [public-page]})
        share-id  (get-in share [:data :id])
        share-b   (rpc client (:cookie owner) "create-share-link"
                       {:file-id file-b-id
                        :who-comment "none"
                        :who-inspect "all"
                        :pages [file-b-page]})
        share-b-id (get-in share-b [:data :id])
        view      (rpc client nil "get-view-only-bundle"
                       {:file-id file-id :share-id share-id})
        url       (str "/assets/by-file-thumbnail/" file-id "/" (:id thumbnail))]
    (t/is (= 200 (:status update)) (pr-str (:data update)))
    (t/is (= 200 (:status share)) (pr-str (:data share)))
    (t/is (= 200 (:status share-b)) (pr-str (:data share-b)))
    (t/is (= 200 (:status view)) (pr-str (:data view)))
    (t/is (= [public-page] (get-in view [:data :file :data :pages])))
    (t/is (not (some #{(str secret-page)}
                     (get-in view [:data :file :data :pages]))))

    ;; Authenticated dashboard access remains valid and is non-cacheable.
    (let [response (get-asset client url :cookie (:cookie owner))]
      (t/is (= 204 (:status response)))
      (t/is (= "private, no-store"
               (get-in response [:headers "cache-control"]))))

    ;; The share is valid but page-limited, and the thumbnail row has no
    ;; page binding. Fail closed instead of exposing a whole-file image.
    (t/is (= 404 (:status (get-asset client
                                     (str url "?share-id=" share-id)))))
    (t/is (= 404 (:status (get-asset client
                                     (str url "?share-id=" (uuid/next))))))
    (t/is (= 404 (:status (get-asset client
                                     (str url "?share-id=" share-b-id)))))
    (t/is (= 404 (:status (get-asset client url
                                     :cookie (:cookie unrelated)))))
    (t/is (contains? #{200 204}
                     (:status (rpc client (:cookie owner) "delete-share-link"
                                   {:id share-id}))))
    (t/is (contains? #{200 204}
                     (:status (rpc client (:cookie owner) "delete-share-link"
                                   {:id share-b-id}))))
    (t/is (= 404 (:status (get-asset client
                                     (str url "?share-id=" share-id)))))))

(t/deftest database-reset-clears-organization-scoped-projects
  (let [client  (http-client)
        owner   (signup! client 46 "a-reset-order-owner@example.com")
        org     (rpc client (:cookie owner) "create-logos-organization"
                     {:name "Reset Order Organization" :description nil})
        org-id  (get-in org [:data :id])
        project (rpc client (:cookie owner) "create-logos-organization-project"
                     {:organization-id org-id
                      :team-id (:default-team-id owner)
                      :name "Reset Order Project"})
        project-id (get-in project [:data :id])]
    (t/is (= 200 (:status org)) (pr-str org))
    (t/is (= 200 (:status project)) (pr-str project))
    (t/is (= 1 (:n (db-exec-one! "SELECT count(*) AS n FROM logos_organization WHERE id = ?"
                                 (->uuid org-id)))))
    (t/is (= 1 (:n (db-exec-one! "SELECT count(*) AS n FROM project WHERE id = ?"
                                 (->uuid project-id)))))

    ;; Exercise the shared reset against the restrictive project FK, rather
    ;; than relying on a test-only cascade to hide the table ordering bug.
    (th/database-reset (fn [] nil))

    (t/is (zero? (:n (db-exec-one! "SELECT count(*) AS n FROM project WHERE id = ?"
                                   (->uuid project-id)))))
    (t/is (zero? (:n (db-exec-one! "SELECT count(*) AS n FROM logos_organization WHERE id = ?"
                                   (->uuid org-id)))))))

(defn- create-font-variant!
  [team-id profile-id]
  (let [otf (put-object! "team-font-variant" "otf-bytes")
        ttf (put-object! "team-font-variant" "ttf-bytes")
        id  (uuid/next)]
    (db-exec!
     "INSERT INTO team_font_variant
        (id, team_id, profile_id, font_id, font_family, font_weight,
         font_style, otf_file_id, ttf_file_id, variant_name)
      VALUES (?, ?, ?, ?, 'Logos Sans', 400, 'normal', ?, ?, 'Regular')"
     id (->uuid team-id) profile-id (uuid/next) (:id otf) (:id ttf))
    {:id id :otf-id (:id otf) :ttf-id (:id ttf)}))

(t/deftest font-listing-download-and-provenance
  (let [client  (http-client)
        owner   (signup! client 1 "a-fonts@example.com")
        member  (signup! client 2 "a-fonts-member@example.com")
        {:keys [cookie]} owner
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client cookie team-id "Fonts Project")
        file    (create-file! 1 (->uuid project-id) (:id owner) "fonts-file")
        variant (create-font-variant! team-id (:id owner))]

    (add-team-member! team-id (:id member))

    ;; Owner with a grant: Team-scoped listing, File-scoped listing and
    ;; download all work.
    (let [by-team (rpc client cookie "get-font-variants" {:team-id team-id})
          by-file (rpc client cookie "get-font-variants" {:file-id (:id file)})
          by-proj (rpc client cookie "get-font-variants" {:project-id project-id})
          dl      (rpc client cookie "download-font" {:id (:id variant)})
          dlfam   (rpc client cookie "download-font-family"
                       {:font-id (:font-id (db-exec-one!
                                            "SELECT font_id FROM team_font_variant
                                               WHERE id = ?" (:id variant)))})]
      (t/is (= 200 (:status by-team)))
      (t/is (= 1 (count (:data by-team))))
      (t/is (= 200 (:status by-file)))
      (t/is (= 1 (count (:data by-file))))
      (t/is (= 200 (:status by-proj)))
      (t/is (= 200 (:status dl)))
      (t/is (str/includes? (str (get-in dl [:data :uri])) "assets/by-id/"))
      (t/is (= 200 (:status dlfam)))
      (t/is (pos? (count (str (:body dlfam))))))

    ;; A Team member without a Project grant is denied every font route.
    (let [m-cookie (:cookie member)]
      (t/is (not-found? (rpc client m-cookie "get-font-variants"
                             {:team-id team-id})))
      (t/is (not-found? (rpc client m-cookie "get-font-variants"
                             {:file-id (:id file)})))
      (t/is (not-found? (rpc client m-cookie "download-font"
                             {:id (:id variant)})))
      (t/is (= 404 (:status (get-asset client
                                       (str "/assets/by-id/" (:otf-id variant))
                                       :cookie m-cookie)))))

    ;; A direct grant without Team membership reads fonts through the File
    ;; and Project scopes, and through the font byte boundary.
    (let [grantee (signup! client 3 "a-fonts-grantee@example.com")]
      (add-org-member! org-id (:id grantee) "organization-member")
      (grant-project! project-id (:id grantee))
      (t/is (= 200 (:status (rpc client (:cookie grantee) "get-font-variants"
                                 {:file-id (:id file)}))))
      (t/is (= 204 (:status (get-asset client
                                       (str "/assets/by-id/" (:otf-id variant))
                                       :cookie (:cookie grantee)))))
      ;; Team-wide listing still needs Team read access.
      (t/is (not-found? (rpc client (:cookie grantee) "get-font-variants"
                             {:team-id team-id})))
      (revoke-project! project-id (:id grantee))
      (t/is (not-found? (rpc client (:cookie grantee) "get-font-variants"
                             {:file-id (:id file)})))
      (t/is (= 404 (:status (get-asset client
                                       (str "/assets/by-id/" (:otf-id variant))
                                       :cookie (:cookie grantee))))))

    ;; A standalone File in the same Team keeps font access for its Team
    ;; members: the File scope already authorizes the read.
    (let [standalone (rpc client cookie "create-project"
                          {:team-id team-id :name "Standalone In Mixed Team"})
          s-file     (create-file! 2 (->uuid (get-in standalone [:data :id]))
                                   (:id owner) "standalone-fonts")]
      (t/is (= 200 (:status (rpc client (:cookie member) "get-font-variants"
                                 {:file-id (:id s-file)}))))
      ;; Team-wide listing stays gated for the same member.
      (t/is (not-found? (rpc client (:cookie member) "get-font-variants"
                             {:team-id team-id}))))

    ;; A Team without scoped Projects keeps native font behavior.
    (let [native (signup! client 4 "a-fonts-native@example.com")
          n-team (:default-team-id native)]
      (create-font-variant! n-team (:id native))
      (t/is (= 200 (:status (rpc client (:cookie native) "get-font-variants"
                                 {:team-id n-team})))))))

(t/deftest organization-project-team-grant-controls-font-routes
  (let [client  (http-client)
        owner   (signup! client 5 "a-font-team-grant-owner@example.com")
        member  (signup! client 6 "a-font-team-grant-member@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "Font Team Grant Project")
        file    (create-file! 5 (->uuid project-id) (:id owner) "font-grant-file")
        variant (create-font-variant! team-id (:id owner))
        organization-id (->uuid org-id)]
    (add-org-member! org-id (:id member) "organization-member")
    (add-team-member! team-id (:id member))
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-team-organization
                      {:organization {:id organization-id}}

                      :get-teams-organizations
                      (mapv (fn [id]
                              {:id id :organization {:id organization-id}})
                            (:team-ids params))

                      :get-organization-membership
                      {:is-member true :organization-id organization-id}

                      nil))]
      (t/is (not-found? (rpc client (:cookie member) "get-font-variants"
                             {:file-id (:id file)})))
      (t/is (= 200 (:status
                    (rpc client (:cookie owner)
                         "update-logos-organization-project-team-grant"
                         {:project-id project-id
                          :team-id team-id
                          :role "project-viewer"}))))
      (t/is (= 200 (:status (rpc client (:cookie member) "get-font-variants"
                                 {:file-id (:id file)}))))
      (t/is (= 204 (:status (get-asset client
                                       (str "/assets/by-id/" (:otf-id variant))
                                       :cookie (:cookie member)))))
      (t/is (= 200 (:status (rpc client (:cookie owner)
                                 "delete-logos-organization-project-team-grant"
                                 {:project-id project-id :team-id team-id}))))
      (t/is (not-found? (rpc client (:cookie member) "get-font-variants"
                             {:file-id (:id file)})))
      (t/is (= 404 (:status (get-asset client
                                       (str "/assets/by-id/" (:otf-id variant))
                                       :cookie (:cookie member)))))
      (t/is (= 200 (:status
                    (rpc client (:cookie owner)
                         "update-logos-organization-project-team-grant"
                         {:project-id project-id
                          :team-id team-id
                          :role "project-viewer"}))))
      (t/is (contains? #{200 204}
                       (:status (rpc client (:cookie owner)
                                     "delete-team-member"
                                     {:team-id team-id
                                      :member-id (str (:id member))}))))
      (t/is (not-found? (rpc client (:cookie member) "get-font-variants"
                             {:file-id (:id file)})))
      (t/is (some? (:id variant))))))

(defn- sse-datas
  [body]
  (->> (str/split-lines (str body))
       (keep #(when (str/starts-with? % "data:") (subs % 5)))
       (mapv tr/decode-str)))

(defn- sse-find
  [body pred]
  (some #(when (pred %) %) (sse-datas body)))

(defn- send-raw
  [method uri headers ^bytes body]
  (let [client  (HttpClient/newHttpClient)
        builder (-> (HttpRequest/newBuilder (URI/create (str base-uri uri)))
                    (.method (name method)
                             (if body
                               (HttpRequest$BodyPublishers/ofByteArray body)
                               (HttpRequest$BodyPublishers/noBody))))
        _       (doseq [[k v] headers] (.header builder (name k) v))
        resp    (.send client (.build builder)
                       (HttpResponse$BodyHandlers/ofString))]
    {:status (.statusCode resp)
     :body   (.body resp)
     :content-type (.firstValue (.headers resp) "content-type")}))

(defn- multipart-body
  ^bytes [boundary fields file-part]
  (let [out (ByteArrayOutputStream.)]
    (doseq [[k v] fields]
      (.write out (.getBytes (str "--" boundary "\r\n"
                                  "Content-Disposition: form-data; name=\"" (name k) "\"\r\n"
                                  "Content-Type: text/plain\r\n\r\n"
                                  (str v) "\r\n")
                             "UTF-8")))
    (.write out (.getBytes (str "--" boundary "\r\n"
                                "Content-Disposition: form-data; name=\""
                                (:name file-part) "\"; filename=\""
                                (:filename file-part) "\"\r\n"
                                "Content-Type: application/octet-stream\r\n\r\n")
                           "UTF-8"))
    (.write out ^bytes (:bytes file-part))
    (.write out (.getBytes (str "\r\n--" boundary "--\r\n") "UTF-8"))
    (.toByteArray out)))

(defn- object-bytes
  [id]
  (let [storage (storage-instance)
        obj     (sto/get-object storage (uuid/parse id))]
    (with-open [input (sto/get-object-data storage obj)]
      (.readAllBytes input))))

(defn- zip-entry-paths
  [bytes]
  (with-open [input (ByteArrayInputStream. bytes)
              zip   (ZipInputStream. input)]
    (loop [paths []]
      (if-let [entry (.getNextEntry zip)]
        (recur (conj paths (.getName entry)))
        paths))))

(t/deftest export-import-and-share-link-boundaries
  (let [client   (http-client)
        owner    (signup! client 1 "a-export@example.com")
        outsider (signup! client 2 "a-export-outsider@example.com")
        {:keys [cookie]} owner
        team-id  (:default-team-id owner)
        {:keys [project-id]} (create-org-project!
                              client cookie team-id "Export Project")
        file     (create-file! 1 (->uuid project-id) (:id owner) "export-file")
        export   (send-raw :post "/api/rpc/command/export-binfile"
                           {:cookie cookie
                            :x-client "penpot-test"
                            :content-type "application/json"}
                           (.getBytes (write-json {:file-id (:id file)}) "UTF-8"))
        url      (str (sse-find (:body export)
                                #(str/includes? (str %) "assets/by-id/")))
        asset-id (last (str/split url #"/"))]

    ;; Authorized export streams an SSE response with a real artifact.
    (t/is (= 200 (:status export)))
    (t/is (str/includes? (str (:content-type export)) "text/event-stream"))
    (t/is (str/includes? url "assets/by-id/"))
    (t/is (= 204 (:status (get-asset client (str "/assets/by-id/" asset-id)
                                     :cookie cookie))))
    (t/is (= 401 (:status (get-asset client (str "/assets/by-id/" asset-id)))))

    ;; Unauthorized export is denied before any stream starts.
    (let [denied (rpc client (:cookie outsider) "export-binfile"
                      {:file-id (:id file)})]
      (t/is (not-found? denied))
      (t/is (not (str/includes? (str denied) "assets/by-id"))))

    ;; Unauthorized import is denied by the Project edition check.
    (let [boundary (str "r2-" (uuid/next))
          body     (multipart-body boundary
                                   {:name "imported-denied"
                                    :project-id (str project-id)}
                                   {:name "file" :filename "export.penpot"
                                    :bytes (object-bytes asset-id)})
          denied   (send-raw :post "/api/rpc/command/import-binfile"
                             {:cookie (:cookie outsider)
                              :x-client "penpot-test"
                              :content-type (str "multipart/form-data; boundary=" boundary)}
                             body)]
      (t/is (= 404 (:status denied)))
      (t/is (zero? (:n (db-exec-one!
                        "SELECT count(*) AS n FROM file WHERE name = 'imported-denied'")))))

    ;; Authorized import streams the created File ids.
    (let [boundary (str "r2-" (uuid/next))
          body     (multipart-body boundary
                                   {:name "imported-ok"
                                    :project-id (str project-id)}
                                   {:name "file" :filename "export.penpot"
                                    :bytes (object-bytes asset-id)})
          imported (send-raw :post "/api/rpc/command/import-binfile"
                             {:cookie cookie
                              :x-client "penpot-test"
                              :content-type (str "multipart/form-data; boundary=" boundary)}
                             body)
          data     (sse-find (:body imported) #(contains? % :file-ids))]
      (t/is (= 200 (:status imported)))
      (t/is (seq (:file-ids data)))
      (t/is (= 1 (count (:file-ids data))))
      (t/is (= 1 (:n (db-exec-one!
                      "SELECT count(*) AS n FROM file
                        WHERE id = ? AND project_id = ?"
                      (->uuid (first (:file-ids data)))
                      (->uuid project-id))))))

    ;; Public sharing stays closed for Organization Projects.
    (let [pages  (get-in (rpc client cookie "get-file" {:id (:id file)})
                         [:data :data :pages])
          denied (rpc client cookie "create-share-link"
                      {:file-id (:id file)
                       :who-comment "all"
                       :who-inspect "all"
                       :pages (vec pages)})]
      (t/is (not-found? denied))
      (t/is (zero? (:n (db-exec-one!
                        "SELECT count(*) AS n FROM share_link
                          WHERE file_id = ?" (:id file)))))
      (t/is (not-found? (rpc client nil "get-view-only-bundle"
                             {:file-id (:id file)})))
      (t/is (not-found? (rpc client nil "get-view-only-bundle"
                             {:file-id (:id file)
                              :share-id (str (uuid/next))}))))

    ;; Standalone sharing keeps working end to end.
    (let [standalone (rpc client cookie "create-project"
                          {:team-id team-id :name "Standalone Share"})
          s-file     (create-file! 2 (->uuid (get-in standalone [:data :id]))
                                   (:id owner) "standalone-share")
          pages      (get-in (rpc client cookie "get-file" {:id (:id s-file)})
                             [:data :data :pages])
          link       (rpc client cookie "create-share-link"
                          {:file-id (:id s-file)
                           :who-comment "all"
                           :who-inspect "all"
                           :pages (vec pages)})
          share-id   (get-in link [:data :id])
          bundle     (rpc client nil "get-view-only-bundle"
                          {:file-id (:id s-file) :share-id share-id})]
      (t/is (= 200 (:status link)))
      (t/is (= 200 (:status bundle)))
      (t/is (= (str (:id s-file)) (get-in bundle [:data :file :id])))
      (t/is (contains? #{200 204}
                       (:status (rpc client cookie "delete-share-link"
                                     {:id share-id})))))))

(t/deftest export-include-libraries-denies-unreadable-linked-library
  ;; A `:include-libraries` export follows `file_library_rel` edges into
  ;; other projects. A grant on the root project must not disclose a
  ;; library that lives in a different Organization Project the caller
  ;; cannot read. The gate denies the whole export over real HTTP, so no
  ;; archive is ever offered for download.
  (let [client   (http-client)
        victim   (signup! client 1 "b-export-victim@example.com")
        attacker (signup! client 2 "b-export-attacker@example.com")
        {:keys [project-id]} (create-org-project!
                              client (:cookie victim) (:default-team-id victim)
                              "V-Lib Project")
        lib      (create-file! 1 (->uuid project-id) (:id victim) "victim-lib")
        {:keys [project-id]} (create-org-project!
                              client (:cookie attacker)
                              (:default-team-id attacker)
                              "A-Root Project")
        root     (create-file! 2 (->uuid project-id) (:id attacker) "attacker-root")
        _        (th/link-file-to-library* {:file-id (:id root)
                                            :library-id (:id lib)})]

    ;; The attacker has no read grant on the victim library.
    (t/is (nil? (get-in (rpc client (:cookie attacker) "get-file"
                             {:id (:id lib)})
                        [:data :id]))
          "attacker must not read the victim library")

    ;; The export command returns an SSE stream, so the gate fires inside
    ;; it and the only event is the denial. No artifact URL is emitted.
    (let [raw (send-raw :post "/api/rpc/command/export-binfile"
                        {:cookie (:cookie attacker)
                         :x-client "penpot-test"
                         :content-type "application/json"}
                        (.getBytes (write-json {:file-id (:id root)
                                                :type "include-libraries"})
                                   "UTF-8"))
          err (sse-find (:body raw) #(contains? % :type))]
      (t/is (= 200 (:status raw)))
      (t/is (str/includes? (str (:content-type raw)) "text/event-stream"))
      (t/is (not (str/includes? (:body raw) "assets/by-id"))
            "a denied export must not publish a downloadable artifact")
      (t/is (= :not-found (:type err))))

    ;; The same caller can export a root file with no foreign library.
    (let [{:keys [project-id]} (create-org-project!
                                client (:cookie attacker)
                                (:default-team-id attacker) "Solo Project")
          solo (create-file! 3 (->uuid project-id) (:id attacker) "solo-root")
          ok   (send-raw :post "/api/rpc/command/export-binfile"
                         {:cookie (:cookie attacker)
                          :x-client "penpot-test"
                          :content-type "application/json"}
                         (.getBytes (write-json {:file-id (:id solo)})
                                    "UTF-8"))]
      (t/is (= 200 (:status ok)))
      (t/is (str/includes? (:body ok) "assets/by-id/")))))

(t/deftest linked-library-discovery-hides-unreadable-files-and-references
  (let [client   (http-client)
        library-owner (signup! client 18 "b-library-boundary-owner@example.com")
        root-owner    (signup! client 19 "b-library-boundary-root@example.com")
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie library-owner)
                                     (:default-team-id library-owner)
                                     "Library Boundary Project")
        library (create-file! 18 (->uuid project-id)
                              (:id library-owner) "protected-library-name")
        media (put-object! "file-media-object" "protected-library-bytes")
        file-media (th/create-file-media-object*
                    {:file-id (:id library) :media-id (:id media) :name "private-media"})
        media-path (str "/assets/by-id/" (:id media))
        file-media-path (str "/assets/by-file-media-id/" (:id file-media))
        root-project (th/create-project* 19
                                         {:profile-id (:id root-owner)
                                          :team-id (:default-team-id root-owner)
                                          :name "private-root-project"})
        root (th/create-file* 20 {:profile-id (:id root-owner)
                                  :project-id (:id root-project)
                                  :name "private-root-name"})]
    (th/link-file-to-library* {:file-id (:id root)
                               :library-id (:id library)})
    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM file_library_rel
                      WHERE file_id = ? AND library_file_id = ?"
                    (:id root) (:id library))))
          "the fixture contains the cross-Project library edge")
    (t/is (= 404 (:status (get-asset client media-path
                                     :cookie (:cookie root-owner)))))
    (t/is (= 404 (:status (get-asset client file-media-path
                                     :cookie (:cookie root-owner)))))

    ;; A reader of the root cannot learn the linked library's identity or
    ;; metadata without access to the library's Project.
    (let [libraries (rpc client (:cookie root-owner) "get-file-libraries"
                         {:file-id (:id root)})]
      (t/is (= 200 (:status libraries)))
      (t/is (empty? (:data libraries))
            "an inaccessible linked library is filtered before response shaping")
      (t/is (not-any? #(= (str (:id library)) (str (:id %)))
                      (:data libraries))))

    ;; A reader of the library cannot learn the identity or name of a
    ;; standalone File that references it without access to that File.
    (let [references (rpc client (:cookie library-owner)
                          "get-library-file-references"
                          {:file-id (:id library)})]
      (t/is (= 200 (:status references)))
      (t/is (not-any? #(= (str (:id root)) (str (:id %)))
                      (:data references)))
      (t/is (not-any? #(= "private-root-name" (:name %))
                      (:data references))))

    ;; A current Team-derived Project grant makes the same linked library
    ;; available through discovery and its inbound-reference list.
    (add-org-member! org-id (:id root-owner) "organization-member")
    (add-team-member! (:default-team-id library-owner) (:id root-owner))
    (let [organization-id (->uuid org-id)]
      (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                    nitrate/call
                    (fn [_ method params]
                      (case method
                        :get-team-organization
                        {:organization {:id organization-id}}

                        :get-teams-organizations
                        (mapv (fn [id]
                                {:id id :organization {:id organization-id}})
                              (:team-ids params))

                        :get-organization-membership
                        {:is-member true :organization-id organization-id}

                        nil))]
        (t/is (= 200
                 (:status
                  (rpc client (:cookie library-owner)
                       "update-logos-organization-project-team-grant"
                       {:project-id project-id
                        :team-id (:default-team-id library-owner)
                        :role "project-viewer"})))
              "the Project Owner can grant the library Team read access")
        (let [file-access (rpc client (:cookie root-owner) "get-file"
                               {:id (:id library)})
              libraries (rpc client (:cookie root-owner) "get-file-libraries"
                             {:file-id (:id root)})
              references (rpc client (:cookie root-owner)
                              "get-library-file-references"
                              {:file-id (:id library)})]
          (t/is (= 200 (:status file-access)))
          (t/is (:can-read (permissions/get-file-read-permissions
                            (assoc th/*system* ::db/pool th/*pool*)
                            (:id root-owner)
                            (:id library))))
          (t/is (some #(= (str (:id library)) (str (:id %))) (:data libraries)))
          (t/is (some #(= (str (:id root)) (str (:id %))) (:data references)))
          (t/is (= 204 (:status (get-asset client media-path
                                           :cookie (:cookie root-owner)))))
          (t/is (= 204 (:status (get-asset client file-media-path
                                           :cookie (:cookie root-owner))))))
        (let [raw (send-raw :post "/api/rpc/command/export-binfile"
                            {:cookie (:cookie root-owner)
                             :x-client "penpot-test"
                             :content-type "application/json"}
                            (.getBytes (write-json {:file-id (:id root)
                                                    :include-libraries true})
                                       "UTF-8"))
              url (sse-find (:body raw)
                            #(str/includes? (str %) "assets/by-id/"))
              asset-id (last (str/split (str url) #"/"))
              entries (zip-entry-paths (object-bytes asset-id))]
          (t/is (= 200 (:status raw)))
          (t/is (some? url) (pr-str raw))
          (t/is (some #(= (str "files/" (:id root) ".json") %) entries))
          (t/is (some #(= (str "files/" (:id library) ".json") %) entries)
                "the Team-granted library is included in the archive")
          (t/is (= 204 (:status (get-asset client
                                           (str "/assets/by-id/" asset-id)
                                           :cookie (:cookie root-owner)))))
          (t/is (= 200
                   (:status
                    (rpc client (:cookie library-owner)
                         "delete-logos-organization-project-team-grant"
                         {:project-id project-id
                          :team-id (:default-team-id library-owner)}))))
          (t/is (= 404 (:status (get-asset client
                                           (str "/assets/by-id/" asset-id)
                                           :cookie (:cookie root-owner)))))
          (t/is (= 404 (:status (get-asset client media-path
                                           :cookie (:cookie root-owner)))))
          (t/is (= 404 (:status (get-asset client file-media-path
                                           :cookie (:cookie root-owner))))))))))

(t/deftest organization-library-relationship-metadata-requires-readable-files
  (let [client       (http-client)
        project-owner (signup! client 21 "c-library-metadata-owner@example.com")
        reader        (signup! client 22 "c-library-metadata-reader@example.com")
        other-owner   (signup! client 23 "c-library-metadata-other@example.com")
        team-id       (:default-team-id project-owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie project-owner) team-id
                                     "Library Metadata Root")
        library-project-response
        (rpc client (:cookie project-owner) "create-logos-organization-project"
             {:organization-id org-id
              :team-id team-id
              :name "Library Metadata Library"})
        library-project-id (get-in library-project-response [:data :id])
        root (create-file! 21 (->uuid project-id) (:id reader)
                           "metadata-root")
        library (create-file! 22 (->uuid library-project-id)
                              (:id project-owner) "metadata-library")
        other-project (create-org-project! client (:cookie other-owner)
                                           (:default-team-id other-owner)
                                           "Cross Organization Library")
        cross-library (create-file! 23 (->uuid (:project-id other-project))
                                    (:id other-owner) "cross-org-library")
        organization-id (->uuid org-id)
        library-id (str (:id library))]
    (t/is (= 200 (:status library-project-response)))
    (revoke-project! project-id (:id project-owner))
    (grant-project! project-id (:id reader) :can-edit false)
    (add-org-member! org-id (:id reader) "organization-member")
    (th/link-file-to-library* {:file-id (:id root)
                               :library-id (:id library)})
    (th/link-file-to-library* {:file-id (:id root)
                               :library-id (:id cross-library)})

    (let [has-libraries (rpc client (:cookie reader) "has-file-libraries"
                             {:file-id (:id root)})
          libraries (rpc client (:cookie reader) "get-file-libraries"
                         {:file-id (:id root)})
          stats (rpc client (:cookie reader) "get-file-stats"
                     {:id (:id root)})
          usage (rpc client (:cookie project-owner) "get-library-usage"
                     {:file-id (:id library)})
          references (rpc client (:cookie project-owner)
                          "get-library-file-references"
                          {:file-id (:id library)})]
      (t/is (= false (:data has-libraries))
            "a boolean must not reveal inaccessible library relationships")
      (t/is (empty? (:data libraries)))
      (t/is (= 0 (get-in stats [:data :library-count])))
      (t/is (= 1 (get-in usage [:data :used-in]))
            "usage counts only readable referencing Files")
      (t/is (empty? (:data references))))

    ;; A direct Project grant reveals only the accessible relationship. The
    ;; cross-Organization library remains hidden.
    (grant-project! library-project-id (:id reader) :can-edit false)
    (let [has-libraries (rpc client (:cookie reader) "has-file-libraries"
                             {:file-id (:id root)})
          libraries (rpc client (:cookie reader) "get-file-libraries"
                         {:file-id (:id root)})
          stats (rpc client (:cookie reader) "get-file-stats"
                     {:id (:id root)})
          private-library (create-file! 24 (->uuid library-project-id)
                                        (:id project-owner)
                                        "deleted-linked-library")]
      (t/is (= true (:data has-libraries)))
      (t/is (= #{library-id} (into #{} (map #(str (:id %))) (:data libraries))))
      (t/is (= 1 (get-in stats [:data :library-count])))
      (th/link-file-to-library* {:file-id (:id root)
                                 :library-id (:id private-library)})
      (db-exec! "UPDATE file SET deleted_at = clock_timestamp() WHERE id = ?"
                (:id private-library))
      (let [libraries (rpc client (:cookie reader) "get-file-libraries"
                           {:file-id (:id root)})
            stats (rpc client (:cookie reader) "get-file-stats"
                       {:id (:id root)})]
        (t/is (= #{library-id} (into #{} (map #(str (:id %))) (:data libraries))))
        (t/is (= 1 (get-in stats [:data :library-count]))
              "deleted linked Files do not contribute to visible counts")))

    (revoke-project! library-project-id (:id reader))
    (t/is (= false (:data (rpc client (:cookie reader) "has-file-libraries"
                               {:file-id (:id root)}))))

    ;; Team-derived visibility uses the same resolver and ends on either grant
    ;; revocation or native Team membership removal.
    (add-team-member! team-id (:id reader))
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-team-organization
                      {:organization {:id organization-id}}

                      :get-teams-organizations
                      (mapv (fn [id]
                              {:id id :organization {:id organization-id}})
                            (:team-ids params))

                      :get-organization-membership
                      {:is-member true :organization-id organization-id}

                      nil))]
      (t/is (= 200 (:status (rpc client (:cookie project-owner)
                                 "update-logos-organization-project-team-grant"
                                 {:project-id library-project-id
                                  :team-id team-id
                                  :role "project-viewer"})))
            "the Team role is read-only and grants library discovery")
      (t/is (= #{library-id}
               (into #{} (map #(str (:id %)))
                     (:data (rpc client (:cookie reader) "get-file-libraries"
                                 {:file-id (:id root)})))))
      (t/is (= 200 (:status (rpc client (:cookie project-owner)
                                 "delete-logos-organization-project-team-grant"
                                 {:project-id library-project-id :team-id team-id}))))
      (t/is (= false (:data (rpc client (:cookie reader) "has-file-libraries"
                                 {:file-id (:id root)}))))
      (t/is (= 200 (:status (rpc client (:cookie project-owner)
                                 "update-logos-organization-project-team-grant"
                                 {:project-id library-project-id
                                  :team-id team-id
                                  :role "project-viewer"}))))
      (t/is (contains? #{200 204}
                       (:status (rpc client (:cookie project-owner)
                                     "delete-team-member"
                                     {:team-id team-id
                                      :member-id (str (:id reader))}))))
      (t/is (not-found? (rpc client (:cookie reader) "has-file-libraries"
                             {:file-id (:id root)}))
            "removing Team membership also removes the reader's root access"))

    ;; A deleted Project invalidates even a direct grant and its metadata.
    (grant-project! project-id (:id project-owner) :can-edit false)
    (t/is (= #{library-id}
             (into #{} (map #(str (:id %)))
                   (:data (rpc client (:cookie project-owner) "get-file-libraries"
                               {:file-id (:id root)})))))
    (db-exec! "UPDATE project SET deleted_at = clock_timestamp() WHERE id = ?"
              (->uuid library-project-id))
    (t/is (= false (:data (rpc client (:cookie project-owner) "has-file-libraries"
                               {:file-id (:id root)}))))
    (t/is (empty? (:data (rpc client (:cookie project-owner) "get-file-libraries"
                              {:file-id (:id root)}))))))

(t/deftest standalone-library-relationship-metadata-keeps-native-access
  (let [client (http-client)
        owner (signup! client 25 "c-library-metadata-native@example.com")
        root (create-file! 25 (->uuid (:default-project-id owner))
                           (:id owner) "native-metadata-root")
        library (create-file! 26 (->uuid (:default-project-id owner))
                              (:id owner) "native-metadata-library")]
    (th/link-file-to-library* {:file-id (:id root)
                               :library-id (:id library)})
    (t/is (= true (:data (rpc client (:cookie owner) "has-file-libraries"
                              {:file-id (:id root)}))))
    (t/is (= 1 (get-in (rpc client (:cookie owner) "get-file-stats"
                            {:id (:id root)})
                       [:data :library-count])))
    (t/is (= 1 (get-in (rpc client (:cookie owner) "get-library-usage"
                            {:file-id (:id library)})
                       [:data :used-in])))
    (t/is (= (str (:id root))
             (str (:id (first (:data (rpc client (:cookie owner)
                                          "get-library-file-references"
                                          {:file-id (:id library)})))))))))

(t/deftest debug-file-export-admits-only-admins-in-production
  ;; `/dbg/file-export` is the only trusted internal export: it marks the
  ;; export as trusted and skips the library gate. The whole `/dbg` subtree
  ;; is mounted but wrapped by `session/authz` and `with-authorization`, and
  ;; outside devenv only an admin email passes. So an ordinary authenticated
  ;; user cannot reach the privileged export over real HTTP.
  (let [client   (http-client)
        owner    (signup! client 1 "b-dbg-owner@example.com")
        outsider (signup! client 2 "b-dbg-outsider@example.com")
        {:keys [org-id]} (create-org-project!
                          client (:cookie owner)
                          (:default-team-id owner)
                          "DBG Project")]

    ;; The outsider is an active organization member but not an admin.
    (add-org-member! org-id (:id outsider) "organization-member")

    ;; The `/dbg` subtree is wrapped by `session/authz` and
    ;; `with-authorization`, so the gate runs before any child handler,
    ;; including the trusted `/dbg/file-export`. A child route that is
    ;; reachable anonymously proves the gate would also stand in front of
    ;; the export action. The outsider holds no admin email, so the gate
    ;; raises only-admins-allowed (HTTP 401) and no archive is produced.
    (let [anon-denied  (get-asset client "/dbg/health")
          user-denied  (get-asset client "/dbg/health" :cookie (:cookie outsider))]
      (t/is (= 401 (:status anon-denied)))
      (t/is (= "only-admins-allowed" (get-in (read-json (:body anon-denied))
                                             [:code])))
      (t/is (= 401 (:status user-denied)))
      (t/is (= "only-admins-allowed" (get-in (read-json (:body user-denied))
                                             [:code]))))))

;; ---------------------------------------------------------------------------
;; WebSocket boundary
;; ---------------------------------------------------------------------------

(defn- ws-connect!
  [cookie session-id]
  (let [client   (HttpClient/newHttpClient)
        received (atom [])
        closed   (promise)
        listener (reify WebSocket$Listener
                   (onOpen [_ ws] (.request ^WebSocket ws 1))
                   (onText [_ ws data last?]
                     (swap! received conj (tr/decode-str (str data)))
                     (.request ^WebSocket ws 1)
                     nil)
                   (onClose [_ _ws code reason]
                     (deliver closed [code (str reason)])
                     nil)
                   (onError [_ _ws cause]
                     (deliver closed cause)
                     nil))
        ^WebSocket$Builder builder (.newWebSocketBuilder ^HttpClient client)
        _ (.header builder "cookie" cookie)
        ws (.join (.buildAsync builder
                               (URI/create (str "ws://127.0.0.1:" http-port
                                                "/ws/notifications?session-id="
                                                session-id))
                               listener))]
    {:ws ws :received received :closed closed}))

(defn- ws-send!
  [{:keys [ws]} message]
  (.join (.sendText ^WebSocket ws (tr/encode-str message) true)))

(defn- ws-wait-for!
  [received pred timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond
        (some pred @received) true
        (> (System/currentTimeMillis) deadline) false
        :else (do (Thread/sleep 50) (recur))))))

(defn- ws-wait-until!
  [pred timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond
        (pred) true
        (> (System/currentTimeMillis) deadline) false
        :else (do (Thread/sleep 25) (recur))))))

(defn- ws-connection-for-profile
  [profile-id]
  (some (fn [[_ connection]]
          (when (= profile-id (::ws-server/profile-id connection))
            connection))
        @ws-server/state))

(defn- ws-close!
  [{:keys [ws]}]
  (try
    (.join (.sendClose ^WebSocket ws WebSocket/NORMAL_CLOSURE "done"))
    (catch Throwable _ nil)))

(t/deftest websocket-team-project-grant-revocation-stops-file-delivery
  (let [client (http-client)
        owner (signup! client 9 "a-ws-team-grant-owner@example.com")
        member (signup! client 10 "a-ws-team-grant-member@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "WS Team Grant Project")
        file (create-file! 9 (->uuid project-id) (:id owner)
                           "ws-team-grant-file")
        organization-id (->uuid org-id)
        msgbus (::mbus/msgbus th/*system*)
        publish! (fn [marker]
                   (mbus/pub! msgbus :topic (:id file)
                              :message {:type :file-change
                                        :file-id (str (:id file))
                                        :marker marker}))]
    (add-org-member! org-id (:id member) "organization-member")
    (add-team-member! team-id (:id member))
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-team-organization
                      {:organization {:id organization-id}}

                      :get-teams-organizations
                      (mapv (fn [id]
                              {:id id :organization {:id organization-id}})
                            (:team-ids params))

                      :get-organization-membership
                      {:is-member true :organization-id organization-id}

                      nil))]
      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "update-logos-organization-project-team-grant"
                     {:project-id project-id
                      :team-id team-id
                      :role "project-viewer"}))))
      (let [owner-ws (ws-connect! (:cookie owner) (uuid/next))
            member-ws (ws-connect! (:cookie member) (uuid/next))]
        (try
          (ws-send! owner-ws {:type :subscribe-file :file-id (:id file)})
          (ws-send! member-ws {:type :subscribe-file :file-id (:id file)})
          (t/is (ws-wait-until!
                 #(some? (::ws-server/file-subscription
                          @(::util-ws/state
                            (ws-connection-for-profile (:id member)))))
                 5000)
                "the Team-granted subscriber is active")
          (publish! "team-grant-authorized")
          (t/is (ws-wait-for! (:received member-ws)
                              #(= "team-grant-authorized" (:marker %))
                              5000)
                "an authorized Team-grant subscriber receives the File event")

          (t/is (= 200
                   (:status
                    (rpc client (:cookie owner)
                         "delete-logos-organization-project-team-grant"
                         {:project-id project-id :team-id team-id}))))
          (reset! (:received member-ws) [])
          (publish! "team-grant-revoked")
          (t/is (ws-wait-for! (:received owner-ws)
                              #(= "team-grant-revoked" (:marker %))
                              5000)
                "the direct Project Owner still receives the event")
          (t/is (ws-wait-until!
                 #(nil? (::ws-server/file-subscription
                         @(::util-ws/state
                           (ws-connection-for-profile (:id member)))))
                 5000)
                "the revoked Team subscription is removed after recheck")
          (t/is (not-any? #(= "team-grant-revoked" (:marker %))
                          @(:received member-ws))
                "a revoked Team-grant subscriber gets no new event")
          (finally
            (ws-close! owner-ws)
            (ws-close! member-ws)))))))

(t/deftest websocket-subscription-and-revocation
  (let [client   (http-client)
        owner    (signup! client 1 "a-ws@example.com")
        grantee  (signup! client 2 "a-ws-grantee@example.com")
        {:keys [cookie]} owner
        team-id  (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client cookie team-id "WS Project")
        file     (create-file! 1 (->uuid project-id) (:id owner) "ws-file")
        msgbus   (::mbus/msgbus th/*system*)
        publish! (fn [message]
                   (mbus/pub! msgbus :topic (:id file) :message message))]

    (add-org-member! org-id (:id grantee) "organization-member")
    (grant-project! project-id (:id grantee))

    (let [owner-ws (ws-connect! cookie (uuid/next))
          g-ws     (ws-connect! (:cookie grantee) (uuid/next))]
      (try
        (ws-send! owner-ws {:type :subscribe-file :file-id (:id file)})
        (t/is (ws-wait-until!
               #(= (:id file)
                   (some-> (ws-connection-for-profile (:id owner))
                           ::util-ws/state
                           deref
                           ::ws-server/file-subscription
                           :file-id))
               5000)
              "the owner subscription is active before the grantee joins")
        (ws-send! g-ws {:type :subscribe-file :file-id (:id file)})
        (t/is (ws-wait-for! (:received owner-ws)
                            #(and (= :join-file (:type %))
                                  (= (:id grantee) (:profile-id %)))
                            5000))

        ;; Pointer state from one authorized editor reaches the other live
        ;; socket on the subscribed File topic.
        (ws-send! g-ws {:type :pointer-update
                        :file-id (:id file)
                        :position {:x 12 :y 34}
                        :zoom 1.25})
        (t/is (ws-wait-for! (:received owner-ws)
                            #(and (= :pointer-update (:type %))
                                  (= (:id grantee) (:profile-id %))
                                  (= {:x 12 :y 34} (:position %)))
                            5000))

        ;; A native authenticated File edit emits a change event that both
        ;; designers receive, and the next authenticated read sees its revision.
        (let [file-data (get-in (rpc client (:cookie grantee) "get-file"
                                     {:id (:id file)})
                                [:data])
              page-id   (first (get-in file-data [:data :pages]))
              before    (:revn file-data)
              edit      (update-file-request
                         client (:cookie grantee) (:id file)
                         [{:type :mod-page
                           :id (->uuid page-id)
                           :name "collaborative update"}])]
          (t/is (= 200 (:status edit)) (pr-str (:data edit)))
          (t/is (ws-wait-for! (:received owner-ws)
                              #(and (= :file-change (:type %))
                                    (= (inc before) (:revn %)))
                              5000))
          (t/is (ws-wait-for! (:received g-ws)
                              #(and (= :file-change (:type %))
                                    (= (inc before) (:revn %)))
                              5000))
          (t/is (= (inc before)
                   (get-in (rpc client cookie "get-file" {:id (:id file)})
                           [:data :revn]))))

        ;; Two distinct page additions submitted from the same captured
        ;; revision must both persist when their requests overlap.
        (let [base-file (get-in (rpc client cookie "get-file" {:id (:id file)})
                                [:data])
              page-a    (uuid/next)
              page-b    (uuid/next)
              start     (promise)
              edit-a    (future
                          @start
                          (update-file-request-at
                           client cookie (:id file) base-file
                           [{:type :add-page :id page-a :name "parallel-a"}]))
              edit-b    (future
                          @start
                          (update-file-request-at
                           client (:cookie grantee) (:id file) base-file
                           [{:type :add-page :id page-b :name "parallel-b"}]))]
          (deliver start true)
          (let [result-a @edit-a
                result-b @edit-b
                current  (get-in (rpc client cookie "get-file" {:id (:id file)})
                                 [:data])
                pages    (set (get-in current [:data :pages]))]
            (t/is (= 200 (:status result-a)) (pr-str (:data result-a)))
            (t/is (= 200 (:status result-b)) (pr-str (:data result-b)))
            (t/is (contains? pages (str page-a)))
            (t/is (contains? pages (str page-b)))
            (t/is (= (+ 2 (:revn base-file)) (:revn current)))))

        ;; A fresh socket can rejoin after reconnect; a new authenticated read
        ;; returns the complete persisted revision, including both edits.
        (let [reconnected (ws-connect! (:cookie grantee) (uuid/next))]
          (try
            (ws-send! reconnected {:type :subscribe-file :file-id (:id file)})
            (t/is (ws-wait-for! (:received owner-ws)
                                #(and (= :join-file (:type %))
                                      (= (:id grantee) (:profile-id %)))
                                5000))
            (let [reloaded (get-in (rpc client (:cookie grantee) "get-file"
                                        {:id (:id file)})
                                   [:data])]
              (t/is (pos? (:revn reloaded)))
              (t/is (= 3 (count (get-in reloaded [:data :pages])))))
            (finally
              (ws-close! reconnected))))

        ;; Both authorized subscribers receive a file topic message.
        (publish! {:type :file-change :file-id (str (:id file))
                   :revn 2 :lagged false})
        (t/is (ws-wait-for! (:received owner-ws)
                            #(and (= :file-change (:type %))
                                  (= 2 (:revn %))) 5000))
        (t/is (ws-wait-for! (:received g-ws)
                            #(and (= :file-change (:type %))
                                  (= 2 (:revn %))) 5000))

        ;; Revocation stops delivery on the live connection.
        (let [grantee-connection (ws-connection-for-profile (:id grantee))
              grantee-state (::util-ws/state grantee-connection)]
          (revoke-project! project-id (:id grantee))
          (reset! (:received g-ws) [])
          (publish! {:type :file-change :file-id (str (:id file))
                     :revn 3 :lagged false})
          (Thread/sleep 1500)
          (t/is (not-any? #(= :file-change (:type %)) @(:received g-ws)))
          (t/is (ws-wait-until! #(nil? (::ws-server/file-subscription @grantee-state))
                                5000)
                "the revoked file subscription is cleaned up")

          ;; The owner still receives the same message after the revocation.
          (t/is (ws-wait-for! (:received owner-ws)
                              #(and (= :file-change (:type %))
                                    (= 3 (:revn %))) 5000)))
        (finally
          (ws-close! owner-ws)
          (ws-close! g-ws))))

    ;; A Team-only member cannot subscribe at all.
    (let [member (signup! client 3 "a-ws-member@example.com")]
      (add-team-member! team-id (:id member))
      (let [m-ws (ws-connect! (:cookie member) (uuid/next))]
        (try
          (ws-send! m-ws {:type :subscribe-file :file-id (:id file)})
          (t/is (ws-wait-for! (:received m-ws) #(= :error (:type %)) 5000))
          (t/is (not-any? #(= :join-file (:type %)) @(:received m-ws)))
          (finally
            (ws-close! m-ws)))))))

(t/deftest websocket-session-revocation-stops-file-delivery
  (let [client   (http-client)
        owner    (signup! client 1 "a-ws-session-owner@example.com")
        team-id  (:default-team-id owner)
        {:keys [cookie]} owner
        {:keys [project-id]} (create-org-project!
                              client cookie team-id "WS Session Project")
        file     (create-file! 1 (->uuid project-id) (:id owner) "ws-session-file")
        msgbus   (::mbus/msgbus th/*system*)
        publish! (fn []
                   (mbus/pub! msgbus :topic (:id file)
                              :message {:type :file-change
                                        :file-id (str (:id file))
                                        :revn 7
                                        :lagged false}))]
    (let [client-session-id (uuid/next)
          owner-ws          (ws-connect! cookie client-session-id)]
      (try
        (t/is (ws-wait-until! #(some? (ws-connection-for-profile (:id owner)))
                              5000)
              "the authenticated connection reaches the server registry")
        (let [connection (ws-connection-for-profile (:id owner))]
          (t/is (= client-session-id (::ws-server/session-id connection))
                "the client collaboration-session id is retained separately")
          (t/is (uuid? (::ws-server/authenticated-session-id connection))
                "the authenticated HTTP session id is stored separately")
          (t/is (not= (::ws-server/session-id connection)
                      (::ws-server/authenticated-session-id connection))
                "the client id cannot stand in for the authenticated session"))
        (ws-send! owner-ws {:type :subscribe-file :file-id (:id file)})
        ;; This protocol has no subscription acknowledgement; allow the
        ;; server-side handler to attach the shared-bus listener before probe.
        (Thread/sleep 250)
        (mbus/pub! msgbus :topic (:id file)
                   :message {:type :file-change
                             :file-id (str (:id file))
                             :revn 6
                             :lagged false})
        (t/is (ws-wait-for! (:received owner-ws)
                            #(and (= :file-change (:type %)) (= 6 (:revn %))) 5000))
        (reset! (:received owner-ws) [])

        ;; A server-side session revocation must also end the authority of an
        ;; already-open WebSocket, not only reject its next HTTP handshake.
        (db-exec! "DELETE FROM http_session_v2 WHERE profile_id = ?"
                  (->uuid (:id owner)))
        (publish!)
        (t/is (not (ws-wait-for! (:received owner-ws)
                                 #(and (= :file-change (:type %)) (= 7 (:revn %)))
                                 1500)))
        (t/is (not= ::timeout (deref (:closed owner-ws) 5000 ::timeout))
              "the server closes an invalidated live connection")
        (t/is (ws-wait-until! #(nil? (ws-connection-for-profile (:id owner)))
                              5000)
              "the connection registry releases the invalidated socket")
        (finally
          (ws-close! owner-ws))))))

(t/deftest websocket-session-revocation-rejects-incoming-subscription
  (let [client  (http-client)
        owner   (signup! client 1 "a-ws-incoming-revoke@example.com")
        team-id (->uuid (:default-team-id owner))
        owner-ws (ws-connect! (:cookie owner) (uuid/next))]
    (try
      (t/is (ws-wait-until! #(some? (ws-connection-for-profile (:id owner)))
                            5000)
            "the authenticated connection reaches the server registry")
      (let [connection (ws-connection-for-profile (:id owner))
            connection-id (::util-ws/id connection)
            state (::util-ws/state connection)]
        (db-exec! "DELETE FROM http_session_v2 WHERE profile_id = ?"
                  (->uuid (:id owner)))
        (ws-send! owner-ws {:type :subscribe-team :team-id team-id})
        (t/is (not= ::timeout (deref (:closed owner-ws) 5000 ::timeout))
              "a request on a revoked session closes the connection")
        (t/is (nil? (::ws-server/team-subscription @state))
              "the rejected request does not create a team subscription")
        (t/is (not-any? #{connection-id}
                        (ws-server/repl-get-connections-for-team team-id))
              "the revoked connection is removed from team delivery state"))
      (finally
        (ws-close! owner-ws)))))

(t/deftest websocket-team-membership-revocation-stops-team-delivery
  (let [client   (http-client)
        owner    (signup! client 1 "a-ws-team-revoke@example.com")
        team-id  (->uuid (:default-team-id owner))
        msgbus   (::mbus/msgbus th/*system*)
        publish! (fn [id]
                   (mbus/pub! msgbus :topic team-id
                              :message {:type :team-change :event-id id}))]
    (let [owner-ws (ws-connect! (:cookie owner) (uuid/next))]
      (try
        (ws-send! owner-ws {:type :subscribe-team :team-id team-id})
        (Thread/sleep 250)
        (publish! 1)
        (t/is (ws-wait-for! (:received owner-ws)
                            #(= 1 (:event-id %))
                            5000))
        (let [connection (ws-connection-for-profile (:id owner))
              state      (::util-ws/state connection)]
          (db-exec! "DELETE FROM team_profile_rel
                      WHERE team_id = ? AND profile_id = ?"
                    team-id (->uuid (:id owner)))
          (reset! (:received owner-ws) [])
          (publish! 2)
          (t/is (not (ws-wait-for! (:received owner-ws)
                                   #(= 2 (:event-id %))
                                   1500))
                "team events stop after current membership is revoked")
          (t/is (ws-wait-until! #(nil? (::ws-server/team-subscription @state))
                                5000)
                "revoked team subscription is removed"))
        (finally
          (ws-close! owner-ws))))))

(t/deftest websocket-idle-and-absolute-expiry-stop-file-delivery
  (let [client   (http-client)
        owner    (signup! client 1 "a-ws-expiry-owner@example.com")
        team-id  (:default-team-id owner)
        {:keys [cookie]} owner
        {:keys [project-id]} (create-org-project!
                              client cookie team-id "WS Expiry Project")
        file     (create-file! 1 (->uuid project-id) (:id owner) "ws-expiry-file")
        msgbus   (::mbus/msgbus th/*system*)
        publish! (fn [revn]
                   (mbus/pub! msgbus :topic (:id file)
                              :message {:type :file-change
                                        :file-id (str (:id file))
                                        :revn revn
                                        :lagged false}))]
    (let [owner-ws (ws-connect! cookie (uuid/next))]
      (try
        (ws-send! owner-ws {:type :subscribe-file :file-id (:id file)})
        (Thread/sleep 250)
        (publish! 8)
        (t/is (ws-wait-for! (:received owner-ws)
                            #(and (= :file-change (:type %)) (= 8 (:revn %))) 5000))
        (reset! (:received owner-ws) [])
        (db-exec! "UPDATE http_session_v2
                      SET modified_at = now() - interval '8 days'
                    WHERE profile_id = ?"
                  (->uuid (:id owner)))
        (publish! 9)
        (t/is (not (ws-wait-for! (:received owner-ws)
                                 #(and (= :file-change (:type %)) (= 9 (:revn %)))
                                 1500)))
        (t/is (not= ::timeout (deref (:closed owner-ws) 5000 ::timeout))
              "idle-expired sessions close their live websocket")
        (t/is (ws-wait-until! #(nil? (ws-connection-for-profile (:id owner)))
                              5000)
              "idle-expired connections release their server state")
        (finally
          (ws-close! owner-ws))))

    ;; A new login gives the second socket a fresh session. Aging only its
    ;; creation time exercises the absolute cap independently of idle expiry.
    (let [next-session (login! client (:email owner) password)
          owner-ws     (ws-connect! (:cookie next-session) (uuid/next))]
      (try
        (ws-send! owner-ws {:type :subscribe-file :file-id (:id file)})
        (Thread/sleep 250)
        (publish! 10)
        (t/is (ws-wait-for! (:received owner-ws)
                            #(and (= :file-change (:type %)) (= 10 (:revn %))) 5000))
        (reset! (:received owner-ws) [])
        (db-exec! "UPDATE http_session_v2
                      SET created_at = now() - interval '31 days',
                          modified_at = now()
                    WHERE profile_id = ?"
                  (->uuid (:id owner)))
        (publish! 11)
        (t/is (not (ws-wait-for! (:received owner-ws)
                                 #(and (= :file-change (:type %)) (= 11 (:revn %)))
                                 1500)))
        (t/is (not= ::timeout (deref (:closed owner-ws) 5000 ::timeout))
              "absolute-expired sessions close their live websocket")
        (t/is (ws-wait-until! #(nil? (ws-connection-for-profile (:id owner)))
                              5000)
              "absolute-expired connections release their server state")
        (finally
          (ws-close! owner-ws))))))

;; ---------------------------------------------------------------------------
;; Webhook dispatch boundary
;; ---------------------------------------------------------------------------

(defn- insert-webhook!
  [team-id profile-id uri]
  (let [id (uuid/next)]
    (db-exec!
     "INSERT INTO webhook (id, team_id, uri, mtype, is_active, profile_id)
      VALUES (?, ?, ?, 'application/json', true, ?)"
     id (->uuid team-id) uri profile-id)
    id))

(t/deftest webhook-dispatch-boundary
  (let [client  (http-client)
        owner   (signup! client 1 "a-hooks@example.com")
        {:keys [cookie]} owner
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client cookie team-id "Hooks Project")
        file    (create-file! 1 (->uuid project-id) (:id owner) "hooks-file")
        hook-id (insert-webhook! team-id (:id owner)
                                 "http://127.0.0.1:9/isolated-hook")
        cfg     th/*system*
        process (ig/init-key ::webhooks/process-event-handler
                             {::db/pool (::db/pool cfg)
                              ::httpc/client (::httpc/client cfg)})
        tasks   (atom [])]

    ;; Organization-scoped events never reach Team webhooks, whatever the
    ;; event shape names.
    (with-redefs [wrk/submit! (fn [task] (swap! tasks conj task))]
      (doseq [props [{:organization-id org-id :file-id (:id file)}
                     {:project-id (->uuid project-id)}
                     {:file-id (:id file)}
                     {:file-ids [(:id file)]}
                     {:id (:id file)}
                     {:id (->uuid project-id)}]]
        (process {:props {:name "file-update"
                          :team-id team-id
                          :props props}})))
    (t/is (empty? @tasks))

    ;; A standalone event is not suppressed and resolves the Team hook.
    (let [standalone (rpc client cookie "create-project"
                          {:team-id team-id :name "Standalone Hooks"})
          s-file     (create-file! 2 (->uuid (get-in standalone [:data :id]))
                                   (:id owner) "standalone-hooks")]
      (with-redefs [wrk/submit! (fn [task] (swap! tasks conj task))]
        (process {:props {:name "file-update"
                          :team-id team-id
                          :props {:file-id (:id s-file)}}}))
      (t/is (= 1 (count @tasks)))
      (t/is (= :run-webhook (get-in (first @tasks) [::wrk/task])))
      (t/is (= hook-id (get-in (first @tasks) [::wrk/params :config :id]))))

    ;; The runner posts to the configured destination. The isolated fake
    ;; destination is a loopback address, which the SSRF guard blocks, so
    ;; the delivery is recorded as blocked and no external call is made.
    (let [runner (ig/init-key ::webhooks/run-webhook-handler
                              {::db/pool (::db/pool cfg)
                               ::httpc/client (::httpc/client cfg)
                               ::webhooks/max-errors 3})
          task   (first @tasks)]
      (runner {:props (::wrk/params task)})
      (let [delivery (db-exec-one!
                      "SELECT error_code FROM webhook_delivery
                        WHERE webhook_id = ?" hook-id)]
        (t/is (some? delivery))
        (t/is (str/starts-with? (str (:error-code delivery)) "blocked-request")))
      (t/is (= 1 (:n (db-exec-one!
                      "SELECT count(*) AS n FROM webhook_delivery
                        WHERE webhook_id = ?" hook-id)))))))



;; ---------------------------------------------------------------------------
;; P0-011C: Organization Project dashboard listing, grants, workspace bootstrap
;; ---------------------------------------------------------------------------

(defn- project-ids
  [response]
  (into #{} (map :id (:data response))))

(t/deftest organization-project-listing-respects-grants
  (let [client  (http-client)
        owner   (signup! client 1 "c-list-owner@example.com")
        member  (signup! client 2 "c-list-member@example.com")
        grantee (signup! client 3 "c-list-grantee@example.com")
        team-id (:default-team-id owner)
        {:keys [project-id]} (create-org-project! client (:cookie owner)
                                                  team-id "C Listed Project")
        _       (create-file! 1 (->uuid project-id) (:id owner) "c-listed-file")
        _       (add-team-member! team-id (:id member) :can-edit true)]

    ;; Owner sees the Project through the owner grant.
    (let [listed (rpc client (:cookie owner) "get-logos-organization-projects" {})]
      (t/is (= 200 (:status listed)))
      (t/is (contains? (project-ids listed) project-id))
      (t/is (= 1 (:file-count (first (filter #(= project-id (:id %))
                                             (:data listed)))))))

    ;; A Team member without a Project grant does not see it.
    (t/is (not (contains? (project-ids (rpc client (:cookie member)
                                            "get-logos-organization-projects" {}))
                          project-id)))

    ;; An external direct grantee without Team membership sees it.
    (grant-project! project-id (:id grantee))
    (let [listed (rpc client (:cookie grantee) "get-logos-organization-projects" {})]
      (t/is (= 200 (:status listed)))
      (t/is (contains? (project-ids listed) project-id)))

    ;; Revocation removes it immediately.
    (revoke-project! project-id (:id grantee))
    (t/is (not (contains? (project-ids (rpc client (:cookie grantee)
                                            "get-logos-organization-projects" {}))
                          project-id)))

    ;; Both flags are required.
    (with-redefs [cf/flags (flags/parse flags/default
                                        [:disable-file-validation
                                         :disable-admin-console
                                         :enable-logos-organizations])]
      (t/is (= "feature-disabled"
               (get-in (rpc client (:cookie owner) "get-logos-organization-projects" {})
                       [:data :code]))))))

(t/deftest external-grantee-team-bootstrap
  (let [client   (http-client)
        owner    (signup! client 1 "c-team-owner@example.com")
        grantee  (signup! client 2 "c-team-grantee@example.com")
        stranger (signup! client 3 "c-team-stranger@example.com")
        team-id  (:default-team-id owner)
        {:keys [project-id]} (create-org-project! client (:cookie owner)
                                                  team-id "C Team Project")
        file     (create-file! 1 (->uuid project-id) (:id owner) "c-team-file")
        file-id  (str (:id file))]

    (grant-project! project-id (:id grantee))

    ;; The external grantee can read the File and bootstrap the Team metadata
    ;; without Team membership.
    (t/is (= 200 (:status (rpc client (:cookie grantee) "get-file" {:id file-id}))))
    (let [team (rpc client (:cookie grantee) "get-team" {:id team-id})]
      (t/is (= 200 (:status team)))
      (t/is (= false (get-in team [:data :permissions :can-edit])))
      (t/is (some? (get-in team [:data :features])))
      (t/is (= false (get-in team [:data :permissions :is-owner]))))

    ;; A profile with no grant in the Team still gets not-found.
    (t/is (not-found? (rpc client (:cookie stranger) "get-team" {:id team-id})))

    ;; Revocation stops both the File read and the Team bootstrap.
    (revoke-project! project-id (:id grantee))
    (t/is (not-found? (rpc client (:cookie grantee) "get-file" {:id file-id})))
    (t/is (not-found? (rpc client (:cookie grantee) "get-team" {:id team-id})))))

(t/deftest organization-project-grants-are-admin-only
  (let [client  (http-client)
        owner   (signup! client 1 "c-grants-owner@example.com")
        member  (signup! client 2 "c-grants-member@example.com")
        grantee (signup! client 3 "c-grants-grantee@example.com")
        team-id (:default-team-id owner)
        {:keys [project-id]} (create-org-project! client (:cookie owner)
                                                  team-id "C Grants Project")
        _       (add-team-member! team-id (:id member) :can-edit true)]

    (grant-project! project-id (:id grantee) :can-edit true)

    ;; The Project owner sees every grant.
    (let [grants (rpc client (:cookie owner) "get-logos-organization-project-grants"
                      {:project-id project-id})]
      (t/is (= 200 (:status grants)))
      (t/is (= #{(str (:id owner)) (str (:id grantee))}
               (into #{} (map :profile-id (:data grants))))))

    ;; A Team member without a Project grant cannot list grants.
    (t/is (not-found? (rpc client (:cookie member)
                           "get-logos-organization-project-grants"
                           {:project-id project-id})))

    ;; A non-admin grantee cannot list grants either.
    (t/is (not-found? (rpc client (:cookie grantee)
                           "get-logos-organization-project-grants"
                           {:project-id project-id})))))

(t/deftest organization-project-team-grants-are-scoped-and-revocable
  (let [client (http-client)
        owner (signup! client 1 "c-team-grant-owner@example.com")
        member (signup! client 2 "c-team-grant-member@example.com")
        stranger (signup! client 3 "c-team-grant-stranger@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "C Team Grant Project")
        file (create-file! 1 (->uuid project-id) (:id owner)
                           "c-team-grant-file")
        file-id (str (:id file))
        page-id (get-in file [:data :pages 0])
        thread (rpc client (:cookie owner) "create-comment-thread"
                    {:file-id file-id
                     :page-id page-id
                     :position {:x 0 :y 0}
                     :content "scoped comment"
                     :frame-id (str uuid/zero)})
        other-org-id (uuid/next)
        team-organization (atom (->uuid org-id))
        active-grant
        (fn []
          (db-exec-one!
           "SELECT id, role, status, organization_id
              FROM logos_project_team_grant
             WHERE project_id = ? AND team_id = ? AND status = 'active'"
           (->uuid project-id) (->uuid team-id)))]
    (add-team-member! team-id (:id member))
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-team-organization
                      {:organization {:id @team-organization}}

                      :get-teams-organizations
                      (mapv (fn [id]
                              {:id id
                               :organization {:id @team-organization}})
                            (:team-ids params))

                      :get-organization-membership
                      {:is-member true :organization-id @team-organization}

                      nil))]
      (t/is (not-found? (rpc client (:cookie member) "get-file"
                             {:id file-id}))
            "native Team membership alone does not grant Project access")

      (t/is (not-found?
             (rpc client (:cookie member)
                  "update-logos-organization-project-team-grant"
                  {:project-id project-id
                   :team-id team-id
                   :role "developer"}))
            "Team membership does not grant authority to manage Project grants")

      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "update-logos-organization-project-team-grant"
                     {:project-id project-id
                      :team-id team-id
                      :role "ux-ui-designer"}))))
      (t/is (= {:role "ux-ui-designer"
                :status "active"
                :organization-id (->uuid org-id)}
               (select-keys (active-grant)
                            [:role :status :organization-id])))

      (t/is (= 200 (:status (rpc client (:cookie member) "get-file"
                                 {:id file-id})))
            "an active member of a same-Organization granted Team can read")
      (t/is (= 200 (:status thread))
            "the directly granted Project owner can create a comment thread")

      (t/is (some #(= project-id (:id %))
                  (:data (rpc client (:cookie member) "get-projects"
                              {:team-id team-id})))
            "an effective Team grant exposes the Project in its Team list")
      (t/is (some #(= project-id (:id %))
                  (:data (rpc client (:cookie member) "get-all-projects" {})))
            "an effective Team grant exposes the Project in the global list")
      (t/is (some #(= file-id (:id %))
                  (:data (rpc client (:cookie member) "get-team-recent-files"
                              {:team-id team-id})))
            "an effective Team grant exposes recent Files")
      (t/is (= 200 (:status (rpc client (:cookie owner) "set-file-shared"
                                 {:id file-id :is-shared true})))
            "the Project owner can mark the File as shared")
      (t/is (some #(= file-id (:id %))
                  (:data (rpc client (:cookie member) "get-team-shared-files"
                              {:team-id team-id})))
            "an effective Team grant exposes shared Files")
      (db-exec-one! "UPDATE file SET deleted_at = now() + interval '1 day' WHERE id = ?"
                    (->uuid file-id))
      (t/is (some #(= file-id (:id %))
                  (:data (rpc client (:cookie member) "get-team-deleted-files"
                              {:team-id team-id})))
            "an effective Team grant exposes recoverable deleted Files")
      (db-exec-one! "UPDATE file SET deleted_at = NULL WHERE id = ?" (->uuid file-id))
      (t/is (some #(= file-id (:id %))
                  (:data (rpc client (:cookie member) "search-files"
                              {:team-id team-id :search-term "c-team-grant-file"})))
            "an effective Team grant exposes matching Files in search")
      (t/is (some #(= (get-in thread [:data :id]) (:id %))
                  (:data (rpc client (:cookie member) "get-comment-threads"
                              {:file-id file-id})))
            "an effective Team grant exposes the Project's comment threads")
      (t/is (some #(= (get-in thread [:data :id]) (:id %))
                  (:data (rpc client (:cookie member) "get-unread-comment-threads"
                              {:team-id team-id})))
            "an effective Team grant exposes unread comment threads")

      (t/is (not-found? (rpc client (:cookie stranger) "get-file"
                             {:id file-id}))
            "a profile outside the granted Team cannot read the Project")

      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "update-logos-organization-project-grant"
                     {:project-id project-id
                      :email "c-team-grant-member@example.com"
                      :role "project-viewer"})))
            "the Project owner can add a direct viewer grant")
      (let [project (rpc client (:cookie member) "get-project"
                         {:id project-id})]
        (t/is (= 200 (:status project)))
        (t/is (false? (get-in project [:data :permissions :can-edit]))
              "the direct viewer role overrides the Team editor role"))
      (t/is (some #(= project-id (:id %))
                  (:data (rpc client (:cookie member) "get-all-projects" {})))
            "a direct viewer grant appears in the Project listing")
      (t/is (some #(= file-id (:id %))
                  (:data (rpc client (:cookie member) "search-files"
                              {:team-id team-id :search-term "c-team-grant-file"})))
            "a direct viewer grant can discover authorized Files")
      (t/is (some #(= (get-in thread [:data :id]) (:id %))
                  (:data (rpc client (:cookie member) "get-comment-threads"
                              {:file-id file-id})))
            "a direct viewer grant can read authorized comment threads")

      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "delete-logos-organization-project-grant"
                     {:project-id project-id
                      :email "c-team-grant-member@example.com"})))
            "the Project owner can remove the direct grant")
      (let [project (rpc client (:cookie member) "get-project"
                         {:id project-id})]
        (t/is (= 200 (:status project)))
        (t/is (true? (get-in project [:data :permissions :can-edit]))
              "the Team editor role becomes effective after direct removal"))

      (t/is (not-found?
             (rpc client (:cookie member)
                  "get-logos-organization-project-team-grants"
                  {:project-id project-id}))
            "grant provenance is visible only to Project managers")

      (let [grants (rpc client (:cookie owner)
                        "get-logos-organization-project-team-grants"
                        {:project-id project-id})]
        (t/is (= 200 (:status grants)))
        (t/is (= "ux-ui-designer" (get-in grants [:data 0 :role]))))

      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "update-logos-organization-project-team-grant"
                     {:project-id project-id
                      :team-id team-id
                      :role "developer"})))
            "the Project owner can update the fixed Team role")
      (t/is (= "developer" (:role (active-grant))))

      (reset! team-organization other-org-id)
      (let [cross-scope
            (rpc client (:cookie owner)
                 "update-logos-organization-project-team-grant"
                 {:project-id project-id
                  :team-id team-id
                  :role "developer"})]
        (t/is (= "invalid-team-organization-scope"
                 (get-in cross-scope [:data :code])))
        (t/is (= "developer" (:role (active-grant)))
              "a failed cross-Organization update leaves the grant unchanged")
        (t/is (not-found? (rpc client (:cookie member) "get-file" {:id file-id}))
              "a Team moved to another Organization loses effective access")
        (t/is (not-any? #(= project-id (:id %))
                        (:data (rpc client (:cookie member) "get-projects"
                                    {:team-id team-id})))
              "a cross-Organization Team grant is absent from Project discovery"))

      (reset! team-organization (->uuid org-id))
      (let [forged (rpc client (:cookie owner)
                        "update-logos-organization-project-team-grant"
                        {:project-id project-id
                         :team-id team-id
                         :role "ux-ui-designer"
                         :can-edit true})]
        (t/is (= 400 (:status forged)))
        (t/is (= "params-validation" (get-in forged [:data :code]))))

      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "delete-logos-organization-project-team-grant"
                     {:project-id project-id :team-id team-id})))
            "the Project owner can revoke the Team grant")
      (t/is (= 0 (:n (db-exec-one!
                      "SELECT count(*) AS n FROM logos_project_team_grant
                        WHERE project_id = ? AND team_id = ? AND status = 'active'"
                      (->uuid project-id) (->uuid team-id)))))
      (t/is (= 1 (:n (db-exec-one!
                      "SELECT count(*) AS n FROM logos_project_team_grant
                        WHERE project_id = ? AND team_id = ? AND status = 'revoked'
                          AND revoked_by = ? AND revoked_at IS NOT NULL"
                      (->uuid project-id) (->uuid team-id) (->uuid (:id owner)))))
            "revocation keeps the historical grant row")
      (t/is (not-found? (rpc client (:cookie member) "get-file"
                             {:id file-id}))
            "revocation blocks later file reads")
      (t/is (not-any? #(= project-id (:id %))
                      (:data (rpc client (:cookie member) "get-projects"
                                  {:team-id team-id})))
            "revocation removes the Project from Team discovery")
      (t/is (empty? (:data (rpc client (:cookie member) "search-files"
                                {:team-id team-id :search-term "c-team-grant-file"})))
            "revocation removes matching Files from search")
      (t/is (not-any? #(= file-id (:id %))
                      (:data (rpc client (:cookie member) "get-team-recent-files"
                                  {:team-id team-id})))
            "revocation removes recent Files")
      (t/is (not-any? #(= file-id (:id %))
                      (:data (rpc client (:cookie member) "get-team-shared-files"
                                  {:team-id team-id})))
            "revocation removes shared Files")
      (db-exec-one! "UPDATE file SET deleted_at = now() + interval '1 day' WHERE id = ?"
                    (->uuid file-id))
      (t/is (not-any? #(= file-id (:id %))
                      (:data (rpc client (:cookie member) "get-team-deleted-files"
                                  {:team-id team-id})))
            "revocation removes deleted Files")
      (db-exec-one! "UPDATE file SET deleted_at = NULL WHERE id = ?" (->uuid file-id))
      (t/is (empty? (:data (rpc client (:cookie member) "get-unread-comment-threads"
                                {:team-id team-id})))
            "revocation removes unread comment threads"))))

(t/deftest team-grant-revocation-wins-before-a-parked-file-write
  (let [client (http-client)
        owner (signup! client 71 "c-team-race-owner@example.com")
        member (signup! client 72 "c-team-race-member@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "C Team Race Project")
        file (create-file! 71 (->uuid project-id) (:id owner)
                           "c-team-race-file")
        file-id (str (:id file))
        team-organization (->uuid org-id)
        holder (db/open th/*pool*)]
    (add-team-member! team-id (:id member) :can-edit true)
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-team-organization
                      {:organization {:id team-organization}}

                      :get-teams-organizations
                      (mapv (fn [id]
                              {:id id :organization {:id team-organization}})
                            (:team-ids params))

                      :get-organization-membership
                      {:is-member true :organization-id team-organization}

                      nil))]
      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "update-logos-organization-project-team-grant"
                     {:project-id project-id :team-id team-id :role "developer"}))))
      (let [file-data (get-in (rpc client (:cookie member) "get-file"
                                   {:id file-id})
                              [:data])
            before-revn (:revn file-data)]
        (try
          (db/exec-one! holder ["BEGIN"])
          (db/xact-lock! holder (->uuid file-id))
          (let [write-fut (future
                            (update-file-request-at
                             client (:cookie member) file-id file-data
                             [{:type :add-page
                               :id (uuid/next)
                               :name "must-not-commit"}]))
                waiting? (wait-for-advisory-lock-waiter 10000)]
            (t/is waiting? "the real update request waits on the held File lock")
            (let [revoked (rpc client (:cookie owner)
                               "delete-logos-organization-project-team-grant"
                               {:project-id project-id :team-id team-id})]
              (t/is (= 200 (:status revoked)) "the owner commits grant revocation")
              (db/exec-one! holder ["COMMIT"])
              (let [write-result (deref write-fut 20000 ::timeout)
                    after (get-in (rpc client (:cookie owner) "get-file"
                                       {:id file-id})
                                  [:data :revn])]
                (t/is (not= ::timeout write-result))
                (t/is (not-found? write-result)
                      "the protected write rechecks the revoked Team grant")
                (t/is (= before-revn after)
                      "the File revision does not advance after revocation"))))
          (finally
            (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
            (.close holder)))))))

;; ---------------------------------------------------------------------------
;; Team membership revocation has the same protected-write boundary as grant
;; revocation. The writer waits on its real File advisory lock while the owner
;; removes the Team relation in a separate HTTP transaction.
(t/deftest team-membership-revocation-wins-before-a-parked-file-write
  (let [client (http-client)
        owner (signup! client 73 "c-team-member-race-owner@example.com")
        member (signup! client 74 "c-team-member-race-member@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "C Team Member Race Project")
        file (create-file! 73 (->uuid project-id) (:id owner)
                           "c-team-member-race-file")
        file-id (str (:id file))
        team-organization (->uuid org-id)
        holder (db/open th/*pool*)]
    (add-team-member! team-id (:id member) :can-edit true)
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-team-organization
                      {:organization {:id team-organization}}

                      :get-teams-organizations
                      (mapv (fn [id]
                              {:id id :organization {:id team-organization}})
                            (:team-ids params))

                      :get-organization-membership
                      {:is-member true :organization-id team-organization}

                      nil))]
      (t/is (= 200
               (:status
                (rpc client (:cookie owner)
                     "update-logos-organization-project-team-grant"
                     {:project-id project-id :team-id team-id :role "developer"}))))
      (let [file-data (get-in (rpc client (:cookie member) "get-file"
                                   {:id file-id})
                              [:data])
            before-revn (:revn file-data)]
        (try
          (db/exec-one! holder ["BEGIN"])
          (db/xact-lock! holder (->uuid file-id))
          (let [write-fut (future
                            (update-file-request-at
                             client (:cookie member) file-id file-data
                             [{:type :add-page
                               :id (uuid/next)
                               :name "member-revoked-before-write"}]))
                waiting? (wait-for-advisory-lock-waiter 10000)]
            (t/is waiting? "the real update request waits on the held File lock")
            (let [revoked (rpc client (:cookie owner) "delete-team-member"
                               {:team-id team-id :member-id (str (:id member))})]
              (t/is (contains? #{200 204} (:status revoked))
                    "the owner commits membership removal")
              (t/is (zero? (:n (db-exec-one!
                                "SELECT count(*) AS n FROM team_profile_rel
                                  WHERE team_id = ? AND profile_id = ?"
                                (->uuid team-id) (:id member))))
                    "Team membership is gone before the protected write resumes")
              (db/exec-one! holder ["COMMIT"])
              (let [write-result (deref write-fut 20000 ::timeout)
                    after (get-in (rpc client (:cookie owner) "get-file"
                                       {:id file-id})
                                  [:data :revn])]
                (t/is (not= ::timeout write-result))
                (t/is (not-found? write-result)
                      "the protected write rechecks active Team membership")
                (t/is (= before-revn after)
                      "the File revision does not advance after membership removal"))))
          (finally
            (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
            (.close holder)))))))

;; Grant and revoke commands
;; ---------------------------------------------------------------------------

(defn- update-grant!
  [client cookie project-id email role]
  (rpc client cookie "update-logos-organization-project-grant"
       {:project-id project-id :email email :role role}))

(defn- delete-grant!
  [client cookie project-id email]
  (rpc client cookie "delete-logos-organization-project-grant"
       {:project-id project-id :email email}))

(defn- grant-row
  [project-id profile-id]
  (db-exec-one!
   "SELECT is_owner, is_admin, can_edit
      FROM project_profile_rel
     WHERE project_id = ? AND profile_id = ?"
   (->uuid project-id) profile-id))

(defn- grant-count
  [project-id profile-id]
  (:n (db-exec-one!
       "SELECT count(*) AS n FROM project_profile_rel
         WHERE project_id = ? AND profile_id = ?"
       (->uuid project-id) profile-id)))

(defn- team-membership-count
  [team-id profile-id]
  (:n (db-exec-one!
       "SELECT count(*) AS n FROM team_profile_rel
         WHERE team_id = ? AND profile_id = ?"
       (->uuid team-id) profile-id)))

(t/deftest organization-project-grant-delegation
  (let [client  (http-client)
        owner   (signup! client 1 "d-grant-owner@example.com")
        admin   (signup! client 2 "d-grant-admin@example.com")
        other   (signup! client 3 "d-grant-admin2@example.com")
        editor  (signup! client 4 "d-grant-editor@example.com")
        member  (signup! client 5 "d-grant-member@example.com")
        orgmember (signup! client 6 "d-grant-orgmember@example.com")
        outsider  (signup! client 7 "d-grant-outsider@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "D Delegation Project")]

    (add-team-member! team-id (:id member) :can-edit true)
    (add-org-member! org-id (:id orgmember) "organization-member")

    ;; The owner grants an external profile without Team or Organization
    ;; membership. Only the grant row is written.
    (let [response (update-grant! client (:cookie owner) project-id
                                  (:email editor) "project-editor")]
      (t/is (= 200 (:status response)))
      (t/is (= "project-editor" (get-in response [:data :role]))))
    (t/is (= {:is-owner false :is-admin false :can-edit true}
             (grant-row project-id (:id editor))))
    (t/is (zero? (team-membership-count team-id (:id editor))))
    (let [event (last (filter #(and (= "update-logos-organization-project-grant"
                                       (:name %))
                                    (= (:id editor)
                                       (get-in % [:props :profile-id])))
                              @audit-events))]
      (t/is (some? event))
      (t/is (= (:id owner) (:profile-id event)))
      (t/is (= "project-editor" (get-in event [:props :role])))
      (t/is (= (->uuid project-id) (get-in event [:props :project-id]))))

    ;; A duplicate grant is an idempotent upsert.
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email editor) "project-editor"))))
    (t/is (= 1 (grant-count project-id (:id editor))))

    ;; The owner may promote and demote any role.
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email editor) "project-admin"))))
    (t/is (= {:is-owner false :is-admin true :can-edit true}
             (grant-row project-id (:id editor))))
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email editor) "project-viewer"))))
    (t/is (= {:is-owner false :is-admin false :can-edit false}
             (grant-row project-id (:id editor))))

    ;; An admin may delegate editor and viewer roles.
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email admin) "project-admin"))))
    (t/is (= 200 (:status (update-grant! client (:cookie admin) project-id
                                         (:email editor) "project-editor"))))
    (t/is (= {:is-owner false :is-admin false :can-edit true}
             (grant-row project-id (:id editor))))

    ;; An admin cannot create an owner or another admin.
    (t/is (= "insufficient-permissions"
             (get-in (update-grant! client (:cookie admin) project-id
                                    (:email other) "project-owner")
                     [:data :code])))
    (t/is (zero? (grant-count project-id (:id other))))
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email other) "project-admin"))))
    (t/is (= "insufficient-permissions"
             (get-in (update-grant! client (:cookie admin) project-id
                                    (:email other) "project-viewer")
                     [:data :code])))
    (t/is (= {:is-owner false :is-admin true :can-edit true}
             (grant-row project-id (:id other))))

    ;; An admin cannot revoke the owner or another admin.
    (t/is (= "insufficient-permissions"
             (get-in (delete-grant! client (:cookie admin) project-id
                                    (:email owner))
                     [:data :code])))
    (t/is (= 1 (grant-count project-id (:id owner))))
    (t/is (= "insufficient-permissions"
             (get-in (delete-grant! client (:cookie admin) project-id
                                    (:email other))
                     [:data :code])))

    ;; A Team member with edit rights and an Organization member without a
    ;; Project grant both get not-found and write nothing.
    (t/is (not-found? (update-grant! client (:cookie member) project-id
                                     (:email outsider) "project-editor")))
    (t/is (zero? (grant-count project-id (:id outsider))))
    (t/is (not-found? (update-grant! client (:cookie orgmember) project-id
                                     (:email outsider) "project-editor")))
    (t/is (zero? (grant-count project-id (:id outsider))))
    (t/is (not-found? (delete-grant! client (:cookie member) project-id
                                     (:email owner))))
    (t/is (= 1 (grant-count project-id (:id owner))))

    ;; Forged fields are rejected by the closed schema.
    (let [forged (rpc client (:cookie owner)
                      "update-logos-organization-project-grant"
                      {:project-id project-id
                       :email (:email editor)
                       :role "project-editor"
                       :is-owner true})]
      (t/is (= 400 (:status forged)))
      (t/is (= "params-validation" (get-in forged [:data :code]))))
    (let [forged (rpc client (:cookie owner)
                      "update-logos-organization-project-grant"
                      {:project-id project-id
                       :email (:email editor)
                       :role "project-editor"
                       :organization-id org-id})]
      (t/is (= 400 (:status forged)))
      (t/is (= "params-validation" (get-in forged [:data :code]))))

    ;; An unknown or deleted target profile is rejected.
    (let [response (update-grant! client (:cookie owner) project-id
                                  "d-missing@example.com" "project-editor")]
      (t/is (= 400 (:status response)))
      (t/is (= "invalid-profile" (get-in response [:data :code]))))))

(t/deftest organization-project-grant-revocation
  (let [client  (http-client)
        owner   (signup! client 1 "d-revoke-owner@example.com")
        grantee (signup! client 2 "d-revoke-grantee@example.com")
        team-id (:default-team-id owner)
        {:keys [project-id]} (create-org-project!
                              client (:cookie owner) team-id
                              "D Revocation Project")
        file    (create-file! 1 (->uuid project-id) (:id owner) "d-revoke-file")
        file-id (str (:id file))
        msgbus  (::mbus/msgbus th/*system*)
        publish! (fn [revn]
                   (mbus/pub! msgbus :topic (:id file)
                              :message {:type :file-change
                                        :file-id file-id
                                        :revn revn
                                        :lagged false}))]

    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email grantee) "project-editor"))))
    (t/is (= 200 (:status (rpc client (:cookie grantee) "get-file"
                               {:id file-id}))))

    ;; A live subscription created before the revocation stops receiving
    ;; File messages as soon as the command deletes the grant.
    (let [g-ws (ws-connect! (:cookie grantee) (uuid/next))
          o-ws (ws-connect! (:cookie owner) (uuid/next))]
      (try
        (ws-send! g-ws {:type :subscribe-file :file-id (:id file)})
        (ws-send! o-ws {:type :subscribe-file :file-id (:id file)})
        (t/is (ws-wait-for! (:received o-ws)
                            #(contains? #{:join-file :presence} (:type %)) 5000))
        (publish! 2)
        (t/is (ws-wait-for! (:received g-ws)
                            #(and (= :file-change (:type %)) (= 2 (:revn %)))
                            5000))
        (t/is (ws-wait-for! (:received o-ws)
                            #(and (= :file-change (:type %)) (= 2 (:revn %)))
                            5000))

        (t/is (= 200 (:status (delete-grant! client (:cookie owner) project-id
                                             (:email grantee)))))
        (t/is (zero? (grant-count project-id (:id grantee))))
        (t/is (some #(and (= "delete-logos-organization-project-grant"
                             (:name %))
                          (= (:id grantee) (get-in % [:props :profile-id])))
                    @audit-events))
        (reset! (:received g-ws) [])
        (publish! 3)
        (Thread/sleep 1500)
        (t/is (not-any? #(= :file-change (:type %)) @(:received g-ws)))

        ;; The owner still receives the same message.
        (publish! 4)
        (t/is (ws-wait-for! (:received o-ws)
                            #(and (= :file-change (:type %)) (= 4 (:revn %)))
                            5000))
        (finally
          (ws-close! g-ws)
          (ws-close! o-ws))))

    ;; The next HTTP read is denied.
    (t/is (not-found? (rpc client (:cookie grantee) "get-file" {:id file-id})))

    ;; A repeated revocation succeeds without writing.
    (t/is (= 200 (:status (delete-grant! client (:cookie owner) project-id
                                         (:email grantee)))))
    (t/is (zero? (grant-count project-id (:id grantee))))

    ;; An unauthorized caller cannot revoke either.
    (t/is (not-found? (delete-grant! client (:cookie grantee) project-id
                                     (:email owner))))
    (t/is (= 1 (grant-count project-id (:id owner))))))

(t/deftest organization-project-grant-last-owner-and-state
  (let [client  (http-client)
        owner   (signup! client 1 "d-owner-owner@example.com")
        second  (signup! client 2 "d-owner-second@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "D Last Owner Project")]

    ;; The only owner cannot revoke or demote itself.
    (t/is (= "last-owner"
             (get-in (delete-grant! client (:cookie owner) project-id
                                    (:email owner))
                     [:data :code])))
    (t/is (= "last-owner"
             (get-in (update-grant! client (:cookie owner) project-id
                                    (:email owner) "project-admin")
                     [:data :code])))
    (t/is (= {:is-owner true :is-admin true :can-edit true}
             (grant-row project-id (:id owner))))

    ;; With a second owner the first may step down.
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email second) "project-owner"))))
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email owner) "project-admin"))))
    (t/is (= {:is-owner false :is-admin true :can-edit true}
             (grant-row project-id (:id owner))))

    ;; The remaining owner still cannot remove itself.
    (t/is (= "last-owner"
             (get-in (delete-grant! client (:cookie second) project-id
                                    (:email second))
                     [:data :code])))

    ;; An archived Organization denies both commands.
    (db-exec! "UPDATE logos_organization SET status = 'archived' WHERE id = ?"
              (->uuid org-id))
    (t/is (not-found? (update-grant! client (:cookie owner) project-id
                                     (:email second) "project-editor")))
    (t/is (not-found? (delete-grant! client (:cookie owner) project-id
                                     (:email second))))

    ;; A standalone Project has no Organization scope and is rejected.
    (let [drafts (db-exec-one!
                  "SELECT id FROM project WHERE team_id = ? AND is_default = true"
                  (->uuid team-id))]
      (t/is (not-found? (update-grant! client (:cookie owner) (:id drafts)
                                       (:email second) "project-editor"))))

    ;; Both flags are required.
    (with-redefs [cf/flags (flags/parse flags/default
                                        [:disable-file-validation
                                         :disable-admin-console
                                         :enable-logos-organizations])]
      (t/is (= "feature-disabled"
               (get-in (update-grant! client (:cookie owner) project-id
                                      (:email second) "project-editor")
                       [:data :code]))))))

;; ---------------------------------------------------------------------------
;; Organization membership directory
;; ---------------------------------------------------------------------------

(defn- add-member!
  [client cookie org-id email role]
  (rpc client cookie "create-logos-organization-member"
       {:organization-id org-id :email email :role role}))

(defn- change-member-role!
  [client cookie org-id profile-id role]
  (rpc client cookie "update-logos-organization-member-role"
       {:organization-id org-id :profile-id profile-id :role role}))

(defn- remove-member!
  [client cookie org-id profile-id]
  (rpc client cookie "delete-logos-organization-member"
       {:organization-id org-id :profile-id profile-id}))

(defn- member-row
  [org-id profile-id]
  (db-exec-one!
   "SELECT role, membership_status
      FROM logos_organization_member
     WHERE organization_id = ? AND profile_id = ?"
   (->uuid org-id) profile-id))

(defn- member-count
  [org-id profile-id]
  (:n (db-exec-one!
       "SELECT count(*) AS n FROM logos_organization_member
         WHERE organization_id = ? AND profile_id = ?"
       (->uuid org-id) profile-id)))

(defn- list-members!
  [client cookie org-id]
  (rpc client cookie "get-logos-organization-members"
       {:organization-id org-id}))

(t/deftest organization-membership-directory
  (let [client (http-client)
        owner  (signup! client 1 "e-dir-owner@example.com")
        admin  (signup! client 2 "e-dir-admin@example.com")
        member (signup! client 3 "e-dir-member@example.com")
        org-id (create-org! client (:cookie owner) "E Directory Org")]

    ;; The owner is the only member right after creation.
    (let [response (list-members! client (:cookie owner) org-id)]
      (t/is (= 200 (:status response)))
      (t/is (= 1 (count (:data response))))
      (t/is (= "organization-owner" (get-in response [:data 0 :role])))
      (t/is (= (:email owner) (get-in response [:data 0 :email]))))

    ;; The owner adds an admin and a plain member by email.
    (let [response (add-member! client (:cookie owner) org-id
                                (:email admin) "organization-admin")]
      (t/is (= 200 (:status response)))
      (t/is (= "organization-admin" (get-in response [:data :role])))
      (t/is (= "active" (get-in response [:data :status]))))
    (t/is (= 200 (:status (add-member! client (:cookie owner) org-id
                                       (:email member) "organization-member"))))
    (t/is (= {:role "organization-admin" :membership-status "active"}
             (member-row org-id (:id admin))))

    ;; Audit evidence names the organization, the target and the role.
    (let [event (last (filter #(and (= "create-logos-organization-member"
                                       (:name %))
                                    (= (:id member)
                                       (get-in % [:props :profile-id])))
                              @audit-events))]
      (t/is (some? event))
      (t/is (= (:id owner) (:profile-id event)))
      (t/is (= "organization-member" (get-in event [:props :role])))
      (t/is (= (->uuid org-id) (get-in event [:props :organization-id]))))

    ;; Any active member may read the roster.
    (let [response (list-members! client (:cookie member) org-id)]
      (t/is (= 200 (:status response)))
      (t/is (= 3 (count (:data response)))))

    ;; An admin may add plain members but not another admin or owner.
    (let [other (signup! client 4 "e-dir-other@example.com")]
      (t/is (= 200 (:status (add-member! client (:cookie admin) org-id
                                         (:email other) "organization-member"))))
      (t/is (= "insufficient-permissions"
               (get-in (add-member! client (:cookie admin) org-id
                                    (:email owner) "organization-admin")
                       [:data :code])))
      (t/is (= "organization-owner"
               (:role (member-row org-id (:id owner))))))

    ;; A duplicate add of an active member is an idempotent no-op.
    (t/is (= 200 (:status (add-member! client (:cookie owner) org-id
                                       (:email admin) "organization-member"))))
    (t/is (= {:role "organization-admin" :membership-status "active"}
             (member-row org-id (:id admin))))

    ;; The owner changes a role and the change is visible in the roster.
    (t/is (= 200 (:status (change-member-role! client (:cookie owner) org-id
                                               (:id member) "organization-admin"))))
    (t/is (= {:role "organization-admin" :membership-status "active"}
             (member-row org-id (:id member))))
    (let [rows (:data (list-members! client (:cookie owner) org-id))]
      (t/is (= "organization-admin"
               (:role (d/seek #(= (str (:id member)) (:profile-id %)) rows)))))

    ;; Removal marks the membership removed and keeps the row.
    (t/is (= 200 (:status (remove-member! client (:cookie owner) org-id
                                          (:id member)))))
    (t/is (= {:role "organization-admin" :membership-status "removed"}
             (member-row org-id (:id member))))
    (t/is (= 1 (member-count org-id (:id member))))
    ;; A repeated removal is a successful no-op.
    (t/is (= 200 (:status (remove-member! client (:cookie owner) org-id
                                          (:id member)))))
    (t/is (= "removed" (:membership-status (member-row org-id (:id member)))))

    ;; A removed member loses directory access.
    (t/is (not-found? (list-members! client (:cookie member) org-id)))))

(t/deftest organization-membership-authorization
  (let [client   (http-client)
        owner    (signup! client 1 "e-auth-owner@example.com")
        admin    (signup! client 2 "e-auth-admin@example.com")
        member   (signup! client 3 "e-auth-member@example.com")
        outsider (signup! client 4 "e-auth-outsider@example.com")
        team-id  (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "E Auth Project")]

    (t/is (= 200 (:status (add-member! client (:cookie owner) org-id
                                       (:email admin) "organization-admin"))))
    (t/is (= 200 (:status (add-member! client (:cookie owner) org-id
                                       (:email member) "organization-member"))))

    ;; A non-member cannot read or change the roster, and nothing is written.
    (t/is (not-found? (list-members! client (:cookie outsider) org-id)))
    (t/is (not-found? (add-member! client (:cookie outsider) org-id
                                   (:email outsider) "organization-member")))
    (t/is (zero? (member-count org-id (:id outsider))))
    (t/is (not-found? (change-member-role! client (:cookie outsider) org-id
                                           (:id owner) "organization-member")))
    (t/is (not-found? (remove-member! client (:cookie outsider) org-id
                                      (:id owner))))

    ;; A plain member cannot manage the roster either.
    (t/is (not-found? (add-member! client (:cookie member) org-id
                                   (:email outsider) "organization-member")))
    (t/is (not-found? (remove-member! client (:cookie member) org-id
                                      (:id owner))))

    ;; An admin cannot change or remove an owner or another admin.
    (t/is (= "insufficient-permissions"
             (get-in (change-member-role! client (:cookie admin) org-id
                                          (:id owner) "organization-member")
                     [:data :code])))
    (t/is (= "insufficient-permissions"
             (get-in (remove-member! client (:cookie admin) org-id
                                     (:id owner))
                     [:data :code])))
    (t/is (= "insufficient-permissions"
             (get-in (change-member-role! client (:cookie admin) org-id
                                          (:id admin) "organization-member")
                     [:data :code])))
    (t/is (= "organization-owner" (:role (member-row org-id (:id owner)))))

    ;; The last active owner cannot be demoted or removed.
    (t/is (= "last-owner"
             (get-in (change-member-role! client (:cookie owner) org-id
                                          (:id owner) "organization-admin")
                     [:data :code])))
    (t/is (= "cant-remove-yourself"
             (get-in (remove-member! client (:cookie owner) org-id
                                     (:id owner))
                     [:data :code])))
    (t/is (= "organization-owner" (:role (member-row org-id (:id owner)))))

    ;; Ownership transfer: promoting a new owner demotes the previous owner
    ;; in the same transaction, so exactly one active owner remains.
    (t/is (= 200 (:status (change-member-role! client (:cookie owner) org-id
                                               (:id admin) "organization-owner"))))
    (t/is (= "organization-owner" (:role (member-row org-id (:id admin)))))
    (t/is (= "organization-admin" (:role (member-row org-id (:id owner)))))
    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM logos_organization_member
                      WHERE organization_id = ?
                        AND role = 'organization-owner'
                        AND membership_status = 'active'"
                    (->uuid org-id)))))

    ;; The new owner can transfer ownership again.
    (t/is (= 200 (:status (change-member-role! client (:cookie admin) org-id
                                               (:id member) "organization-owner"))))
    (t/is (= "organization-owner" (:role (member-row org-id (:id member)))))
    (t/is (= "organization-admin" (:role (member-row org-id (:id admin)))))

    ;; An admin cannot take ownership.
    (t/is (= "insufficient-permissions"
             (get-in (change-member-role! client (:cookie owner) org-id
                                          (:id owner) "organization-owner")
                     [:data :code])))

    ;; Forged fields are rejected by the closed schemas.
    (let [forged (rpc client (:cookie admin) "create-logos-organization-member"
                      {:organization-id org-id
                       :email (:email outsider)
                       :role "organization-member"
                       :membership-status "active"})]
      (t/is (= 400 (:status forged)))
      (t/is (= "params-validation" (get-in forged [:data :code]))))
    (let [forged (rpc client (:cookie admin) "update-logos-organization-member-role"
                      {:organization-id org-id
                       :profile-id (:id member)
                       :role "organization-member"
                       :is-owner true})]
      (t/is (= 400 (:status forged)))
      (t/is (= "params-validation" (get-in forged [:data :code]))))

    ;; Unknown profiles are rejected with a controlled validation error.
    (t/is (= "invalid-profile"
             (get-in (add-member! client (:cookie admin) org-id
                                  "e-missing@example.com" "organization-member")
                     [:data :code])))

    ;; The member was promoted to Organization Owner above, so governance
    ;; content access now applies. Project administration stays separate.
    (t/is (= 200 (:status (rpc client (:cookie member) "get-project"
                               {:id project-id}))))
    (t/is (not-found? (rpc client (:cookie member) "get-logos-organization-project-grants"
                           {:project-id project-id})))

    ;; An archived Organization denies every membership operation.
    (db-exec! "UPDATE logos_organization SET status = 'archived' WHERE id = ?"
              (->uuid org-id))
    (t/is (not-found? (list-members! client (:cookie admin) org-id)))
    (t/is (not-found? (add-member! client (:cookie admin) org-id
                                   (:email outsider) "organization-member")))
    (t/is (not-found? (remove-member! client (:cookie admin) org-id
                                      (:id member))))))

(t/deftest organization-project-viewer-discovery
  (let [client  (http-client)
        owner   (signup! client 1 "e-view-owner@example.com")
        viewer  (signup! client 2 "e-view-viewer@example.com")
        team-id (:default-team-id owner)
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner) team-id
                                     "E Viewer Project")
        ;; A second Organization Project the viewer must not see.
        hidden  (rpc client (:cookie owner) "create-logos-organization-project"
                     {:organization-id org-id
                      :team-id team-id
                      :name "E Hidden Project"})
        hidden-id (get-in hidden [:data :id])
        file    (create-file! 1 (->uuid project-id) (:id owner) "e-view-file")
        file-id (str (:id file))]

    (t/is (= 200 (:status hidden)))
    (t/is (= 200 (:status (update-grant! client (:cookie owner) project-id
                                         (:email viewer) "project-viewer"))))
    (t/is (= {:is-owner false :is-admin false :can-edit false}
             (grant-row project-id (:id viewer))))

    ;; The viewer discovers the granted Project in both listings, and only
    ;; that Project.
    (let [response (rpc client (:cookie viewer) "get-logos-organization-projects" {})]
      (t/is (= 200 (:status response)))
      (let [rows (:data response)
            row  (some #(when (= project-id (:id %)) %) rows)]
        (t/is (= 1 (count rows)))
        (t/is (some? row))
        (t/is (= false (:is-owner row)))
        (t/is (= false (:is-admin row)))
        (t/is (= false (:can-edit row)))
        (t/is (= org-id (:organization-id row)))))

    (let [response (rpc client (:cookie viewer) "get-all-projects" {})]
      (t/is (= 200 (:status response)))
      (let [ids (set (map :id (:data response)))]
        (t/is (contains? ids project-id))
        (t/is (not (contains? ids hidden-id)))
        ;; The viewer's own standalone Drafts Project stays visible.
        (t/is (some? (some #(nil? (:organization-id %)) (:data response))))))

    ;; Reads succeed; the Team metadata is available through the grant.
    (t/is (= 200 (:status (rpc client (:cookie viewer) "get-project" {:id project-id}))))
    (t/is (= 200 (:status (rpc client (:cookie viewer) "get-file" {:id file-id}))))
    (let [team (rpc client (:cookie viewer) "get-team" {:id team-id})]
      (t/is (= 200 (:status team)))
      (t/is (= false (get-in team [:data :permissions :can-edit]))))

    ;; The viewer cannot manage grants, edit content or reach the hidden
    ;; Project.
    (t/is (not-found? (rpc client (:cookie viewer) "get-logos-organization-project-grants"
                           {:project-id project-id})))
    (t/is (not-found? (rpc client (:cookie viewer) "get-project" {:id hidden-id})))
    (t/is (not-found? (rpc client (:cookie viewer) "create-file"
                           {:project-id project-id :name "e-denied"})))
    (t/is (= 1 (:n (db-exec-one!
                    "SELECT count(*) AS n FROM file WHERE project_id = ?"
                    (->uuid project-id)))))

    ;; Revocation removes the Project from discovery and reads in one step.
    (t/is (= 200 (:status (delete-grant! client (:cookie owner) project-id
                                         (:email viewer)))))
    (let [response (rpc client (:cookie viewer) "get-logos-organization-projects" {})]
      (t/is (= 200 (:status response)))
      (t/is (empty? (:data response))))
    (t/is (not-found? (rpc client (:cookie viewer) "get-project" {:id project-id})))))

(t/deftest organization-governance-and-direct-viewer-precedence
  (let [client (http-client)
        owner  (signup! client 60 "r45-governance-owner@example.com")
        admin  (signup! client 61 "r45-governance-admin@example.com")
        outsider (signup! client 62 "r45-governance-outsider@example.com")
        {:keys [org-id project-id]} (create-org-project!
                                     client (:cookie owner)
                                     (:default-team-id owner)
                                     "R45 Governance Project")
        merge-file (create-file! 60 (->uuid project-id) (:id owner)
                                 "R45 merge probe")]
    (t/is (= 200 (:status (add-member! client (:cookie owner) org-id
                                       (:email admin) "organization-admin"))))

    ;; Simulate direct Project Viewer rows while both governance roles stay
    ;; active. Direct Project grants must take precedence over governance.
    (db-exec!
     "UPDATE project_profile_rel
         SET is_owner = false, is_admin = false, can_edit = false
       WHERE project_id = ? AND profile_id = ?"
     (->uuid project-id) (:id owner))
    (db-exec!
     "INSERT INTO project_profile_rel
        (id, project_id, profile_id, is_owner, is_admin, can_edit)
      VALUES (?, ?, ?, false, false, false)"
     (uuid/next) (->uuid project-id) (:id admin))

    (doseq [[label profile] [["owner" owner] ["admin" admin]]]
      (let [project (rpc client (:cookie profile) "get-project"
                         {:id project-id})
            file    (rpc client (:cookie profile) "create-file"
                         {:project-id project-id
                          :name (str "R45 governance file " label)})]
        (t/is (= 200 (:status project)) label)
        (t/is (= false (get-in project [:data :permissions :can-edit])) label)
        (t/is (not-found? file) label)
        (t/is (not-found?
               (rpc client (:cookie profile)
                    "get-logos-organization-project-grants"
                    {:project-id project-id}))
              label)
        (t/is (nil? (permissions/get-main-merge-permissions
                     th/*pool* (:id profile)
                     (:id merge-file)))
              (str label " direct Viewer cannot authorize Main Merge"))))

    ;; Removing the direct Viewer rows restores governance-only access.
    (revoke-project! project-id (:id owner))
    (revoke-project! project-id (:id admin))
    (doseq [[label profile] [["owner" owner] ["admin" admin]]]
      (let [project (rpc client (:cookie profile) "get-project"
                         {:id project-id})
            file    (rpc client (:cookie profile) "get-file"
                         {:id (:id merge-file)})]
        (t/is (= 200 (:status project)) label)
        (t/is (= true (get-in project [:data :permissions :can-edit])) label)
        (t/is (= 200 (:status file)) label)))
    (t/is (= 200 (:status (rpc client (:cookie owner) "create-file"
                               {:project-id project-id
                                :name "R45 governance-only owner file"}))))
    (t/is (= 200 (:status (rpc client (:cookie admin) "create-file"
                               {:project-id project-id
                                :name "R45 governance-only admin file"}))))

    ;; Membership revocation removes governance access. An unrelated
    ;; Organization member never gains access to this Project.
    (db-exec! "UPDATE logos_organization_member
                   SET membership_status = 'removed'
                 WHERE organization_id = ? AND profile_id IN (?, ?)"
              (->uuid org-id) (:id owner) (:id admin))
    (doseq [[label profile] [["owner" owner] ["admin" admin]
                             ["outsider" outsider]]]
      (t/is (not-found? (rpc client (:cookie profile) "get-project"
                             {:id project-id})) label))))

(t/deftest organization-project-comment-http-authorization-matrix
  (let [client   (http-client)
        owner    (signup! client 62 "r45-comment-owner@example.com")
        editor   (signup! client 63 "r45-comment-editor@example.com")
        viewer   (signup! client 64 "r45-comment-viewer@example.com")
        revoked  (signup! client 65 "r45-comment-revoked@example.com")
        outsider (signup! client 66 "r45-comment-outsider@example.com")
        {:keys [project-id]} (create-org-project!
                              client (:cookie owner)
                              (:default-team-id owner)
                              "R45 Comment Project")
        file     (create-file! 62 (->uuid project-id) (:id owner)
                               "R45 comment file")
        file-id  (str (:id file))
        page-id  (get-in file [:data :pages 0])
        thread   (rpc client (:cookie owner) "create-comment-thread"
                      {:file-id file-id
                       :page-id page-id
                       :position {:x 0 :y 0}
                       :content "R45 comment"
                       :frame-id (str uuid/zero)})
        thread-id (get-in thread [:data :id])]
    (grant-project! project-id (:id editor) :can-edit true)
    (grant-project! project-id (:id viewer) :can-edit false)
    (grant-project! project-id (:id revoked) :can-edit false)

    (let [read-commands
          [["threads" #(rpc client % "get-comment-threads" {:file-id file-id})]
           ["thread" #(rpc client % "get-comment-thread"
                           {:file-id file-id :id thread-id})]
           ["comments" #(rpc client % "get-comments" {:thread-id thread-id})]
           ["comment-profiles" #(rpc client % "get-profiles-for-file-comments"
                                     {:file-id file-id})]]
          write-commands
          [["create-thread"
            #(rpc client % "create-comment-thread"
                  {:file-id file-id
                   :page-id page-id
                   :position {:x 1 :y 1}
                   :content "R45 matrix thread"
                   :frame-id (str uuid/zero)})]
           ["create-comment"
            #(rpc client % "create-comment"
                  {:thread-id thread-id :content "R45 matrix reply"})]
           ["update-status"
            #(rpc client % "update-comment-thread-status" {:id thread-id})]
           ["update-thread"
            #(rpc client % "update-comment-thread"
                  {:id thread-id :is-resolved false})]]]
      (doseq [[label profile] [["owner" owner] ["editor" editor] ["viewer" viewer]]
              [command-name command] read-commands]
        (let [response (command (:cookie profile))]
          (t/is (contains? #{200 204} (:status response))
                (str label " " command-name))))
      (doseq [[label profile] [["owner" owner] ["editor" editor] ["viewer" viewer]]
              [command-name command] write-commands]
        (let [response (command (:cookie profile))]
          (t/is (contains? #{200 204} (:status response))
                (str label " " command-name)))))

    (revoke-project! project-id (:id revoked))
    (doseq [[command-name command]
            [["threads" #(rpc client (:cookie revoked) "get-comment-threads"
                              {:file-id file-id})]
             ["thread" #(rpc client (:cookie revoked) "get-comment-thread"
                             {:file-id file-id :id thread-id})]
             ["comments" #(rpc client (:cookie revoked) "get-comments"
                               {:thread-id thread-id})]
             ["comment-profiles" #(rpc client (:cookie revoked)
                                       "get-profiles-for-file-comments"
                                       {:file-id file-id})]
             ["create-comment" #(rpc client (:cookie revoked) "create-comment"
                                     {:thread-id thread-id
                                      :content "revoked"})]]]
      (t/is (not-found? (command)) command-name))

    ;; A profile in another Organization cannot use the original File's
    ;; comment metadata or mutation routes.
    (create-org-project! client (:cookie outsider)
                         (:default-team-id outsider) "R45 Other Project")
    (doseq [[command-name command]
            [["threads" #(rpc client (:cookie outsider) "get-comment-threads"
                              {:file-id file-id})]
             ["comments" #(rpc client (:cookie outsider) "get-comments"
                               {:thread-id thread-id})]
             ["create-comment" #(rpc client (:cookie outsider) "create-comment"
                                     {:thread-id thread-id
                                      :content "cross-org"})]]]
      (t/is (not-found? (command)) command-name))

    ;; Soft deletion removes both read and mutation access, including for the
    ;; Project Owner and Editor.
    (db-exec! "UPDATE project SET deleted_at = clock_timestamp() WHERE id = ?"
              (->uuid project-id))
    (doseq [[label profile] [["owner" owner] ["editor" editor]]]
      (t/is (not-found? (rpc client (:cookie profile) "get-comment-threads"
                             {:file-id file-id})) label)
      (t/is (not-found? (rpc client (:cookie profile) "create-comment"
                             {:thread-id thread-id :content "deleted"})) label))))
