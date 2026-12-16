;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-main-merge-http-test
  "P0-013C real HTTP acceptance for protected Main and the approved merge.

  The server is the actual Undertow stack with the normal session, RPC and
  permission middleware; only the database, Redis logical index and bound
  port are isolated. Users authenticate through the normal password flow and
  carry signed session cookies. Direct Main writes are rejected by the
  backend, not merely hidden by the UI."
  (:require
   [app.auth :as auth]
   [app.binfile.common :as bfc]
   [app.common.flags :as flags]
   [app.common.json :as json]
   [app.common.transit :as ctransit]
   [app.common.types.shape :as cts]
   [app.common.types.tokens-lib :as ctob]
   [app.common.uri :as u]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.logical-deletion]
   [app.http :as-alias http]
   [app.main :as main]
   [app.migrations :as migrations]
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
   java.io.StringWriter))

;; ---------------------------------------------------------------------------
;; Isolated runtime
;; ---------------------------------------------------------------------------

(def ^:private db-uri
  (or (System/getenv "PENPOT_P013C_HTTP_DATABASE_URI")
      "postgresql://127.0.0.1:5544/penpot_p013c_http"))
(def ^:private db-username
  (or (System/getenv "PENPOT_P013C_HTTP_DATABASE_USERNAME")
      "navidrezadoost"))
(def ^:private db-password
  (or (System/getenv "PENPOT_P013C_HTTP_DATABASE_PASSWORD")
      ""))
(def ^:private redis-uri
  (or (System/getenv "PENPOT_P013C_HTTP_REDIS_URI")
      "redis://127.0.0.1:6379/14"))
(def ^:private http-port
  (Long/parseLong (or (System/getenv "PENPOT_P013C_HTTP_PORT") "34522")))
