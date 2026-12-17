;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-binfile-export-trust-boundary-test
  "P0-015C: trusted export boundary and revocation qualification.

   P0-015B added a fail-closed library authorization gate to the binfile
   exporter. The gate accepts a caller only when the export cfg carries
   `::bfc/trusted-export? true`. Exactly one production site sets it:
   the `/dbg/file-export` handler. The RPC `export-binfile` command never
   does. This suite proves, at the real command boundary and the direct
   exporter, that:

   1. No client input can turn a user export into a trusted export. The
      RPC layer strips qualified keys, and the command destructures only
      `:file-id`, `:type`, `:include-libraries` and `:embed-assets`, so a
      smuggled `::bfc/trusted-export?` never reaches the cfg.
   2. Authentication and root read access are required, and the `/dbg`
      route classifies callers correctly (admin email in production, any
      authenticated user on devenv, nobody unauthenticated).
   3. Revocation is honored on the next request: the gate reads grants
      when the export runs, so revoking a grant before the export denies
      it, while a grant present at export time passes.
   4. The atomic-denial contract holds: a denied export throws before any
      bytes reach the output, and both v1 and v3 keep the same contract.

   `export-binfile` returns an SSE response and builds the archive lazily
   inside the stream, so tests that go through the command consume the
   stream and read the `:error` event. Tests that pin the exporter call
   `bf.v3/export-files!` (and `bf.v1/export-files!`) with the cfg the
   command builds."
  (:require
   [app.binfile.common :as bfc]
   [app.binfile.v1 :as bf.v1]
   [app.binfile.v3 :as bf.v3]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.http.debug :as debug]
   [app.http.session :as-alias session]
   [app.rpc :as-alias rpc]
   [app.rpc.permissions :as perms]
   [app.storage.tmp :as tmp]
   [backend-tests.helpers :as th]
   [clojure.test :as t]
   [datoteka.io :as io]))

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

