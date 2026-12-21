;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-organization-project-p0011b-disposable-test
  "P0-011B disposable authorization coverage.

  Every fixture is created in the run-owned database. The historical restore
  rehearsal lives in a separate namespace and is not auto-discovered by the
  normal `.*-test$` Kaocha pattern."
  (:require
   [app.binfile.common :as-alias bfc]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.http.assets :as assets]
   [app.http.session :as-alias session]
   [app.loggers.webhooks :as webhooks]
   [app.metrics :as mtx]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.comments]
   [app.rpc.commands.files :as files]
   [app.rpc.commands.management :as management]
   [app.rpc.commands.projects :as projects]
   [app.rpc.commands.search :as search]
   [app.rpc.commands.teams :as teams]
   [app.rpc.permissions :as perms]
   [app.rpc.quotes :as quotes]
   [app.storage :as sto]
   [backend-tests.helpers :as th]
   [backend-tests.logos-merge-fixtures :as fx]
   [clojure.string :as str]
   [clojure.test :as t]
   [yetti.response :as-alias yres])
  (:import
   java.sql.DriverManager))

(def ^:private expected-database "penpot_p0011b_qa1")
(def ^:private expected-uri
  "postgresql://postgres:5432/penpot_p0011b_qa1")
(def ^:private expected-redis-uri "redis://redis/14")
(def ^:private database-uri (System/getenv "PENPOT_P0011B_DATABASE_URI"))
(def ^:private database-user (System/getenv "PENPOT_P0011B_DATABASE_USERNAME"))
(def ^:private database-password (System/getenv "PENPOT_P0011B_DATABASE_PASSWORD"))
(def ^:private redis-uri (System/getenv "PENPOT_P0011B_REDIS_URI"))

