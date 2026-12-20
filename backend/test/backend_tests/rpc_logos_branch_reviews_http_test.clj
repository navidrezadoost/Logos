;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-branch-reviews-http-test
  "P0-013B real HTTP/RPC acceptance for Branch Review & Approval.

  The server is the actual Undertow stack with the normal session, RPC and
  permission middleware; only the database, Redis logical index and bound
  port are isolated. Users authenticate through the normal password flow and
  carry signed session cookies."
  (:require
   [app.auth :as auth]
   [app.common.flags :as flags]
   [app.common.json :as json]
   [app.common.transit :as tr]
   [app.common.uri :as u]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.logical-deletion]
   [app.http :as-alias http]
   [app.main :as main]
   [app.migrations]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.logos-branch-reviews]
   [app.rpc.commands.logos-branches]
   [app.rpc.commands.logos-organizations]
   [app.rpc.commands.projects]
   [app.rpc.commands.teams]
   [backend-tests.helpers :as th]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :as t]
   [datoteka.fs :as fs]
   [integrant.core :as ig]
   [java-http-clj.core :as jhttp])
  (:import
   java.io.StringWriter
   java.net.URI
   java.sql.DriverManager))

;; ---------------------------------------------------------------------------
;; Isolated runtime
;; ---------------------------------------------------------------------------

(def ^:private db-uri
  (or (System/getenv "PENPOT_P016_HTTP_DATABASE_URI")
      (System/getenv "PENPOT_TEST_DATABASE_URI")))
(def ^:private db-username
  (or (System/getenv "PENPOT_P016_HTTP_DATABASE_USERNAME")
      (System/getenv "PENPOT_TEST_DATABASE_USERNAME")
      "penpot"))
(def ^:private db-password
  (or (System/getenv "PENPOT_P016_HTTP_DATABASE_PASSWORD")
      (System/getenv "PENPOT_TEST_DATABASE_PASSWORD")
      ""))
(def ^:private redis-uri
  (or (System/getenv "PENPOT_P016_HTTP_REDIS_URI")
      (System/getenv "PENPOT_TEST_REDIS_URI")))
(def ^:private http-port
  (Long/parseLong (or (System/getenv "PENPOT_P016_HTTP_PORT") "34521")))
(def ^:private expected-database
  (System/getenv "PENPOT_P016_HTTP_EXPECTED_DATABASE"))
(def ^:private expected-postgres-port
  (some-> (System/getenv "PENPOT_P016_HTTP_EXPECTED_DATABASE_PORT")
          Long/parseLong))
(def ^:private expected-redis-uri
  (System/getenv "PENPOT_P016_HTTP_EXPECTED_REDIS_URI"))
(def ^:private base-uri (str "http://127.0.0.1:" http-port))