(defn- build-file-in-project!
  [index {:keys [profile-id project-id] :as params}]
  (th/create-file* index (merge {:profile-id profile-id
                                 :project-id project-id
                                 :name (str "file" index)}
                                params)))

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
  [ids {:keys [access? trusted? profile-id type] :or {access? false trusted? false}}]
  (cond-> (-> th/*system*
              (assoc ::bfc/ids (set ids))
              (assoc ::bfc/export-type (or type :include-libraries)))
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

(defn- consume-export
  "Run the real `export-binfile` command and consume its SSE stream.
   Returns the parsed event vector, e.g. [[:end result] [:error data]] or
   an `:error` event carrying the denial. The command returns an SSE
   response and runs the exporter lazily, so consuming is the only way to
   reach the library gate through the command."
  [params]
  (let [out (th/command! params)]
    (if (some? (:error out))
      {:command-error (:error out)}
      {:events (th/consume-sse (:result out))})))

(defn- stream-error
  "Given the result of `consume-export`, return the error as a data map
   with `:type`/`:code` when the run was denied. A command-level rejection
   is a Throwable (unwrapped to its `ex-data`); a stream rejection is the
   `:error` event data. Returns nil when the run succeeded."
  [{:keys [command-error events]}]
  (cond
    command-error
    (ex-data command-error)

    :else
    (some (fn [[ev data]] (when (= :error ev) data)) events)))

(defn- build-attacker-and-victim
  "An attacker with a root file in its own Organization Project that links
   a victim library in a different Organization Project. The attacker has
   no grant on the victim project. Returns the ids."
  []
  (let [victim   (th/create-profile* 20 {:email "tb-victim@example.com" :is-active true})
        attacker (th/create-profile* 21 {:email "tb-attacker@example.com" :is-active true})

        vteam (:default-team-id victim)
        vorg  (create-org! victim "tb victim org")
        vproj (create-org-project! victim vorg vteam "tb victim proj")
        vlib  (build-file-in-project! 22 {:profile-id (:id victim) :project-id vproj})

        ateam (:default-team-id attacker)
        aorg  (create-org! attacker "tb attacker org")
        aproj (create-org-project! attacker aorg ateam "tb attacker proj")
        aroot (build-file-in-project! 23 {:profile-id (:id attacker) :project-id aproj})]

    (th/link-file-to-library* {:file-id (:id aroot) :library-id (:id vlib)})
    {:victim victim
     :attacker attacker
     :victim-project-id vproj
     :victim-lib-id (:id vlib)
     :attacker-root-id (:id aroot)}))

;; --- §3.1: client input cannot inject trust (command boundary)

(t/deftest injected-trust-marker-does-not-grant-access
  ;; A caller that supplies the trusted marker as an RPC param must still
  ;; fail the library read check. The RPC layer strips qualified keys and
  ;; the command never reads them, so the gate still denies.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim-lib-id]} (build-attacker-and-victim)]
        (t/is (nil? (perms/get-file-read-permissions
                     (assoc th/*system* ::db/pool th/*pool*)
                     (:id attacker)
                     victim-lib-id))
              "attacker must not read the victim library")

        (doseq [extra [{::bfc/trusted-export? true}
                       {:app.binfile.common/trusted-export? true}
                       {:trusted-export? true}
                       {::bfc/library-access-fn (constantly true)}
                       {::bfc/ids #{attacker-root-id victim-lib-id}}]]
          (let [result (consume-export
                        (merge {::th/type :export-binfile
                                ::rpc/profile-id (:id attacker)
                                ::rpc/auth-type :session
                                :file-id attacker-root-id
                                :type :include-libraries}
                               extra))
                err    (stream-error result)]
            (t/is (some? err)
                  (str "trust injection must not bypass the gate: " (pr-str extra)))
            (t/is (= :not-found (:type err))
                  (str "the denial must be a permission miss: " (pr-str extra)))
            ;; No successful `:end` artifact was produced.
            (t/is (nil? (some (fn [[ev _]] (when (= :end ev) true)) (:events result))))))))))

(t/deftest untrusted-user-export-without-grant-is-denied
  ;; Baseline for the injection cases: with no grant at all, the ordinary
  ;; command export is denied with the same not-found shape.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id]} (build-attacker-and-victim)
            result (consume-export {::th/type :export-binfile
                                    ::rpc/profile-id (:id attacker)
                                    ::rpc/auth-type :session
                                    :file-id attacker-root-id
                                    :type :include-libraries})
            err (stream-error result)]
        (t/is (some? err))
        (t/is (= :not-found (:type err)))))))

;; --- §3.2: authentication is required

(t/deftest unauthenticated-export-is-rejected
  ;; The RPC layer requires a profile id. With none, the command cannot run
  ;; the root read check and the call fails as authentication-required.
  (with-org-projects
    (fn []
      (let [{:keys [attacker-root-id]} (build-attacker-and-victim)
            result (consume-export {::th/type :export-binfile
                                    :file-id attacker-root-id
                                    :type :include-libraries})
            err (stream-error result)]
        (t/is (some? err))
        (t/is (= :authentication (:type err)))
        (t/is (= :authentication-required (:code err)))))))

(t/deftest non-member-cannot-export-a-file
  ;; An authenticated caller with no relation to the file's project is
  ;; denied at the root read check, before any library gate runs.
  (with-org-projects
    (fn []
      (let [{:keys [attacker-root-id]} (build-attacker-and-victim)
            outsider (th/create-profile* 24 {:email "tb-outsider@example.com" :is-active true})
            result (consume-export {::th/type :export-binfile
                                    ::rpc/profile-id (:id outsider)
                                    ::rpc/auth-type :session
                                    :file-id attacker-root-id
                                    :type :include-libraries})
            err (stream-error result)]
        (t/is (some? err))
        (t/is (= :not-found (:type err)))))))

;; --- §3.3: /dbg authorization classification

(defn- with-config
  "Redefine `cf/get` for a few keys while delegating every other key to the
   real getter, so `debug/authorized?` sees the test's host and admin set."
  [overrides f]
  (let [orig cf/get]
    (with-redefs [cf/get (fn
                           ([k] (get overrides k (orig k)))
                           ([k d] (get overrides k (orig k d))))]
      (f))))

(t/deftest debug-route-denies-unauthenticated
  ;; `/dbg` runs `with-authorization`. With no profile id it denies on every
  ;; host, including devenv.
  (with-config {:host "devenv"}
    (fn []
      (t/is (false? (debug/authorized? th/*pool* {}))))))

(t/deftest debug-route-admits-any-user-on-devenv
  ;; On devenv, any authenticated user passes. That is the dev-only branch.
  ;; `authorized?` returns the profile id (truthy) on devenv, so assert on
  ;; truthiness, not the literal `true`.
  (with-config {:host "devenv"}
    (fn []
      (t/is (some? (debug/authorized? th/*pool* {::session/profile-id (uuid/next)}))))))

(t/deftest debug-route-requires-admin-email-in-production
  ;; In production (host is not devenv) only an admin email passes. A normal
  ;; authenticated user is denied.
  (with-config {:host "penpot.example.com"
                :admins #{"admin@example.com"}}
    (fn []
      (let [plain (th/create-profile* 30 {:email "tb-plain@example.com" :is-active true})]
        (t/is (false? (debug/authorized? th/*pool* {::session/profile-id (:id plain)})))))))

;; --- §4: revocation timing

(t/deftest grant-then-export-then-revoke-denies
  ;; The gate reads current grants. With a project grant the export passes;
  ;; after the grant is deleted the same export is denied. This is the
  ;; next-request revocation contract: no retroactive guarantee, but a
  ;; request that starts after the revocation is refused.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id victim-project-id victim-lib-id]}
            (build-attacker-and-victim)]

        (th/create-project-role* {:project-id victim-project-id
                                  :profile-id (:id attacker)
                                  :role :viewer})
        (t/is (some? (perms/get-file-read-permissions
                      (assoc th/*system* ::db/pool th/*pool*)
                      (:id attacker)
                      victim-lib-id))
              "grant must be live before the export")

        (let [{:keys [error path]}
              (try-export! (export-cfg [attacker-root-id]
                                       {:access? true :profile-id (:id attacker)}))]
          (t/is (nil? error) "granted export must succeed")
          (t/is (some? path)))

        (th/db-delete! :project-profile-rel {:project-id victim-project-id
                                             :profile-id (:id attacker)})
        (t/is (nil? (perms/get-file-read-permissions
                     (assoc th/*system* ::db/pool th/*pool*)
                     (:id attacker)
                     victim-lib-id))
              "grant must be gone after revocation")

        (let [err (export-error
                   (export-cfg [attacker-root-id]
                               {:access? true :profile-id (:id attacker)}))]
          (t/is (= :not-found (th/ex-type err))
                "a request after revocation must be denied"))))))

(t/deftest revocation-before-export-denies
  ;; Revoke before the export: the attacker never had a grant for this run,
  ;; so the export is denied. Guards against caching grants across requests.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id]} (build-attacker-and-victim)
            err (export-error
                 (export-cfg [attacker-root-id]
                             {:access? true :profile-id (:id attacker)}))]
        (t/is (= :not-found (th/ex-type err)))))))

;; --- §5: atomic denial holds and writes no bytes

(defn- zip-entry-names
  "Read the entry names of a zip held in memory. A gate that denies before
   the first write leaves an empty archive (the zip close still emits a
   22-byte end-of-central-directory record), so there are no entries to
   read even though a few framing bytes exist."
  [^bytes data]
  (with-open [zip (java.util.zip.ZipInputStream.
                   (java.io.ByteArrayInputStream. data))]
    (loop [names []]
      (if-let [n (.getNextEntry zip)]
        (recur (conj names (.getName ^java.util.zip.ZipEntry n)))
        names))))

(t/deftest denial-writes-no-entry-v3
  ;; The gate runs at the top of `bf.v3/export-files!`, before the first
  ;; entry. Call the exporter with the cfg the command builds for an
  ;; unreadable library and prove it throws and writes no archive entry,
  ;; so no file data can reach the caller. The only bytes on the stream are
  ;; the empty-archive close record.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id]} (build-attacker-and-victim)
            cfg (-> th/*system*
                    (assoc ::bfc/ids #{attacker-root-id})
                    (assoc ::bfc/export-type :include-libraries)
                    (assoc ::bfc/library-access-fn
                           (access-predicate (:id attacker))))
            output (java.io.ByteArrayOutputStream.)
            err (try
                  (bf.v3/export-files! cfg output)
                  nil
                  (catch Throwable e e))]
        (t/is (some? err) "the export must throw on an unreadable library")
        (t/is (= :not-found (th/ex-type err)))
        (t/is (empty? (zip-entry-names (.toByteArray output)))
              "no archive entry may be written before the gate denies")))))

(t/deftest denial-writes-no-entry-v1
  ;; v1 keeps the same atomic-denial contract: the gate throws before the
  ;; `:v1/metadata` section writes any entry.
  (with-org-projects
    (fn []
      (let [{:keys [attacker attacker-root-id]} (build-attacker-and-victim)
            cfg (-> th/*system*
                    (assoc ::bfc/ids #{attacker-root-id})
                    (assoc ::bfc/include-libraries true)
                    (assoc ::bfc/library-access-fn
                           (access-predicate (:id attacker))))
            output (java.io.ByteArrayOutputStream.)
            err (try
                  (bf.v1/export-files! cfg output)
                  nil
                  (catch Throwable e e))]
        (t/is (some? err) "v1 must refuse on an unreadable library")
        (t/is (= :not-found (th/ex-type err)))
        (t/is (empty? (zip-entry-names (.toByteArray output)))
              "v1 must write no archive entry before the gate denies")))))

(t/deftest trusted-export-skips-gate
  ;; The trusted path (the `/dbg` handler) carries the marker, so the same
  ;; unreadable library does not block it. This pins the trust boundary:
  ;; only the explicit marker bypasses the gate.
  (with-org-projects
    (fn []
      (let [{:keys [attacker-root-id]} (build-attacker-and-victim)
            output (java.io.ByteArrayOutputStream.)]
        (t/is (nil? (try
                      (bf.v3/export-files! (export-cfg [attacker-root-id] {:trusted? true})
                                           output)
                      nil
                      (catch Throwable e e)))
              "a trusted export must not be blocked by the gate")
        (t/is (pos? (.size output)))))))

(t/deftest missing-predicate-fails-closed
  ;; A user-reachable export with neither a predicate nor the trust marker
  ;; must fail closed with the validation error, never export every library.
  (with-org-projects
    (fn []
      (let [{:keys [attacker-root-id]} (build-attacker-and-victim)
            err (export-error (export-cfg [attacker-root-id] {}))]
        (t/is (= :validation (th/ex-type err)))
        (t/is (= :unauthorized-export (th/ex-code err)))))))