(defn- validate-isolated-target!
  "Fail before fixture creation when the target is not the CI-owned service."
  []
  (when-not (= "1" (System/getenv "PENPOT_P0011B_ENABLE"))
    (throw (ex-info "Set PENPOT_P0011B_ENABLE=1 for disposable P0011B tests" {})))
  (when-not (= "true" (System/getenv "PENPOT_TEST_DATABASE_DISPOSABLE"))
    (throw (ex-info "P0011B requires disposable database authorization" {})))
  (when-not (= "true" (System/getenv "PENPOT_QA_ALLOW_DESTRUCTIVE_RESET"))
    (throw (ex-info "P0011B requires explicit destructive reset authorization" {})))
  (when-not (= expected-uri database-uri)
    (throw (ex-info "P0011B requires its designated database URI" {})))
  (when-not (= expected-redis-uri redis-uri)
    (throw (ex-info "P0011B requires its designated Valkey logical database" {})))
  (when (str/includes? (or database-uri "") "127.0.0.1")
    (throw (ex-info "P0011B refuses a loopback or developer database target" {})))
  (with-open [socket (java.net.Socket. "redis" 6379)
              writer (java.io.BufferedWriter.
                      (java.io.OutputStreamWriter. (.getOutputStream socket)))
              reader (java.io.BufferedReader.
                      (java.io.InputStreamReader. (.getInputStream socket)))]
    (.write writer "SELECT 14\r\nPING\r\n")
    (.flush writer)
    (when-not (= "+OK" (.readLine reader))
      (throw (ex-info "Could not select the designated P0011B Valkey database" {})))
    (when-not (= "+PONG" (.readLine reader))
      (throw (ex-info "P0011B Valkey readiness check failed" {}))))
  (with-open [conn (DriverManager/getConnection (str "jdbc:" database-uri)
                                                database-user database-password)
              stmt (.createStatement conn)
              rs (.executeQuery stmt
                                "SELECT current_database() AS database,
                                        current_setting('server_version_num') AS version")]
    (when-not (.next rs)
      (throw (ex-info "Could not verify P0011B database identity" {})))
    (when-not (= expected-database (.getString rs "database"))
      (throw (ex-info "Refusing an unexpected P0011B database" {})))
    (when (< (Long/parseLong (.getString rs "version")) 180000)
      (throw (ex-info "P0011B requires PostgreSQL 18 or newer" {})))))

(defn- init-p0011b! [next]
  (validate-isolated-target!)
  (th/init-config [:enable-logos-branches
                   :enable-logos-organizations
                   :enable-logos-organization-projects]
                  #(th/init-system next)))

(t/use-fixtures :once init-p0011b!)

(defn- p0011b-fixture [f]
  (validate-isolated-target!)
  ((th/serial fx/reset-database th/clean-storage) f))

(t/use-fixtures :each p0011b-fixture)

(defn- fresh-profile! [id email]
  (th/create-profile* id {:id (uuid/next) :email email :is-active true}))

(defn- fresh-state!
  []
  (let [owner   (fresh-profile! 1 "p0011b-owner@example.test")
        editor  (fresh-profile! 2 "p0011b-editor@example.test")
        outsider (fresh-profile! 3 "p0011b-outsider@example.test")
        team    (:result (th/command! {::th/type :create-team
                                       ::rpc/profile-id (:id owner)
                                       :name (str "P0011B Team " (uuid/next))}))
        _       (th/create-team-role* {:team-id (:id team)
                                       :profile-id (:id editor)
                                       :role :editor})
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name (str "P0011B Org " (uuid/next))
                                       :description "disposable"}))
        project (:result (th/command!
                          {::th/type :create-logos-organization-project
                           ::rpc/profile-id (:id owner)
                           :organization-id (:id org)
                           :team-id (:id team)
                           :name (str "P0011B Project " (uuid/next))}))
        file    (fx/create-file! owner (:id project)
                                 (str "p0011b-file-" (uuid/next)))]
    {:owner owner :editor editor :outsider outsider :team team :org org
     :project project :file file}))

(defn- with-conn
  [f]
  (with-open [conn (db/open th/*system*)]
    (f conn)))

(defn- denied?
  [f]
  (try
    (f)
    false
    (catch clojure.lang.ExceptionInfo e
      (= :not-found (:type (ex-data e))))))

(t/deftest p0011b-creation-governance-and-discovery
  (let [{:keys [owner editor outsider team org project]} (fresh-state!)]
    (with-conn
      (fn [conn]
        (let [create-organization-project projects/sm$create-logos-organization-project
              params {:organization-id (:id org)
                      :team-id (:id team)
                      :name "P0011B created"
                      ::rpc/request-at (ct/now)}
              disabled (with-redefs [cf/flags #{:logos-organizations}
                                     quotes/check! (fn [& _] nil)]
                         (try
                           (create-organization-project
                            {::db/conn conn}
                            (assoc params ::rpc/profile-id (:id owner)))
                           nil
                           (catch clojure.lang.ExceptionInfo e e)))
              denied (try
                       (with-redefs [cf/flags #{:logos-organizations
                                                :logos-organization-projects}
                                     quotes/check! (fn [& _] nil)]
                         (create-organization-project
                          {::db/conn conn}
                          (assoc params ::rpc/profile-id (:id editor))))
                       nil
                       (catch clojure.lang.ExceptionInfo e e))]
          (t/is (= :feature-disabled (:code (ex-data disabled))))
          (t/is (= :not-found (:type (ex-data denied))))
          (t/is (= 1 (:n (db/exec-one! conn
                                       ["SELECT count(*) AS n FROM project
                                          WHERE id = ?" (:id project)]))))
          (t/is (= (:id org) (:organization-id project)))
          (t/is (= (:id team) (:team-id project)))
          (t/is (projects/has-read-permissions? conn (:id owner) (:id project)))
          (t/is (projects/has-edit-permissions? conn (:id owner) (:id project)))
          (t/is (some #(= (:id project) (:id %))
                      (projects/get-projects conn (:id owner) (:id team))))
          (t/is (some #(= (:id project) (:id %))
                      (projects/get-all-projects conn (:id owner))))
          (t/is (not (projects/has-read-permissions? conn (:id editor) (:id project))))
          (t/is (not (projects/has-read-permissions? conn (:id outsider) (:id project))))
          (t/is (nil? (:organization-id
                       (teams/create-project conn
                                             {:team-id (:id team)
                                              :name "P0011B standalone"
                                              :created-at (ct/now)
                                              :modified-at (ct/now)}))))
          (t/is (true? (projects/has-read-permissions?
                        conn (:id owner) (:id project))))
          (t/is (= 0 (:n (db/exec-one! conn
                                       ["SELECT count(*) AS n FROM project_profile_rel
                                          WHERE project_id = ? AND profile_id = ?"
                                        (:id project) (:id editor)])))))))))

(t/deftest p0011b-search-includes-organization-governance-access
  (let [{:keys [owner outsider team org project file]} (fresh-state!)]
    ;; The Organization admin is a Team viewer, so the Search RPC's Team
    ;; boundary is satisfied without granting Project access or edit rights.
    (th/create-team-role* {:team-id (:id team)
                           :profile-id (:id outsider)
                           :role :viewer})
    (with-conn
      (fn [conn]
        (db/insert! conn :logos-organization-member
                    {:id (uuid/next)
                     :organization-id (:id org)
                     :profile-id (:id outsider)
                     :role "organization-admin"
                     :membership-status "active"})
        (t/is (zero? (:n (db/exec-one! conn
                                       ["SELECT count(*) AS n FROM project_profile_rel
                                         WHERE project_id = ? AND profile_id = ?"
                                        (:id project) (:id outsider)]))))
        (db/exec-one! conn ["DELETE FROM project_profile_rel
                              WHERE project_id = ? AND profile_id = ?"
                            (:id project) (:id owner)])
        (t/is (= [(:id file)]
                 (mapv :id (search/search-files conn (:id owner) (:id team)
                                                (:name file)))))
        (t/is (= [(:id file)]
                 (mapv :id (search/search-files conn (:id outsider) (:id team)
                                                (:name file)))))
        (db/exec-one! conn ["UPDATE logos_organization_member
                              SET membership_status = 'removed'
                            WHERE organization_id = ? AND profile_id = ?"
                            (:id org) (:id outsider)])
        (t/is (empty? (search/search-files conn (:id outsider) (:id team)
                                           (:name file))))))))

(t/deftest p0011b-grants-scope-lifecycle-and-negative-access
  (let [{:keys [owner editor outsider team org project file]} (fresh-state!)]
    (with-conn
      (fn [conn]
        (let [project-id (:id project)
              file-id (:id file)
              team-id (:id team)
              org-id (:id org)
              outsider-id (:id outsider)
              get-threads (var-get (ns-resolve 'app.rpc.commands.comments
                                               'get-comment-threads))
              get-unread (var-get (ns-resolve 'app.rpc.commands.comments
                                              'get-unread-comment-threads))]
          (t/is (not (projects/has-read-permissions? conn (:id editor) project-id)))
          (t/is (denied? #(projects/check-read-permissions! conn outsider-id project-id)))
          (t/is (denied? #(files/check-edition-permissions! conn outsider-id file-id)))
          (t/is (not-any? #(= project-id (:id %))
                          (projects/get-projects conn outsider-id team-id)))
          (t/is (not-any? #(= file-id (:id %))
                          (files/get-team-recent-files conn outsider-id team-id)))
          (t/is (not-any? #(= file-id (:file-id %))
                          (get-threads conn outsider-id file-id)))
          (t/is (not-any? #(= file-id (:file-id %))
                          (get-unread conn outsider-id team-id)))
          (t/is (not-any? #(= file-id (:id %))
                          (search/search-files conn outsider-id team-id (:name file))))
          (teams/create-project-role conn outsider-id project-id :viewer)
          (t/is (projects/has-read-permissions? conn outsider-id project-id))
          (t/is (some #(= project-id (:id %))
                      (projects/get-all-projects conn outsider-id)))
          (db/exec-one! conn ["DELETE FROM project_profile_rel
                                WHERE project_id = ? AND profile_id = ?"
                              project-id outsider-id])
          (t/is (not (projects/has-read-permissions? conn outsider-id project-id)))
          (db/insert! conn :team-profile-rel
                      {:id (uuid/next) :team-id team-id :profile-id outsider-id
                       :is-owner false :is-admin false :can-edit true})
          (t/is (not (projects/has-read-permissions? conn outsider-id project-id)))
          (t/is (not-any? #(= project-id (:id %))
                          (projects/get-projects conn outsider-id team-id)))
          (teams/create-project-role conn outsider-id project-id :editor)
          (t/is (projects/has-edit-permissions? conn outsider-id project-id))
          (t/is (some #(= file-id (:id %))
                      (files/get-team-recent-files conn outsider-id team-id)))
          (db/exec-one! conn ["UPDATE file SET deleted_at = now() + interval '1 day'
                                WHERE id = ?" file-id])
          (t/is (some #(= file-id (:id %))
                      (files/get-team-deleted-files conn outsider-id team-id)))
          (db/exec-one! conn ["UPDATE file SET deleted_at = NULL WHERE id = ?" file-id])
          (db/exec-one! conn ["UPDATE logos_organization SET status = 'disabled'
                                WHERE id = ?" org-id])
          (t/is (not (files/has-read-permissions? conn outsider-id file-id)))
          (t/is (not (projects/has-read-permissions? conn outsider-id project-id)))
          (db/exec-one! conn ["UPDATE logos_organization SET status = 'archived'
                                WHERE id = ?" org-id])
          (t/is (not (projects/has-read-permissions? conn outsider-id project-id)))
          (db/exec-one! conn ["UPDATE logos_organization SET status = 'active'
                                WHERE id = ?" org-id])
          (t/is (denied? #(management/duplicate-project
                           {::db/conn conn}
                           {:profile-id outsider-id :project-id project-id})))
          (t/is (denied? #(management/move-project
                           {::db/conn conn}
                           {:profile-id outsider-id :team-id (uuid/next)
                            :project-id project-id}))))))))

(t/deftest p0011b-reconciled-scoped-boundaries
  (let [{:keys [owner outsider team org project file]} (fresh-state!)]
    (with-conn
      (fn [conn]
        (let [profile-id (:id owner)
              external-id (:id outsider)
              team-id (:id team)
              org-id (:id org)
              project-id (:id project)
              file-id (:id file)
              file-name (:name file)
              get-threads (var-get (ns-resolve 'app.rpc.commands.comments
                                               'get-comment-threads))
              get-unread (var-get (ns-resolve 'app.rpc.commands.comments
                                              'get-unread-comment-threads))]
          ;; Organization-scoped events must not be routed as Team events.
          (t/is (true? (boolean (webhooks/organization-scoped-event?
                                 conn {:id project-id :team-id team-id}))))
          (t/is (true? (boolean (webhooks/organization-scoped-event?
                                 conn {:file-id file-id :team-id team-id}))))
          (t/is (true? (boolean (webhooks/organization-scoped-event?
                                 conn {:organization-id org-id}))))

          ;; Organization scope cannot be cloned into a native Project or Team.
          (let [team-count (:n (db/exec-one! conn ["SELECT count(*) AS n FROM team"]))
                duplicate-project-error
                (try
                  (management/duplicate-project
                   {::db/conn conn ::bfc/timestamp (ct/now)}
                   {:profile-id profile-id :project-id project-id})
                  nil
                  (catch clojure.lang.ExceptionInfo e e))
                duplicate-team-error
                (try
                  (management/duplicate-team
                   {::db/conn conn ::bfc/timestamp (ct/now)}
                   :profile-id nil :team-id team-id)
                  nil
                  (catch clojure.lang.ExceptionInfo e e))
                move-error
                (try
                  (management/move-project
                   {::db/conn conn}
                   {:profile-id profile-id :team-id (uuid/next)
                    :project-id project-id})
                  nil
                  (catch clojure.lang.ExceptionInfo e e))]
            (t/is (= :not-found (:type (ex-data duplicate-project-error))))
            (t/is (= :not-found (:type (ex-data duplicate-team-error))))
            (t/is (= :not-found (:type (ex-data move-error))))
            (t/is (= team-count
                     (:n (db/exec-one! conn ["SELECT count(*) AS n FROM team"]))))
            (t/is (= :not-found
                     (:type (ex-data (try
                                       (teams/create-project
                                        conn (db/get conn :project {:id project-id}))
                                       (catch clojure.lang.ExceptionInfo e e))))))

            ;; Organization governance keeps the owner readable; an unrelated
            ;; profile without a direct grant remains denied.
            (t/is (true? (projects/has-read-permissions? conn profile-id project-id)))
            (t/is (not (projects/has-read-permissions? conn external-id project-id)))
            (t/is (not (perms/has-team-asset-read-permissions?
                        conn external-id team-id)))
            (t/is (not-any? #(= file-id (:file-id %))
                            (get-threads conn external-id file-id)))
            (t/is (not-any? #(= file-id (:file-id %))
                            (get-unread conn external-id team-id)))
            (t/is (denied? #(projects/check-read-permissions!
                             conn external-id project-id)))
            (t/is (denied? #(files/check-edition-permissions!
                             conn external-id file-id)))

            ;; The by-id asset handler follows the same Project grant boundary.
            (let [asset-id (uuid/next)
                  asset (with-meta {:id asset-id :backend :s3}
                          {:bucket "file-data" :file-id file-id})
                  cfg {::sto/storage {::db/pool conn} ::mtx/metrics nil}
                  request {::session/profile-id external-id
                           :path-params {:id (str asset-id)}}
                  fetch (fn []
                          (with-redefs [sto/get-object (fn [_ _] asset)
                                        sto/get-object-url (fn [& _]
                                                             {:url "https://assets.invalid/object"})
                                        mtx/run! (fn [& _] nil)]
                            (assets/objects-handler cfg request)))]
              (t/is (= 404 (::yres/status (fetch))))
              (teams/create-project-role conn external-id project-id :viewer)
              (t/is (contains? #{200 307} (::yres/status (fetch))))
              (db/exec-one! conn ["DELETE FROM project_profile_rel
                                  WHERE project_id = ? AND profile_id = ?"
                                  project-id external-id])
              (t/is (= 404 (::yres/status (fetch)))))
            (t/is (not-any? #(= project-id (:id %))
                            (projects/get-projects conn external-id team-id)))
            (t/is (not-any? #(= file-id (:id %))
                            (files/get-team-recent-files conn external-id team-id)))
            (t/is (not-any? #(= file-id (:id %))
                            (search/search-files conn external-id team-id file-name)))

            ;; Native projects remain valid, while direct grants work without
            ;; Team membership and Team membership alone remains insufficient.
            (let [standalone (teams/create-project conn
                                                   {:team-id team-id
                                                    :name (str "P0011B standalone " (uuid/next))
                                                    :created-at (ct/now)
                                                    :modified-at (ct/now)})]
              (t/is (nil? (:organization-id standalone)))
              (t/is (true? (projects/has-read-permissions?
                            conn profile-id (:id standalone)))))
            (teams/create-project-role conn external-id project-id :editor)
            (t/is (true? (projects/has-read-permissions? conn external-id project-id)))
            (t/is (some #(= project-id (:id %))
                        (projects/get-all-projects conn external-id)))
            (db/exec-one! conn ["DELETE FROM project_profile_rel
                                WHERE project_id = ? AND profile_id = ?"
                                project-id external-id])
            (db/insert! conn :team-profile-rel
                        {:id (uuid/next) :team-id team-id :profile-id external-id
                         :is-owner false :is-admin false :can-edit true})
            (t/is (not (projects/has-read-permissions? conn external-id project-id)))
            (t/is (not-any? #(= project-id (:id %))
                            (projects/get-projects conn external-id team-id)))
            (t/is (= (:n (db/exec-one! conn
                                       ["SELECT count(*) AS n FROM project
                                        WHERE team_id = ? AND organization_id IS NULL"
                                        team-id]))
                     (:projects (teams/get-team-stats conn external-id team-id))))
            (teams/create-project-role conn external-id project-id :editor)
            (t/is (true? (projects/has-read-permissions? conn external-id project-id)))
            (t/is (true? (projects/has-edit-permissions? conn external-id project-id)))
            (t/is (some #(= project-id (:id %))
                        (projects/get-projects conn external-id team-id)))
            (t/is (some #(= project-id (:id %))
                        (projects/get-all-projects conn external-id)))
            (t/is (some #(= file-id (:id %))
                        (files/get-team-recent-files conn external-id team-id)))
            (t/is (some #(= file-id (:id %))
                        (search/search-files conn external-id team-id file-name)))
            (t/is (some? (teams/get-team-stats conn external-id team-id)))
            (db/exec-one! conn ["UPDATE file SET deleted_at = now() + interval '1 day'
                                WHERE id = ?" file-id])
            (t/is (some #(= file-id (:id %))
                        (files/get-team-deleted-files conn external-id team-id)))
            (t/is (some #(= file-id (:id %))
                        (files/get-team-deleted-files conn profile-id team-id)))
            (db/exec-one! conn ["UPDATE file SET deleted_at = NULL WHERE id = ?" file-id])
            (db/exec-one! conn ["UPDATE logos_organization SET status = 'disabled'
                                WHERE id = ?" org-id])
            (t/is (not (files/has-read-permissions? conn external-id file-id)))
            (t/is (not-any? #(= project-id (:id %))
                            (projects/get-all-projects conn external-id)))
            (t/is (not-any? #(= file-id (:id %))
                            (search/search-files conn external-id team-id file-name)))
            (db/exec-one! conn ["UPDATE logos_organization SET status = 'archived'
                                WHERE id = ?" org-id])
            (t/is (not (projects/has-read-permissions? conn external-id project-id)))
            (db/exec-one! conn ["UPDATE logos_organization SET status = 'active'
                                WHERE id = ?" org-id])
            (db/exec-one! conn ["DELETE FROM project_profile_rel
                                WHERE project_id = ? AND profile_id = ?"
                                project-id external-id])
            (t/is (not (projects/has-read-permissions? conn external-id project-id)))))))))
