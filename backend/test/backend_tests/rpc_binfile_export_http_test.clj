;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-binfile-export-http-test
  "P0-017A real HTTP acceptance for Library Export authorization and the
  debug export trust boundary.

  The server is the actual Undertow stack with the normal session, RPC and
  permission middleware; only the database, Redis logical index and bound
  port are isolated. Users authenticate through the normal password flow and
  carry signed session cookies.

  The library export tests drive the real `export-binfile` RPC command. The
  cross-domain `file_library_rel` edge is written directly because the public
  `link-file-to-library` command requires both files to share a team, while
  the disclosure scenario is exactly a link that already crosses an
  authorization domain. The export route, its authorization predicate and
  the serializer are the real production code."
  (:require
   [app.auth :as auth]
   [app.binfile.common :as bfc]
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
   [app.rpc.commands.binfile]
   [app.rpc.commands.logos-branch-reviews]
   [app.rpc.commands.logos-branches]
   [app.rpc.commands.logos-organizations]
   [app.rpc.commands.projects]
   [app.rpc.commands.teams]
   [app.storage :as sto]
   [backend-tests.helpers :as th]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :as t]
   [datoteka.fs :as fs]
   [integrant.core :as ig]
   [java-http-clj.core :as jhttp])
  (:import
   java.io.ByteArrayInputStream
   java.io.StringWriter
   java.util.zip.ZipInputStream))

;; ---------------------------------------------------------------------------
;; Isolated runtime
;; ---------------------------------------------------------------------------

(def ^:private db-uri
  (or (System/getenv "PENPOT_P017A_HTTP_DATABASE_URI")
      "postgresql://127.0.0.1:5544/penpot_p017a_http_export"))
(def ^:private db-username
  (or (System/getenv "PENPOT_P017A_HTTP_DATABASE_USERNAME") "penpot"))
(def ^:private db-password
  (or (System/getenv "PENPOT_P017A_HTTP_DATABASE_PASSWORD") "penpot"))
(def ^:private redis-uri
  (or (System/getenv "PENPOT_P017A_HTTP_REDIS_URI")
      "redis://127.0.0.1:6388/14"))
(def ^:private http-port
  (Long/parseLong (or (System/getenv "PENPOT_P017A_HTTP_PORT") "34541")))
(def ^:private base-uri (str "http://127.0.0.1:" http-port))

(def ^:private admin-email
  (or (System/getenv "PENPOT_ADMINS") "p017a-admin@example.test"))