(defn isolated-target-config-valid?
  "Return true only for a fully declared disposable HTTP test target."
  [{:keys [disposable? authorized-database-uri database-uri
           expected-redis-uri redis-uri test-redis-uri expected-database
           expected-postgres-port]}]
  (let [database-uri* (try (some-> database-uri URI.)
                           (catch Exception _ nil))]
    (boolean
     (and (= "true" disposable?)
          (string? database-uri)
          (= authorized-database-uri database-uri)
          (string? expected-redis-uri)
          (string? redis-uri)
          (= expected-redis-uri redis-uri)
          (= test-redis-uri redis-uri)
          (string? expected-database)
          (pos? (or expected-postgres-port 0))
          (= expected-database
             (some-> database-uri* .getPath (str/replace #"^/" "")))
          (= expected-postgres-port
             (some-> database-uri* .getPort))))))

(defn- validate-isolated-target!
  "Check the explicit disposable target before startup can run migrations or
  destructive HTTP fixtures."
  []
  (when-not (isolated-target-config-valid?
             {:disposable? (System/getenv "PENPOT_TEST_DATABASE_DISPOSABLE")
              :authorized-database-uri (System/getenv "PENPOT_TEST_DATABASE_URI")
              :database-uri db-uri
              :expected-redis-uri expected-redis-uri
              :redis-uri redis-uri
              :test-redis-uri (System/getenv "PENPOT_TEST_REDIS_URI")
              :expected-database expected-database
              :expected-postgres-port expected-postgres-port})
    (throw (ex-info "Handoff HTTP tests require an explicitly authorized matching disposable database and Valkey URI"
                    {:code :test-target-not-authorized})))
  (with-open [conn (DriverManager/getConnection (str "jdbc:" db-uri)
                                                db-username db-password)
              stmt (.createStatement conn)
              rs (.executeQuery stmt
                                "SELECT current_database() AS database,
                                          current_user AS username,
                                          inet_server_port() AS port")]
    (when-not (.next rs)
      (throw (ex-info "Could not verify the Handoff HTTP database identity" {})))
    (th/assert-test-database-authorization!
     (.getString rs "database")
     (.getString rs "username")
     (.getInt rs "port"))))

(def ^:private review-flags
  [:enable-quotes
   :disable-file-validation
   :disable-admin-console
   :enable-audit-log
   :enable-logos-organizations
   :enable-logos-organization-projects
   :enable-logos-branches
   :enable-logos-branch-reviews])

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
      (assoc-in [:app.storage.fs/backend :app.storage.fs/directory]
                (str th/*test-storage-dir*))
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
  (with-redefs [cf/flags (flags/parse flags/default review-flags)
                app.common.features/get-enabled-features
                (fn [& _] app.common.features/supported-features)
                app.loggers.audit/submit
                (fn [_ event] (swap! audit-events conj event))]
    (cf/validate! :exit-on-error? false)
    (let [raw    (build-system)
          _      (ig/load-namespaces raw)
          system (-> (ig/expand raw) (ig/init))]
      (try
        (th/verify-test-database-authorization! (:app.db/pool system))
        (binding [th/*system* system
                  th/*pool*   (:app.db/pool system)]
          (next))
        (finally
          (ig/halt! system))))))

(t/use-fixtures :once init-runtime)

(defn- reset-database
  [next]
  (validate-isolated-target!)
  (th/database-reset next))

(t/use-fixtures :each (th/serial reset-database th/clean-storage))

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

(defn- update-file-request
  [client cookie file-id changes]
  (let [file (:data (rpc client cookie "get-file" {:id file-id}))
        body {:id (if (uuid? file-id)
                    file-id
                    (java.util.UUID/fromString file-id))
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

(defn- db-exec-one!
  [sql & params]
  (db/exec-one! th/*pool* (into [sql] params)))

(defn- ->uuid
  [value]
  (cond
    (uuid? value) value
    (string? value) (java.util.UUID/fromString value)
    :else value))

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
  (let [identity (db-exec-one!
                  "SELECT current_setting('port') AS port,
                          current_database() AS database")
        ledger   (db-exec-one! "SELECT count(*) AS n FROM migrations")
        latest   (db-exec-one!
                  "SELECT step FROM migrations ORDER BY step DESC LIMIT 1")]
    (t/is (= (str expected-postgres-port) (:port identity)))
    (t/is (= expected-database (:database identity)))
    (t/is (= (count app.migrations/migrations) (:n ledger)))
    (t/is (= (:name (last app.migrations/migrations)) (:step latest)))
    (t/is (zero? (:n (db-exec-one!
                      "SELECT count(*) AS n FROM logos_branch_review"))))))

(t/deftest review-approval-over-http
  (let [client-a (http-client)
        client-b (http-client)
        a        (create-profile! 1 "review-a@example.com")
        b        (create-profile! 2 "review-b@example.com")
        {:keys [cookie]} (login! client-a (:email a) password)
        login-b  (login! client-b (:email b) password)
        cookie-b (:cookie login-b)
        team-id  (:default-team-id a)
        org      (rpc client-a cookie "create-logos-organization"
                      {:name "HTTP Review Org" :description nil})
        org-id   (get-in org [:data :id])
        project  (rpc client-a cookie "create-logos-organization-project"
                      {:organization-id org-id :team-id team-id
                       :name "HTTP Review Project"})
        project-id (get-in project [:data :id])
        file     (rpc client-a cookie "create-file"
                      {:project-id project-id :name "review-main"})
        file-id  (get-in file [:data :id])
        branch   (rpc client-a cookie "create-logos-branch"
                      {:file-id file-id :name "review-feature"})
        branch-id (get-in branch [:data :id])
        main-before (db-exec-one! "SELECT revn, modified_at FROM file WHERE id = ?"
                                  (->uuid file-id))]

    (t/is (= 200 (:status org)))
    (t/is (= 200 (:status project)))
    (t/is (= 200 (:status file)))
    (t/is (= 200 (:status branch)))

    ;; B becomes a direct Project owner so it can review.
    (let [grant (rpc client-a cookie "update-logos-organization-project-grant"
                     {:project-id project-id :email (:email b)
                      :role "project-owner"})]
      (t/is (= 200 (:status grant))))

    ;; A creates the review request through the normal session.
    (let [created (rpc client-a cookie "create-logos-branch-review"
                       {:source-branch-id branch-id :target-branch-id file-id})
          review  (:data created)]
      (t/is (= 200 (:status created)))
      (t/is (= "open" (:status review)))
      (t/is (= 1 (:generation review)))
      (t/is (= 64 (count (:preview-digest review))))
      (t/is (= 1 (:n (db-exec-one!
                      "SELECT count(*) AS n FROM logos_branch_review
                        WHERE id = ?" (->uuid (:id review))))))

      ;; A assigns B as reviewer.
      (let [assigned (rpc client-a cookie
                          "assign-logos-branch-review-reviewer"
                          {:review-id (:id review) :email (:email b)})]
        (t/is (= 200 (:status assigned)))
        (t/is (= (str (:id b)) (get-in assigned [:data :reviewer-id]))))

      ;; B approves with the pinned generation.
      (let [approved (rpc client-b cookie-b "approve-logos-branch-review"
                          {:review-id (:id review)
                           :generation (:generation review)})]
        (t/is (= 200 (:status approved)))
        (t/is (= "approved" (get-in approved [:data :status])))
        (t/is (= "approved" (get-in approved [:data :effective-status])))
        (t/is (= (str (:id b)) (get-in approved [:data :decided-by]))))

      ;; The decision history is durable and traceable.
      (let [read (rpc client-a cookie "get-logos-branch-review"
                      {:review-id (:id review)})
            evs  (get-in read [:data :events])]
        (t/is (= 200 (:status read)))
        (t/is (= ["created" "reviewer-assigned" "approved"]
                 (mapv :event-type evs))))

      ;; Review RPCs never mutate Main.
      (t/is (= main-before
               (db-exec-one! "SELECT revn, modified_at FROM file WHERE id = ?"
                             (->uuid file-id))))

      ;; The backend audit layer recorded the review commands.
      (t/is (some #(= "create-logos-branch-review" (:name %)) @audit-events))
      (t/is (some #(= "approve-logos-branch-review" (:name %)) @audit-events)))))

(t/deftest handoff-http-acceptance-and-merge-gate
  (let [client-a (http-client)
        client-b (http-client)
        client-c (http-client)
        client-d (http-client)
        client-e (http-client)
        a (create-profile! 11 "handoff-http-a@example.com")
        b (create-profile! 12 "handoff-http-b@example.com")
        c (create-profile! 13 "handoff-http-c@example.com")
        d (create-profile! 14 "handoff-http-d@example.com")
        e (create-profile! 15 "handoff-http-e@example.com")
        cookie-a (:cookie (login! client-a (:email a) password))
        cookie-b (:cookie (login! client-b (:email b) password))
        cookie-c (:cookie (login! client-c (:email c) password))
        cookie-d (:cookie (login! client-d (:email d) password))
        cookie-e (:cookie (login! client-e (:email e) password))
        org-id (get-in (rpc client-a cookie-a "create-logos-organization"
                            {:name "Handoff HTTP Org" :description nil})
                       [:data :id])
        project-id (get-in (rpc client-a cookie-a
                                "create-logos-organization-project"
                                {:organization-id org-id
                                 :team-id (:default-team-id a)
                                 :name "Handoff HTTP Project"})
                           [:data :id])
        file-id (get-in (rpc client-a cookie-a "create-file"
                             {:project-id project-id :name "handoff-main"})
                        [:data :id])
        branch (rpc client-a cookie-a "create-logos-branch"
                    {:file-id file-id :name "handoff-feature"})
        branch-id (get-in branch [:data :id])
        branch-file-id (get-in branch [:data :branch-file-id])]
    (doseq [[profile role] [[b "project-owner"] [c "project-editor"]
                            [d "project-admin"] [e "project-editor"]]]
      (t/is (= 200 (:status (rpc client-a cookie-a
                                 "update-logos-organization-project-grant"
                                 {:project-id project-id :email (:email profile)
                                  :role role})))))
    (let [page-id (-> (rpc client-a cookie-a "get-file" {:id branch-file-id})
                      :data :data :pages first)
          edit (update-file-request client-a cookie-a branch-file-id
                                    [{:type :mod-page :id (->uuid page-id)
                                      :name "handoff reviewed change"}])]
      (t/is (= 200 (:status edit)) (pr-str edit)))
    (let [review (-> (rpc client-a cookie-a "create-logos-branch-review"
                          {:source-branch-id branch-id :target-branch-id file-id})
                     :data)]
      (t/is (= 200 (:status (rpc client-a cookie-a
                                 "assign-logos-branch-review-reviewer"
                                 {:review-id (:id review) :email (:email b)}))))
      (t/is (= 200 (:status (rpc client-b cookie-b
                                 "approve-logos-branch-review"
                                 {:review-id (:id review)
                                  :generation (:generation review)}))))
      (let [handoff (-> (rpc client-a cookie-a "create-logos-branch-handoff"
                             {:review-id (:id review) :spec "Reviewed work"})
                        :data)
            handoff-id (:id handoff)]
        (t/is (= 200 (:status (rpc client-a cookie-a
                                   "assign-logos-branch-handoff-developer"
                                   {:handoff-id handoff-id :email (:email c)}))))
        (let [early (rpc client-c cookie-c "accept-logos-branch-handoff"
                         {:handoff-id handoff-id})]
          (t/is (= 400 (:status early)))
          (t/is (= "handoff-not-acknowledged"
                   (get-in early [:data :code]))))
        (t/is (= 404 (:status (rpc client-d cookie-d
                                   "accept-logos-branch-handoff"
                                   {:handoff-id handoff-id}))))
        (let [blocked (rpc client-a cookie-a
                           "merge-approved-logos-branch-review"
                           {:review-id (:id review)
                            :generation (:generation review)})]
          (t/is (= 400 (:status blocked)) (pr-str blocked))
          (t/is (= "handoff-not-accepted" (get-in blocked [:data :code]))))
        (t/is (= 200 (:status (rpc client-c cookie-c
                                   "acknowledge-logos-branch-handoff"
                                   {:handoff-id handoff-id}))))
        (t/is (= 200 (:status (rpc client-a cookie-a
                                   "assign-logos-branch-handoff-developer"
                                   {:handoff-id handoff-id :email (:email e)}))))
        (let [row (db-exec-one! "SELECT status, acknowledged_at, acknowledged_by
                                   FROM logos_branch_handoff WHERE id = ?"
                                (->uuid handoff-id))]
          (t/is (= "requested" (:status row)))
          (t/is (nil? (:acknowledged-at row)))
          (t/is (nil? (:acknowledged-by row))))
        (t/is (= 404 (:status (rpc client-c cookie-c
                                   "accept-logos-branch-handoff"
                                   {:handoff-id handoff-id}))))
        (t/is (= 200 (:status (rpc client-a cookie-a
                                   "cancel-logos-branch-handoff"
                                   {:handoff-id handoff-id}))))
        (let [events-before (:n (db-exec-one!
                                 "SELECT count(*) AS n FROM logos_branch_handoff_event
                                  WHERE handoff_id = ?"
                                 (->uuid handoff-id)))]
          (t/is (= 200 (:status (rpc client-a cookie-a
                                     "cancel-logos-branch-handoff"
                                     {:handoff-id handoff-id}))))
          (t/is (= events-before
                   (:n (db-exec-one!
                        "SELECT count(*) AS n FROM logos_branch_handoff_event
                          WHERE handoff_id = ?"
                        (->uuid handoff-id))))))
        (let [replacement (-> (rpc client-a cookie-a
                                   "create-logos-branch-handoff"
                                   {:review-id (:id review)
                                    :spec "Replacement work"})
                              :data)
              replacement-id (:id replacement)]
          (t/is (= 200 (:status (rpc client-a cookie-a
                                     "assign-logos-branch-handoff-developer"
                                     {:handoff-id replacement-id
                                      :email (:email e)}))))
          (let [early (rpc client-e cookie-e "accept-logos-branch-handoff"
                           {:handoff-id replacement-id})]
            (t/is (= 400 (:status early)))
            (t/is (= "handoff-not-acknowledged"
                     (get-in early [:data :code]))))
          (t/is (= 200 (:status (rpc client-e cookie-e
                                     "acknowledge-logos-branch-handoff"
                                     {:handoff-id replacement-id}))))
          (t/is (= 200 (:status (rpc client-e cookie-e
                                     "accept-logos-branch-handoff"
                                     {:handoff-id replacement-id}))))
          (let [row (db-exec-one!
                     "SELECT accepted_by, status FROM logos_branch_handoff
                       WHERE id = ?"
                     (->uuid replacement-id))
                merged (rpc client-a cookie-a
                            "merge-approved-logos-branch-review"
                            {:review-id (:id review)
                             :generation (:generation review)})]
            (t/is (= "accepted" (:status row)))
            (t/is (= (:id e) (:accepted-by row)))
            (t/is (= 200 (:status merged)) (pr-str merged))
            (t/is (= "ok" (get-in merged [:data :status])))))))))

(t/deftest handoff-becomes-stale-after-review-generation-advances-over-http
  (let [client-a (http-client)
        client-b (http-client)
        client-c (http-client)
        a (create-profile! 31 "handoff-stale-a@example.com")
        b (create-profile! 32 "handoff-stale-b@example.com")
        c (create-profile! 33 "handoff-stale-c@example.com")
        cookie-a (:cookie (login! client-a (:email a) password))
        cookie-b (:cookie (login! client-b (:email b) password))
        cookie-c (:cookie (login! client-c (:email c) password))
        org-id (get-in (rpc client-a cookie-a "create-logos-organization"
                            {:name "Handoff Stale Org" :description nil})
                       [:data :id])
        project-id (get-in (rpc client-a cookie-a
                                "create-logos-organization-project"
                                {:organization-id org-id
                                 :team-id (:default-team-id a)
                                 :name "Handoff Stale Project"})
                           [:data :id])
        file-id (get-in (rpc client-a cookie-a "create-file"
                             {:project-id project-id :name "handoff-stale-main"})
                        [:data :id])
        branch (rpc client-a cookie-a "create-logos-branch"
                    {:file-id file-id :name "handoff-stale-feature"})
        branch-id (get-in branch [:data :id])
        branch-file-id (get-in branch [:data :branch-file-id])
        page-id (-> (rpc client-a cookie-a "get-file" {:id branch-file-id})
                    :data :data :pages first)]
    (doseq [[profile role] [[b "project-owner"] [c "project-editor"]]]
      (t/is (= 200 (:status (rpc client-a cookie-a
                                 "update-logos-organization-project-grant"
                                 {:project-id project-id :email (:email profile)
                                  :role role})))))
    (let [edit (update-file-request client-a cookie-a branch-file-id
                                    [{:type :mod-page :id (->uuid page-id)
                                      :name "approved revision"}])]
      (t/is (= 200 (:status edit)) (pr-str edit)))
    (let [review (-> (rpc client-a cookie-a "create-logos-branch-review"
                          {:source-branch-id branch-id :target-branch-id file-id})
                     :data)]
      (t/is (= 200 (:status (rpc client-a cookie-a
                                 "assign-logos-branch-review-reviewer"
                                 {:review-id (:id review) :email (:email b)}))))
      (t/is (= 200 (:status (rpc client-b cookie-b
                                 "approve-logos-branch-review"
                                 {:review-id (:id review)
                                  :generation (:generation review)}))))
      (let [handoff (-> (rpc client-a cookie-a "create-logos-branch-handoff"
                             {:review-id (:id review) :spec "Pinned handoff"})
                        :data)
            handoff-id (:id handoff)]
        (t/is (= 200 (:status (rpc client-a cookie-a
                                   "assign-logos-branch-handoff-developer"
                                   {:handoff-id handoff-id :email (:email c)}))))
        (t/is (= 200 (:status (rpc client-c cookie-c
                                   "acknowledge-logos-branch-handoff"
                                   {:handoff-id handoff-id}))))
        (let [edit (update-file-request client-a cookie-a branch-file-id
                                        [{:type :mod-page :id (->uuid page-id)
                                          :name "new revision after approval"}])]
          (t/is (= 200 (:status edit)) (pr-str edit)))
        (let [resubmitted (rpc client-a cookie-a "resubmit-logos-branch-review"
                               {:review-id (:id review)})
              current (rpc client-a cookie-a "get-logos-branch-handoff"
                           {:handoff-id handoff-id})
              accepted (rpc client-c cookie-c "accept-logos-branch-handoff"
                            {:handoff-id handoff-id})]
          (t/is (= 200 (:status resubmitted)) (pr-str resubmitted))
          (t/is (= 2 (get-in resubmitted [:data :generation])))
          (t/is (= 200 (:status current)))
          (t/is (= "stale" (get-in current [:data :effective-status]))
                (pr-str current))
          (t/is (some #{"review-generation-changed"}
                      (get-in current [:data :blockers])))
          (t/is (= 400 (:status accepted)))
          (t/is (= "handoff-stale" (get-in accepted [:data :code]))))))))

(t/deftest review-authorization-over-http
  (let [client-a (http-client)
        client-c (http-client)
        a        (create-profile! 1 "authz-a@example.com")
        c        (create-profile! 3 "authz-c@example.com")
        login-a  (login! client-a (:email a) password)
        login-c  (login! client-c (:email c) password)
        cookie   (:cookie login-a)
        cookie-c (:cookie login-c)
        team-id  (:default-team-id a)
        org-id   (get-in (rpc client-a cookie "create-logos-organization"
                              {:name "HTTP Authz Org" :description nil})
                         [:data :id])
        project-id (get-in (rpc client-a cookie "create-logos-organization-project"
                                {:organization-id org-id :team-id team-id
                                 :name "HTTP Authz Project"})
                           [:data :id])
        file-id  (get-in (rpc client-a cookie "create-file"
                              {:project-id project-id :name "authz-main"})
                         [:data :id])
        branch-id (get-in (rpc client-a cookie "create-logos-branch"
                               {:file-id file-id :name "authz-feature"})
                          [:data :id])]

    (t/is (some? login-c))

    ;; An unrelated user cannot create or read a review.
    (let [created (rpc client-c cookie-c "create-logos-branch-review"
                       {:source-branch-id branch-id :target-branch-id file-id})]
      (t/is (= 404 (:status created)) (pr-str created)))
    (t/is (zero? (:n (db-exec-one!
                      "SELECT count(*) AS n FROM logos_branch_review"))))

    ;; A creates the review, then cannot approve it without a reviewer.
    (let [review (:data (rpc client-a cookie "create-logos-branch-review"
                             {:source-branch-id branch-id
                              :target-branch-id file-id}))
          self   (rpc client-a cookie "approve-logos-branch-review"
                      {:review-id (:id review) :generation 1})]
      (t/is (= "open" (:status review)))
      (t/is (= 400 (:status self)))
      (t/is (= "review-reviewer-missing" (get-in self [:data :code])))
      (t/is (= "open" (:status (db-exec-one!
                                "SELECT status FROM logos_branch_review
                                  WHERE id = ?" (->uuid (:id review)))))))

    ;; The unrelated user cannot read the review either.
    (let [review-id (:id (first (:data (rpc client-a cookie
                                            "get-logos-branch-reviews"
                                            {:source-branch-id branch-id}))))
          read      (rpc client-c cookie-c "get-logos-branch-review"
                         {:review-id review-id})]
      (t/is (= 404 (:status read))))))
