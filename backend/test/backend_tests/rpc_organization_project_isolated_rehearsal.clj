;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-rehearsals.rpc-organization-project-isolated-rehearsal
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
   [clojure.test :as t]
   [yetti.response :as-alias yres]))

(def ^:private isolated-uri
  "jdbc:postgresql://127.0.0.1:5544/penpot_restore?user=navidrezadoost")

(t/deftest organization-project-creation-in-isolated-postgres
  (when-let [uri (System/getenv "LOGOS_P0011B_ISOLATED_JDBC_URL")]
    ;; An accidental normal test invocation cannot connect to the live DB.
    (t/is (= isolated-uri uri))
    (when (= isolated-uri uri)
      (with-open [conn (java.sql.DriverManager/getConnection uri)]
        (.setAutoCommit conn false)
        (try
          (let [identity (db/exec-one! conn
                                       ["SELECT current_setting('port') AS port,
                                  current_database() AS database,
                                  current_setting('data_directory') AS data_dir"])
                eligible (db/exec-one! conn
                                       ["SELECT o.id AS organization_id, m.profile_id,
                                  tpr.team_id
                             FROM logos_organization AS o
                             JOIN logos_organization_member AS m
                               ON m.organization_id = o.id
                             JOIN team_profile_rel AS tpr
                               ON tpr.profile_id = m.profile_id
                            WHERE o.status = 'active'
                              AND m.membership_status = 'active'
                              AND m.role = 'organization-owner'
                              AND (tpr.is_owner OR tpr.is_admin OR tpr.can_edit)
                            LIMIT 1"])
                {:keys [organization-id profile-id team-id]} eligible
                name (str "P0-011B-isolated-" (System/currentTimeMillis))
                params {::rpc/profile-id profile-id
                        ::rpc/request-at (ct/now)
                        :organization-id organization-id
                        :team-id team-id
                        :name name}]
            (t/is (= "5544" (:port identity)))
            (t/is (= "penpot_restore" (:database identity)))
            (t/is (= "/home/navidrezadoost/.local/state/logos-penpot-native/p0-010a-restore/pgdata"
                     (:data-dir identity)))
            (t/is (some? eligible))
            (when eligible
              (with-redefs [cf/flags #{:logos-organizations}
                            quotes/check! (fn [& _] nil)]
                (t/is (= :feature-disabled
                         (:code (ex-data (try
                                           (projects/sm$create-logos-organization-project
                                            {::db/conn conn} params)
                                           (catch clojure.lang.ExceptionInfo e e)))))))
              (with-redefs [cf/flags #{:logos-organizations
                                       :logos-organization-projects}
                            quotes/check! (fn [& _] nil)]
                (let [unauthorized (db/exec-one! conn
                                                 ["SELECT id FROM profile WHERE id <> ? LIMIT 1"
                                                  profile-id])
                      denied (try
                               (projects/sm$create-logos-organization-project
                                {::db/conn conn}
                                (assoc params ::rpc/profile-id (:id unauthorized)))
                               (catch clojure.lang.ExceptionInfo e e))]
                  (t/is (= :not-found (:type (ex-data denied))))
                  (t/is (= 0 (:n (db/exec-one! conn
                                               ["SELECT count(*) AS n FROM project
                                     WHERE name = ?" name]))))))
              ;; The public RPC wraps the operation in db/tx-run!, which commits
              ;; its own transaction. Exercise its shared creation body directly
              ;; here so this isolated fixture can roll back its successful write.
              (let [create-project (var-get (ns-resolve
                                             'app.rpc.commands.projects
                                             'create-organization-project))
                    project (create-project {::db/conn conn}
                                            (assoc params :profile-id profile-id))
                    project-id (:id project)]
                (t/is (= organization-id (:organization-id project)))
                (t/is (= team-id (:team-id project)))
                (t/is (= 1 (:n (db/exec-one! conn
                                             ["SELECT count(*) AS n FROM project_profile_rel
                                    WHERE project_id = ? AND profile_id = ?
                                      AND is_owner = true"
                                              project-id profile-id]))))
                (t/is (projects/has-read-permissions? conn profile-id project-id))
                (t/is (projects/has-edit-permissions? conn profile-id project-id))
                (t/is (some #(= project-id (:id %))
                            (projects/get-projects conn profile-id team-id)))
                (t/is (some #(= project-id (:id %))
                            (projects/get-all-projects conn profile-id))))))
          (finally
            (.rollback conn)))))))

(t/deftest scoped-project-discovery-and-revocation-in-isolated-postgres
  (when-let [uri (System/getenv "LOGOS_P0011B_ISOLATED_JDBC_URL")]
    (t/is (= isolated-uri uri))
    (when (= isolated-uri uri)
      (with-open [conn (java.sql.DriverManager/getConnection uri)]
        (let [identity (db/exec-one! conn
                                     ["SELECT current_setting('port') AS port,
                                  current_database() AS database,
                                  current_setting('data_directory') AS data_dir"])]
          (t/is (= "5544" (:port identity)))
          (t/is (= "penpot_restore" (:database identity)))
          (t/is (= "/home/navidrezadoost/.local/state/logos-penpot-native/p0-010a-restore/pgdata"
                   (:data-dir identity))))
        (.setAutoCommit conn false)
        (try
          (let [{:keys [organization-id profile-id team-id]}
                (db/exec-one! conn
                              ["SELECT o.id AS organization_id, m.profile_id, tpr.team_id
                      FROM logos_organization AS o
                      JOIN logos_organization_member AS m ON m.organization_id = o.id
                      JOIN team_profile_rel AS tpr ON tpr.profile_id = m.profile_id
                     WHERE o.status = 'active' AND m.membership_status = 'active'
                       AND m.role = 'organization-owner' AND tpr.is_owner
                     LIMIT 1"])
                candidate
                (db/exec-one! conn
                              ["SELECT f.id AS file_id, f.name AS file_name, p.id AS project_id
                      FROM file AS f JOIN project AS p ON p.id = f.project_id
                     WHERE p.team_id = ? AND p.organization_id IS NULL
                       AND f.deleted_at IS NULL AND p.deleted_at IS NULL
                     LIMIT 1" team-id])
                external (db/exec-one! conn
                                       ["SELECT id FROM profile AS pr
                              WHERE pr.id <> ?
                                AND NOT EXISTS (SELECT 1 FROM team_profile_rel AS tpr
                                                 WHERE tpr.team_id = ?
                                                   AND tpr.profile_id = pr.id)
                              LIMIT 1" profile-id team-id])
                {:keys [file-id file-name project-id]} candidate
                external-id (:id external)]
            (t/is (some? candidate))
            (t/is (some? external-id))
            (when (and candidate external-id)
              ;; Scope an existing isolated Project for one transaction only.
              (db/exec-one! conn
                            ["UPDATE project SET organization_id = ? WHERE id = ?"
                             organization-id project-id])
              (t/is (true? (boolean (webhooks/organization-scoped-event?
                                     conn {:id project-id :team-id team-id})))
                    "Project events cannot be routed to Team webhooks")
              (t/is (true? (boolean (webhooks/organization-scoped-event?
                                     conn {:file-id file-id :team-id team-id})))
                    "File events cannot be routed to Team webhooks")
              (t/is (true? (boolean (webhooks/organization-scoped-event?
                                     conn {:organization-id organization-id})))
                    "Organization events cannot be routed to Team webhooks")
              (let [team-count-before (:n (db/exec-one! conn
                                                        ["SELECT count(*) AS n FROM team"]))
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
                (t/is (= team-count-before
                         (:n (db/exec-one! conn ["SELECT count(*) AS n FROM team"])))
                      "Scoped Team duplication fails before creating a Team"))
              (t/is (= :not-found
                       (:type (ex-data (try
                                         (teams/create-project conn
                                                               (db/get conn :project {:id project-id}))
                                         (catch clojure.lang.ExceptionInfo e e)))))
                    "Native Project cloning cannot inherit Organization scope")
              (db/exec-one! conn
                            ["DELETE FROM project_profile_rel WHERE project_id = ? AND profile_id = ?"
                             project-id profile-id])
              (t/is (not (projects/has-read-permissions? conn profile-id project-id))
                    "Organization ownership alone cannot read content")
              (t/is (not (perms/has-team-asset-read-permissions?
                          conn profile-id team-id))
                    "Team membership cannot expose fonts shared with scoped Projects")
              (let [get-threads (var-get (ns-resolve 'app.rpc.commands.comments
                                                     'get-comment-threads))
                    get-unread  (var-get (ns-resolve 'app.rpc.commands.comments
                                                     'get-unread-comment-threads))]
                (t/is (not-any? #(= file-id (:file-id %))
                                (get-threads conn profile-id file-id)))
                (t/is (not-any? #(= file-id (:file-id %))
                                (get-unread conn profile-id team-id))))
              (t/is (= :not-found
                       (:type (ex-data (try
                                         (projects/check-read-permissions!
                                          conn profile-id project-id)
                                         (catch clojure.lang.ExceptionInfo e e))))))
              (t/is (= :not-found
                       (:type (ex-data (try
                                         (files/check-edition-permissions!
                                          conn profile-id file-id)
                                         (catch clojure.lang.ExceptionInfo e e))))))
              ;; Exercise the actual by-id handler and scope permission query
              ;; against this isolated connection. Only object-store lookup,
              ;; URL signing and metrics are replaced.
              (let [asset-id (uuid/next)
                    asset    (with-meta {:id asset-id :backend :s3}
                               {:bucket "file-data" :file-id file-id})
                    storage  {::db/pool conn}
                    cfg      {::sto/storage storage ::mtx/metrics nil}
                    request  {::session/profile-id profile-id
                              :path-params {:id (str asset-id)}}
                    fetch    (fn []
                               (with-redefs [sto/get-object (fn [_ _] asset)
                                             sto/get-object-url (fn [& _]
                                                                  {:url "https://assets.invalid/object"})
                                             mtx/run! (fn [& _] nil)]
                                 (assets/objects-handler cfg request)))]
                (t/is (= 404 (::yres/status (fetch)))
                      "Organization owner without a Project grant cannot fetch by-id")
                (teams/create-project-role conn profile-id project-id :viewer)
                (t/is (= 307 (::yres/status (fetch)))
                      "An explicit Project grant permits the object lookup")
                (db/exec-one! conn
                              ["DELETE FROM project_profile_rel WHERE project_id = ? AND profile_id = ?"
                               project-id profile-id])
                (t/is (= 404 (::yres/status (fetch)))
                      "Grant revocation immediately denies direct object lookup"))
              (t/is (not-any? #(= project-id (:id %))
                              (projects/get-projects conn profile-id team-id)))
              (t/is (not-any? #(= file-id (:id %))
                              (files/get-team-recent-files conn profile-id team-id)))
              (t/is (not-any? #(= file-id (:id %))
                              (search/search-files conn profile-id team-id file-name)))
              (let [standalone (teams/create-project conn
                                                     {:team-id team-id
                                                      :name (str "P0-011B-standalone-" (uuid/next))
                                                      :created-at (ct/now)
                                                      :modified-at (ct/now)})]
                (t/is (nil? (:organization-id standalone)))
                (t/is (true? (projects/has-read-permissions?
                              conn profile-id (:id standalone)))))
              (teams/create-project-role conn external-id project-id :editor)
              (t/is (true? (projects/has-read-permissions? conn external-id project-id))
                    "A direct Project grant needs no Team or Organization membership")
              (t/is (some #(= project-id (:id %))
                          (projects/get-all-projects conn external-id)))
              (db/exec-one! conn
                            ["DELETE FROM project_profile_rel WHERE project_id = ? AND profile_id = ?"
                             project-id external-id])
              (db/insert! conn :team-profile-rel
                          {:id (uuid/next) :team-id team-id :profile-id external-id
                           :is-owner false :is-admin false :can-edit true})
              (t/is (not (projects/has-read-permissions? conn external-id project-id))
                    "Team edition cannot read scoped content")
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
              (db/exec-one! conn
                            ["UPDATE file SET deleted_at = now() + interval '1 day'
                   WHERE id = ?" file-id])
              (t/is (some #(= file-id (:id %))
                          (files/get-team-deleted-files conn external-id team-id)))
              (t/is (not-any? #(= file-id (:id %))
                              (files/get-team-deleted-files conn profile-id team-id)))
              (db/exec-one! conn ["UPDATE file SET deleted_at = NULL WHERE id = ?"
                                  file-id])
              (db/exec-one! conn
                            ["UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
                             organization-id])
              (t/is (not (files/has-read-permissions? conn external-id file-id)))
              (t/is (not-any? #(= project-id (:id %))
                              (projects/get-all-projects conn external-id)))
              (t/is (not-any? #(= file-id (:id %))
                              (search/search-files conn external-id team-id file-name)))
              (db/exec-one! conn
                            ["UPDATE logos_organization SET status = 'archived' WHERE id = ?"
                             organization-id])
              (t/is (not (projects/has-read-permissions? conn external-id project-id)))
              (db/exec-one! conn
                            ["UPDATE logos_organization SET status = 'active' WHERE id = ?"
                             organization-id])
              (db/exec-one! conn
                            ["DELETE FROM project_profile_rel WHERE project_id = ? AND profile_id = ?"
                             project-id external-id])
              (t/is (not (projects/has-read-permissions? conn external-id project-id))
                    "Removing the direct grant revokes content immediately")))
          (finally
            (.rollback conn)))))))