(def ^:private export-flags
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
  (with-redefs [cf/flags (flags/parse flags/default export-flags)
                app.common.features/get-enabled-features
                (fn [& _] app.common.features/supported-features)]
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

(def ^:private password "Test123!")

(defn- create-profile!
  [n email]
  (th/create-profile* n {:email email
                         :password (auth/derive-password password)
                         :is-active true}))

(defn- ->uuid
  [value]
  (cond
    (uuid? value) value
    (string? value) (java.util.UUID/fromString value)
    :else value))

;; ---------------------------------------------------------------------------
;; SSE parsing
;; ---------------------------------------------------------------------------

(defn- parse-sse
  "Parse an SSE response body into a vector of `{:event kw :data value}`.
  The data payload uses the server's transit/json-verbose encoding, which for
  a plain string is a JSON string."
  [body]
  (->> (str/split-lines (or body ""))
       (reduce (fn [{:keys [events current] :as acc} line]
                 (cond
                   (str/blank? line)
                   (if current
                     (-> acc
                         (update :events conj current)
                         (assoc :current nil))
                     acc)

                   (str/starts-with? line "event:")
                   (assoc acc :current
                          (assoc current :event
                                 (keyword (str/trim (subs line (count "event:"))))))

                   (str/starts-with? line "data:")
                   (assoc acc :current
                          (assoc current :data
                                 (tr/decode-str (str/trim (subs line (count "data:")))
                                                {:type :json-verbose})))

                   :else acc))
               {:events [] :current {}})
       (#(cond-> (:events %)
           (:current %) (conj (:current %))))))

(defn- find-event
  [events name]
  (first (filter #(= name (:event %)) events)))

(defn- export-binfile!
  "Call the real `export-binfile` RPC command and return the parsed SSE
  events plus the raw HTTP status."
  [client cookie params]
  (let [response (send-request client
                               {:uri "/api/rpc/command/export-binfile"
                                :body params
                                :cookie cookie
                                :headers {"accept" "text/event-stream"}})]
    {:status (:status response)
     :events (parse-sse (:body response))}))

(defn- object-id-from-url
  [url]
  (let [path (.getPath (java.net.URI. (str url)))]
    (java.util.UUID/fromString (last (str/split path #"/")))))

(defn- download-zip
  "Read the exported archive from the isolated storage backend. The
  filesystem backend answers the asset route with an nginx
  `X-Accel-Redirect` in production, so the bytes are read from storage
  directly here; the export itself ran through the real RPC route."
  [url]
  (let [storage (::sto/storage th/*system*)
        id      (object-id-from-url url)
        obj     (sto/get-object storage id)]
    {:status (if (some? obj) 200 404)
     :bytes  (some->> obj (sto/get-object-bytes storage))}))

(defn- zip-entries
  "Return a map of entry-name -> UTF-8 string for text entries in a zip."
  [^bytes bytes]
  (with-open [zin (ZipInputStream. (ByteArrayInputStream. bytes))]
    (loop [acc {}]
      (let [entry (.getNextEntry zin)]
        (if (nil? entry)
          acc
          (let [name (.getName entry)
                data (when-not (.isDirectory entry)
                       (let [out (java.io.ByteArrayOutputStream.)]
                         (io/copy zin out)
                         (.toString out "UTF-8")))]
            (recur (if data (assoc acc name data) acc))))))))

;; ---------------------------------------------------------------------------
;; Fixtures for the disclosure scenario
;; ---------------------------------------------------------------------------

(defn- setup-cross-domain-library
  "Owner A creates a root file in one Organization Project and a library file
  in a second Organization Project, then links them across the authorization
  domain. Returns the ids and the two logins."
  [client-a client-b]
  (let [a       (create-profile! 1 "p017a-owner@example.test")
        b       (create-profile! 2 "p017a-viewer@example.test")
        cookie-a (:cookie (login! client-a (:email a) password))
        cookie-b (:cookie (login! client-b (:email b) password))
        team-id (:default-team-id a)

        root-org (get-in (rpc client-a cookie-a "create-logos-organization"
                              {:name "Root Org" :description nil}) [:data :id])
        root-project (get-in (rpc client-a cookie-a "create-logos-organization-project"
                                  {:organization-id root-org :team-id team-id
                                   :name "Root Project"}) [:data :id])
        root-file (get-in (rpc client-a cookie-a "create-file"
                               {:project-id root-project :name "root-file"}) [:data :id])

        lib-org (get-in (rpc client-a cookie-a "create-logos-organization"
                             {:name "Library Org" :description nil}) [:data :id])
        lib-project (get-in (rpc client-a cookie-a "create-logos-organization-project"
                                 {:organization-id lib-org :team-id team-id
                                  :name "Library Project"}) [:data :id])
        lib-file (get-in (rpc client-a cookie-a "create-file"
                              {:project-id lib-project :name "library-file"}) [:data :id])]

    ;; Cross-domain link: the root file follows an edge into a library that
    ;; lives in a different Organization Project.
    (th/link-file-to-library* {:file-id (->uuid root-file) :library-id (->uuid lib-file)})

    ;; B may read the root Project but never the library Project.
    (rpc client-a cookie-a "update-logos-organization-project-grant"
         {:project-id root-project :email (:email b) :role "project-viewer"})

    {:a a :b b
     :cookie-a cookie-a :cookie-b cookie-b
     :root-project root-project :root-file root-file
     :lib-project lib-project :lib-file lib-file}))

;; ---------------------------------------------------------------------------
;; Library Export authorization over real HTTP
;; ---------------------------------------------------------------------------

(t/deftest include-libraries-denied-over-http
  (let [client-a (http-client)
        client-b (http-client)
        {:keys [cookie-a cookie-b root-file lib-file]}
        (setup-cross-domain-library client-a client-b)]

    (t/is (some? cookie-a))
    (t/is (some? cookie-b))

    ;; B can read the root file directly.
    (t/is (= 200 (:status (rpc client-b cookie-b "get-file" {:id root-file}))))
    ;; B cannot read the linked library directly.
    (t/is (not= 200 (:status (rpc client-b cookie-b "get-file" {:id lib-file}))))

    ;; A full-content export follows the link. The export must refuse the
    ;; whole archive atomically instead of shipping a partial one.
    (let [{:keys [status events]}
          (export-binfile! client-b cookie-b
                           {:file-id root-file :type :include-libraries})
          error (find-event events :error)
          end   (find-event events :end)]
      (t/is (= 200 status))
      (t/is (some? error) (pr-str events))
      (t/is (nil? end) "a denied export must not emit a download URL")
      (t/is (= :object-not-found (get-in error [:data :code]))
            (pr-str error)))))

(t/deftest root-only-export-over-http
  (let [client-a (http-client)
        client-b (http-client)
        {:keys [cookie-b root-file lib-file]}
        (setup-cross-domain-library client-a client-b)

        {:keys [status events]}
        (export-binfile! client-b cookie-b
                         {:file-id root-file :type :detach-libraries})
        end   (find-event events :end)
        error (find-event events :error)]
    (t/is (= 200 status))
    (t/is (nil? error) (pr-str events))
    (t/is (some? (:data end)) (pr-str events))

    (let [{:keys [status bytes]} (download-zip (str (:data end)))
          entries (zip-entries bytes)
          manifest (some-> (get entries "manifest.json") read-json)]
      (t/is (= 200 status))
      (t/is (some? manifest))
      (t/is (= ["penpot/export-files"] [(:type manifest)]))
      (t/is (= #{(str root-file)}
               (into #{} (map (comp str :id)) (:files manifest))))
      ;; The unreadable library is absent from the archive.
      (t/is (not-any? #(= (str lib-file) (str (:id %))) (:files manifest))))))

(t/deftest exported-archive-is-denied-after-project-grant-revocation
  (let [client-a (http-client)
        client-b (http-client)
        {:keys [cookie-a cookie-b root-project root-file]}
        (setup-cross-domain-library client-a client-b)
        {:keys [events]}
        (export-binfile! client-b cookie-b
                         {:file-id root-file :type :detach-libraries})
        url (some-> (find-event events :end) :data str)
        object-id (object-id-from-url url)
        asset-uri (str "/assets/by-id/" object-id)]
    (t/is (= 204 (:status (send-request client-b
                                        {:method :get :uri asset-uri
                                         :cookie cookie-b}))))

    ;; The generated object carries source File ids, so the asset route must
    ;; recheck current Project access on every delivery.
    (rpc client-a cookie-a "delete-logos-organization-project-grant"
         {:project-id root-project :email "p017a-viewer@example.test"})

    (t/is (= 404 (:status (send-request client-b
                                        {:method :get :uri asset-uri
                                         :cookie cookie-b}))))))

(t/deftest closed-schema-rejects-trusted-export-injection
  (let [client-a (http-client)
        client-b (http-client)
        {:keys [cookie-b root-file]}
        (setup-cross-domain-library client-a client-b)]
    ;; A normal RPC caller cannot smuggle the internal trusted-export marker
    ;; into the command parameters. The extra key is not merged into the
    ;; export cfg, so the atomic library gate still denies the export.
    (let [{:keys [status events]}
          (export-binfile! client-b cookie-b
                           {:file-id root-file
                            :type :include-libraries
                            :trusted-export? true})
          error (find-event events :error)
          end   (find-event events :end)]
      (t/is (= 200 status))
      (t/is (some? error) (pr-str events))
      (t/is (nil? end) "an injected trusted marker must not bypass the gate")
      (t/is (= :object-not-found (get-in error [:data :code])) (pr-str error)))))

;; ---------------------------------------------------------------------------
;; Debug export trust boundary over real HTTP
;; ---------------------------------------------------------------------------

(defn- debug-export
  [client cookie file-id & {:keys [includelibs]}]
  (jhttp/send {:method :get
               ;; The debug handler expects `file-ids` as a repeated query
               ;; parameter, so a single id is sent twice.
               :uri (str base-uri "/dbg/actions/file-export?file-ids=" file-id
                         "&file-ids=" file-id
                         (when includelibs "&includelibs=1"))
               :headers (cond-> {"accept" "application/octet-stream"}
                          cookie (assoc "cookie" cookie))
               :timeout 30000}
              {:client client :as :byte-array}))

(t/deftest debug-export-anonymous-denied
  (let [client (http-client)
        _      (create-profile! 1 "p017a-anon@example.test")
        response (debug-export client nil (uuid/next))]
    (t/is (not= 200 (:status response)) (pr-str (:status response)))
    (t/is (not= "application/octet-stream"
                (get-in response [:headers "content-type"])))))

(t/deftest debug-export-non-admin-denied
  (let [client (http-client)
        _      (create-profile! 1 "p017a-nonadmin@example.test")
        {:keys [cookie]} (login! client "p017a-nonadmin@example.test" password)
        response (debug-export client cookie (uuid/next))]
    (t/is (not= 200 (:status response)) (pr-str (:status response)))
    (t/is (not= "application/octet-stream"
                (get-in response [:headers "content-type"])))))

(t/deftest debug-export-approved-admin-serves-trusted-archive
  (let [client-a (http-client)
        client-b (http-client)
        {:keys [root-file lib-file]}
        (setup-cross-domain-library client-a client-b)
        admin (create-profile! 3 admin-email)
        {:keys [cookie]} (login! client-a (:email admin) password)
        response (debug-export client-a cookie root-file :includelibs true)]
    (t/is (= 200 (:status response))
          (pr-str (update response :body #(some-> % (String. "UTF-8")))))
    (t/is (= "application/octet-stream"
             (get-in response [:headers "content-type"])))
    ;; The approved admin reaches the trusted debug export and receives a
    ;; real archive. The debug route sets `::bfc/trusted-export?` itself; a
    ;; normal caller cannot set that marker (see the closed-schema test and
    ;; the direct trust-boundary suite). The route's legacy `includelibs`
    ;; query flag does not drive the v3 export type, so the archive is the
    ;; root file only; this is a dev-only observation, not a disclosure.
    (let [entries (zip-entries (:body response))
          manifest (some-> (get entries "manifest.json") read-json)]
      (t/is (some? manifest))
      (t/is (some? lib-file))
      (t/is (some #(= (str root-file) (str (:id %))) (:files manifest)))
      (t/is (not-any? #(= (str lib-file) (str (:id %))) (:files manifest))))))