(def ^:private expected-database
  ;; The database name the runtime must actually connect to, derived from the
  ;; configured URI so the check follows the real isolated runtime instead of
  ;; a literal. A host-mapped Postgres port is not a reliable identity: the
  ;; server reports its own listening port, which differs from the host port.
  (or (System/getenv "PENPOT_P013C_HTTP_EXPECTED_DATABASE")
      (some-> (u/uri db-uri) :path (str/replace #"^/" ""))
      "penpot_p013c_http"))
(def ^:private base-uri (str "http://127.0.0.1:" http-port))

(def ^:private merge-flags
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
  (with-redefs [cf/flags (flags/parse flags/default merge-flags)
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
;; HTTP helpers
;; ---------------------------------------------------------------------------

(defn- camel->kebab
  [k]
  (if-not (string? k)
    k
    (-> (str/replace k #"([a-z0-9])([A-Z])" "$1-$2")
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

(defn- first-page-id
  [client cookie file-id]
  (let [file (:data (rpc client cookie "get-file" {:id file-id}))]
    (first (get-in file [:data :pages]))))

(defn- write-transit
  "Encode with the application transit handler map, so native records such as
  Shapes, TokensLib, TokenSet and Token serialize the way the editor sends
  them (a plain cognitect writer has no handler for them)."
  [data]
  (ctransit/encode-str data {:type :json}))

(defn- update-file-request
  "The native editor sends `update-file` as transit. The response is still
  negotiated as JSON so the error code can be asserted directly."
  [client cookie file-id changes]
  (let [file     (:data (rpc client cookie "get-file" {:id file-id}))
        body     {:id (->uuid file-id)
                  :session-id (uuid/next)
                  :revn (:revn file)
                  :vern (:vern file)
                  :changes changes}
        response (jhttp/send {:method :post
                              :uri (str base-uri "/api/rpc/command/update-file")
                              :headers (cond-> {"accept" "application/json"
                                                "content-type" "application/transit+json"
                                                "x-client" "penpot-test"}
                                         cookie (assoc "cookie" cookie))
                              :body (write-transit body)
                              :timeout 20000}
                             {:client client :as :string})]
    (assoc response :data (read-json (:body response)))))

(defn- main-revn
  [file-id]
  (:revn (db-exec-one! "SELECT revn FROM file WHERE id = ?" (->uuid file-id))))

(defn- get-file-data
  [client cookie file-id]
  (:data (:data (rpc client cookie "get-file" {:id file-id}))))

(defn- main-color
  [client cookie file-id color-id]
  (let [colors (:colors (get-file-data client cookie file-id))
        id-str (str (->uuid color-id))]
    (or (get colors (->uuid color-id))
        (get colors id-str)
        (get colors (keyword id-str)))))

;; The JSON `get-file` response flattens the tokens library into plain maps,
;; so component and token assertions read the persisted file through the
;; binfile layer the backend merge itself uses. That yields real TokenSet /
;; Token records and a keyed `:components` map.

(defn- db-file-data
  [file-id]
  (:data (bfc/get-file th/*system* (->uuid file-id)
                       :migrate? false :realize? true)))

(defn- main-component
  [file-id comp-id]
  (get (:components (db-file-data file-id)) (->uuid comp-id)))

(defn- main-component-count
  [file-id]
  (count (:components (db-file-data file-id))))

(defn- main-token-value
  [file-id set-id token-id]
  (some-> (or (:tokens-lib (db-file-data file-id)) (ctob/make-tokens-lib))
          (ctob/get-token (->uuid set-id) (->uuid token-id))
          :value))

(defn- main-set-count
  [file-id]
  (count (ctob/get-sets (or (:tokens-lib (db-file-data file-id))
                            (ctob/make-tokens-lib)))))

(defn- component-frame
  [id name]
  (assoc (cts/setup-shape {:id id :type :frame :name name
                           :frame-id uuid/zero :parent-id uuid/zero
                           :x 0 :y 0 :width 100 :height 100 :shapes []})
         :main-instance true
         :component-root true))

;; ---------------------------------------------------------------------------
;; Tests
;; ---------------------------------------------------------------------------

(t/deftest isolated-runtime-identity
  (let [identity (db-exec-one!
                  "SELECT current_database() AS database,
                          current_user AS db_user")
        ledger   (db-exec-one! "SELECT count(*) AS n FROM migrations")
        latest   (db-exec-one!
                  "SELECT step FROM migrations ORDER BY step DESC LIMIT 1")
        registry (mapv :name migrations/migrations)]
    ;; The runtime must talk to the isolated database, not the default one.
    (t/is (= expected-database (:database identity)))
    (t/is (= db-username (:db-user identity)))
    ;; The ledger must match the migration registry exactly, so adding a
    ;; migration cannot silently desync this identity check.
    (t/is (= (count registry) (:n ledger)))
    (t/is (= (last (sort registry)) (:step latest)))))

(t/deftest protected-main-denies-direct-write-over-http
  (let [client  (http-client)
        a       (create-profile! 1 "protect-a@example.com")
        {:keys [cookie]} (login! client (:email a) password)
        team-id (:default-team-id a)
        org-id  (get-in (rpc client cookie "create-logos-organization"
                             {:name "HTTP Protect Org" :description nil})
                        [:data :id])
        project-id (get-in (rpc client cookie "create-logos-organization-project"
                                {:organization-id org-id :team-id team-id
                                 :name "HTTP Protect Project"})
                           [:data :id])
        file-id (get-in (rpc client cookie "create-file"
                             {:project-id project-id :name "protect-main"})
                        [:data :id])
        page-id (first-page-id client cookie file-id)
        branch  (rpc client cookie "create-logos-branch"
                     {:file-id file-id :name "protect-feature"})
        branch-file-id (get-in branch [:data :branch-file-id])
        before  (main-revn file-id)]

    (t/is (= 200 (:status branch)))

    ;; A direct native write to the protected Main is rejected by the
    ;; backend with a clean restriction error.
    (let [response (update-file-request client cookie file-id
                                        [{:type :mod-page
                                          :id (->uuid page-id)
                                          :name "blocked"}])]
      (t/is (= 400 (:status response)) (pr-str response))
      (t/is (= "main-protected" (get-in response [:data :code])))
      (t/is (= before (main-revn file-id))))

    ;; The same write against the branch working file succeeds.
    (let [response (update-file-request client cookie branch-file-id
                                        [{:type :mod-page
                                          :id (->uuid page-id)
                                          :name "branch only"}])]
      (t/is (= 200 (:status response)) (pr-str response)))

    ;; The File payload marks the Main as protected for the Workspace.
    (let [branches (:data (rpc client cookie "get-logos-branches"
                               {:file-id file-id}))
          main     (first (filter :is-main branches))]
      (t/is (true? (:is-protected main)))
      (t/is (false? (:is-protected (first (filter (complement :is-main) branches))))))))

(t/deftest approved-merge-over-http
  (let [client-a (http-client)
        client-b (http-client)
        a        (create-profile! 1 "merge-a@example.com")
        b        (create-profile! 2 "merge-b@example.com")
        {:keys [cookie]} (login! client-a (:email a) password)
        cookie-b (:cookie (login! client-b (:email b) password))
        team-id  (:default-team-id a)
        org-id   (get-in (rpc client-a cookie "create-logos-organization"
                              {:name "HTTP Merge Org" :description nil})
                         [:data :id])
        project-id (get-in (rpc client-a cookie "create-logos-organization-project"
                                {:organization-id org-id :team-id team-id
                                 :name "HTTP Merge Project"})
                           [:data :id])
        file-id  (get-in (rpc client-a cookie "create-file"
                              {:project-id project-id :name "merge-main"})
                         [:data :id])
        page-id  (first-page-id client-a cookie file-id)
        branch   (rpc client-a cookie "create-logos-branch"
                      {:file-id file-id :name "merge-feature"})
        branch-id (get-in branch [:data :id])
        branch-file-id (get-in branch [:data :branch-file-id])
        before   (main-revn file-id)]

    (t/is (= 200 (:status branch)))

    ;; B becomes a direct Project owner so it can review.
    (t/is (= 200 (:status (rpc client-a cookie
                               "update-logos-organization-project-grant"
                               {:project-id project-id :email (:email b)
                                :role "project-owner"}))))

    ;; The change is made on the branch through the normal command.
    (let [edit (update-file-request client-a cookie branch-file-id
                                    [{:type :mod-page
                                      :id (->uuid page-id)
                                      :name "reviewed change"}])]
      (t/is (= 200 (:status edit)) (pr-str edit)))

    (let [created (rpc client-a cookie "create-logos-branch-review"
                       {:source-branch-id branch-id :target-branch-id file-id})
          review  (:data created)]
      (t/is (= 200 (:status created)))
      (t/is (= "open" (:status review)))

      (t/is (= 200 (:status (rpc client-a cookie
                                 "assign-logos-branch-review-reviewer"
                                 {:review-id (:id review) :email (:email b)}))))
      (t/is (= 400 (:status (rpc client-a cookie "merge-approved-logos-branch-review"
                                 {:review-id (:id review)
                                  :generation (:generation review)}))))

      (let [approved (rpc client-b cookie-b "approve-logos-branch-review"
                          {:review-id (:id review)
                           :generation (:generation review)})]
        (t/is (= 200 (:status approved)))
        (t/is (= "approved" (get-in approved [:data :status]))))

      ;; Approval alone leaves Main untouched.
      (t/is (= before (main-revn file-id)))

      (let [merged (rpc client-a cookie "merge-approved-logos-branch-review"
                        {:review-id (:id review)
                         :generation (:generation review)})]
        (t/is (= 200 (:status merged)) (pr-str merged))
        (t/is (= "ok" (get-in merged [:data :status])))
        (t/is (= (inc before) (get-in merged [:data :new-target-revn])))
        (t/is (= "merged" (get-in merged [:data :review :status]))))

      (t/is (= (inc before) (main-revn file-id)))
      (t/is (= "merged" (:status (db-exec-one!
                                  "SELECT status FROM logos_branch_review
                                    WHERE id = ?" (->uuid (:id review))))))
      (t/is (= 1 (:n (db-exec-one!
                      "SELECT count(*) AS n FROM logos_branch_merge
                        WHERE target_branch_id = ?" (->uuid file-id)))))

      ;; A retried execution returns the durable outcome.
      (let [again (rpc client-a cookie "merge-approved-logos-branch-review"
                       {:review-id (:id review)
                        :generation (:generation review)})]
        (t/is (= 200 (:status again)))
        (t/is (= "already-merged" (get-in again [:data :status])))
        (t/is (= (inc before) (main-revn file-id))))

      ;; Main is still protected after the merge.
      (let [response (update-file-request client-a cookie file-id
                                          [{:type :mod-page
                                            :id (->uuid page-id)
                                            :name "direct again"}])]
        (t/is (= 400 (:status response)))
        (t/is (= "main-protected" (get-in response [:data :code]))))

      ;; The audit layer recorded the execution.
      (t/is (some #(= "merge-approved-logos-branch-review" (:name %))
                  @audit-events)))))

(t/deftest library-color-merges-over-http
  ;; P0-018A: a native library colour added on a branch reaches Main only
  ;; through the reviewed, approved merge, exactly like page content. The
  ;; colour travels as a native :add-color change over the same transit
  ;; update-file path the editor uses.
  (let [client-a (http-client)
        client-b (http-client)
        a        (create-profile! 1 "lib-a@example.com")
        b        (create-profile! 2 "lib-b@example.com")
        {:keys [cookie]} (login! client-a (:email a) password)
        cookie-b (:cookie (login! client-b (:email b) password))
        team-id  (:default-team-id a)
        org-id   (get-in (rpc client-a cookie "create-logos-organization"
                              {:name "HTTP Lib Org" :description nil})
                         [:data :id])
        project-id (get-in (rpc client-a cookie "create-logos-organization-project"
                                {:organization-id org-id :team-id team-id
                                 :name "HTTP Lib Project"})
                           [:data :id])
        file-id  (get-in (rpc client-a cookie "create-file"
                              {:project-id project-id :name "lib-main"})
                         [:data :id])
        branch   (rpc client-a cookie "create-logos-branch"
                      {:file-id file-id :name "lib-feature"})
        branch-id (get-in branch [:data :id])
        branch-file-id (get-in branch [:data :branch-file-id])
        color-id (uuid/next)
        before   (main-revn file-id)]

    (t/is (= 200 (:status branch)))
    (t/is (= 200 (:status (rpc client-a cookie
                               "update-logos-organization-project-grant"
                               {:project-id project-id :email (:email b)
                                :role "project-owner"}))))

    ;; Add the colour on the branch through the native change.
    (let [edit (update-file-request client-a cookie branch-file-id
                                    [{:type :add-color
                                      :color {:id color-id
                                              :name "http-brand"
                                              :color "#1188cc"}}])]
      (t/is (= 200 (:status edit)) (pr-str edit)))

    ;; The colour is on the branch working file.
    (t/is (= "http-brand" (:name (main-color client-a cookie branch-file-id color-id)))
          (pr-str (:colors (get-file-data client-a cookie branch-file-id))))

    ;; Main does not yet carry the colour.
    (t/is (nil? (main-color client-a cookie file-id color-id)))

    (let [created (rpc client-a cookie "create-logos-branch-review"
                       {:source-branch-id branch-id :target-branch-id file-id})
          review  (:data created)]
      (t/is (= 200 (:status created)))
      (t/is (= "open" (:status review)))
      (t/is (= 200 (:status (rpc client-a cookie
                                 "assign-logos-branch-review-reviewer"
                                 {:review-id (:id review) :email (:email b)}))))
      (let [approved (rpc client-b cookie-b "approve-logos-branch-review"
                          {:review-id (:id review)
                           :generation (:generation review)})]
        (t/is (= 200 (:status approved)) (pr-str approved)))
      (t/is (nil? (main-color client-a cookie file-id color-id)))
      (let [merged (rpc client-a cookie "merge-approved-logos-branch-review"
                        {:review-id (:id review)
                         :generation (:generation review)})]
        (t/is (= 200 (:status merged)) (pr-str merged))
        (t/is (= "ok" (get-in merged [:data :status]))))
      (t/is (= (inc before) (main-revn file-id)))
      (t/is (= "http-brand" (:name (main-color client-a cookie file-id color-id))))
      (t/is (= "#1188cc" (:color (main-color client-a cookie file-id color-id)))))))

(t/deftest component-merges-over-http
  ;; P0-018B1: a native component added on a branch reaches Main only through
  ;; the reviewed, approved merge. The main-instance frame and the component
  ;; travel as native :add-obj / :add-component changes over the same transit
  ;; update-file path the editor uses.
  (let [client-a (http-client)
        client-b (http-client)
        a        (create-profile! 1 "comp-a@example.com")
        b        (create-profile! 2 "comp-b@example.com")
        {:keys [cookie]} (login! client-a (:email a) password)
        cookie-b (:cookie (login! client-b (:email b) password))
        team-id  (:default-team-id a)
        org-id   (get-in (rpc client-a cookie "create-logos-organization"
                              {:name "HTTP Comp Org" :description nil})
                         [:data :id])
        project-id (get-in (rpc client-a cookie "create-logos-organization-project"
                                {:organization-id org-id :team-id team-id
                                 :name "HTTP Comp Project"})
                           [:data :id])
        file-id  (get-in (rpc client-a cookie "create-file"
                              {:project-id project-id :name "comp-main"})
                         [:data :id])
        branch   (rpc client-a cookie "create-logos-branch"
                      {:file-id file-id :name "comp-feature"})
        branch-id (get-in branch [:data :id])
        branch-file-id (get-in branch [:data :branch-file-id])
        page-id  (->uuid (first-page-id client-a cookie branch-file-id))
        comp-id  (uuid/next)
        root-id  (uuid/next)
        before   (main-revn file-id)]

    (t/is (= 200 (:status branch)))
    (t/is (= 200 (:status (rpc client-a cookie
                               "update-logos-organization-project-grant"
                               {:project-id project-id :email (:email b)
                                :role "project-owner"}))))

    ;; Add the main-instance frame and register the component on the branch.
    (let [edit (update-file-request client-a cookie branch-file-id
                                    [{:type :add-obj
                                      :page-id page-id
                                      :id root-id
                                      :frame-id uuid/zero
                                      :parent-id uuid/zero
                                      :obj (component-frame root-id "Card")}
                                     {:type :add-component
                                      :id comp-id
                                      :name "Card"
                                      :path ""
                                      :main-instance-id root-id
                                      :main-instance-page page-id}
                                     {:type :mod-obj
                                      :id root-id
                                      :page-id page-id
                                      :operations
                                      [{:type :set :attr :component-root :val true}
                                       {:type :set :attr :main-instance :val true}
                                       {:type :set :attr :component-id :val comp-id}
                                       {:type :set :attr :component-file :val (->uuid branch-file-id)}
                                       {:type :set :attr :name :val "Card"}]}])]
      (t/is (= 200 (:status edit)) (pr-str edit)))

    ;; The component is on the branch working file, not yet on Main.
    (t/is (some? (main-component branch-file-id comp-id)))
    (t/is (nil? (main-component file-id comp-id)))
    (let [before-components (main-component-count file-id)]

      (let [created (rpc client-a cookie "create-logos-branch-review"
                         {:source-branch-id branch-id :target-branch-id file-id})
            review  (:data created)]
        (t/is (= 200 (:status created)))
        (t/is (= "open" (:status review)))
        (t/is (= 200 (:status (rpc client-a cookie
                                   "assign-logos-branch-review-reviewer"
                                   {:review-id (:id review) :email (:email b)}))))
        (t/is (= 200 (:status (rpc client-b cookie-b "approve-logos-branch-review"
                                   {:review-id (:id review)
                                    :generation (:generation review)}))))
        (t/is (nil? (main-component file-id comp-id)))
        (let [merged (rpc client-a cookie "merge-approved-logos-branch-review"
                          {:review-id (:id review)
                           :generation (:generation review)})]
          (t/is (= 200 (:status merged)) (pr-str merged))
          (t/is (= "ok" (get-in merged [:data :status]))))
        (t/is (= (inc before) (main-revn file-id)))
        (t/is (some? (main-component file-id comp-id))
              "the component landed on Main")
        (t/is (= (inc before-components) (main-component-count file-id))
              "exactly one component was added to Main")))))

(t/deftest token-merges-over-http
  ;; P0-018B1: a native token added on a branch reaches Main only through the
  ;; reviewed, approved merge. The tokens library travels as a native
  ;; :set-tokens-lib change over the transit update-file path.
  (let [client-a (http-client)
        client-b (http-client)
        a        (create-profile! 1 "tok-a@example.com")
        b        (create-profile! 2 "tok-b@example.com")
        {:keys [cookie]} (login! client-a (:email a) password)
        cookie-b (:cookie (login! client-b (:email b) password))
        team-id  (:default-team-id a)
        org-id   (get-in (rpc client-a cookie "create-logos-organization"
                              {:name "HTTP Tok Org" :description nil})
                         [:data :id])
        project-id (get-in (rpc client-a cookie "create-logos-organization-project"
                                {:organization-id org-id :team-id team-id
                                 :name "HTTP Tok Project"})
                           [:data :id])
        file-id  (get-in (rpc client-a cookie "create-file"
                              {:project-id project-id :name "tok-main"})
                         [:data :id])
        branch   (rpc client-a cookie "create-logos-branch"
                      {:file-id file-id :name "tok-feature"})
        branch-id (get-in branch [:data :id])
        branch-file-id (get-in branch [:data :branch-file-id])
        set-id   (uuid/next)
        token-id (uuid/next)
        lib      (-> (ctob/make-tokens-lib)
                     (ctob/add-set (ctob/make-token-set :id set-id :name "core"))
                     (ctob/add-token set-id (ctob/make-token
                                             :id token-id :name "color.a"
                                             :type :color :value "#013579")))
        before   (main-revn file-id)]

    (t/is (= 200 (:status branch)))
    (t/is (= 200 (:status (rpc client-a cookie
                               "update-logos-organization-project-grant"
                               {:project-id project-id :email (:email b)
                                :role "project-owner"}))))

    ;; Set the tokens library on the branch through the native change.
    (let [edit (update-file-request client-a cookie branch-file-id
                                    [{:type :set-tokens-lib :tokens-lib lib}])]
      (t/is (= 200 (:status edit)) (pr-str edit)))

    ;; The token is on the branch working file, not yet on Main.
    (t/is (= "#013579" (main-token-value branch-file-id set-id token-id)))
    (t/is (nil? (main-token-value file-id set-id token-id)))
    (let [before-sets (main-set-count file-id)]

      (let [created (rpc client-a cookie "create-logos-branch-review"
                         {:source-branch-id branch-id :target-branch-id file-id})
            review  (:data created)]
        (t/is (= 200 (:status created)))
        (t/is (= "open" (:status review)))
        (t/is (= 200 (:status (rpc client-a cookie
                                   "assign-logos-branch-review-reviewer"
                                   {:review-id (:id review) :email (:email b)}))))
        (t/is (= 200 (:status (rpc client-b cookie-b "approve-logos-branch-review"
                                   {:review-id (:id review)
                                    :generation (:generation review)}))))
        (t/is (nil? (main-token-value file-id set-id token-id)))
        (let [merged (rpc client-a cookie "merge-approved-logos-branch-review"
                          {:review-id (:id review)
                           :generation (:generation review)})]
          (t/is (= 200 (:status merged)) (pr-str merged))
          (t/is (= "ok" (get-in merged [:data :status]))))
        (t/is (= (inc before) (main-revn file-id)))
        (t/is (= "#013579" (main-token-value file-id set-id token-id))
              "the token landed on Main")
        (t/is (= (inc before-sets) (main-set-count file-id))
              "exactly one token set was added to Main")))))
