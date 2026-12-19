;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.migrations-logos-project-team-grants-test
  (:require
   [app.common.uuid :as uuid]
   [app.db :as db]
   [backend-tests.helpers :as th]
   [clojure.java.io :as io]
   [clojure.string :as cstr]
   [clojure.test :as t]
   [next.jdbc :as jdbc]))

(t/use-fixtures :once th/state-init)
(t/use-fixtures :each th/database-reset)

(defn- rejected-by-database?
  [conn sql]
  (let [savepoint (.setSavepoint conn)]
    (try
      (jdbc/execute! conn sql)
      (.releaseSavepoint conn savepoint)
      false
      (catch Exception _
        (.rollback conn savepoint)
        true))))

(defn- run-0170-in-isolated-schema!
  [check]
  (with-open [conn (db/open th/*pool*)]
    (.setAutoCommit conn false)
    (try
      (let [schema (-> (str "logos_team_grant_" (uuid/next))
                       (cstr/replace "-" ""))
            organization-id (uuid/next)
            other-organization-id (uuid/next)
            project-id (uuid/next)
            other-project-id (uuid/next)
            team-id (uuid/next)
            profile-id (uuid/next)]
        (jdbc/execute! conn [(str "CREATE SCHEMA \"" schema "\"")])
        (jdbc/execute! conn [(str "SET LOCAL search_path TO \"" schema "\"")])
        (jdbc/execute! conn ["CREATE TABLE profile (id uuid PRIMARY KEY)"])
        (jdbc/execute! conn ["CREATE TABLE logos_organization (id uuid PRIMARY KEY)"])
        (jdbc/execute! conn ["CREATE TABLE team (id uuid PRIMARY KEY)"])
        (jdbc/execute!
         conn
         ["CREATE TABLE project (
             id uuid PRIMARY KEY,
             organization_id uuid NULL REFERENCES logos_organization(id)
           )"])
        (jdbc/execute! conn ["INSERT INTO profile (id) VALUES (?)" profile-id])
        (jdbc/execute!
         conn
         ["INSERT INTO logos_organization (id) VALUES (?), (?)"
          organization-id other-organization-id])
        (jdbc/execute! conn ["INSERT INTO team (id) VALUES (?)" team-id])
        (jdbc/execute!
         conn
         ["INSERT INTO project (id, organization_id) VALUES (?, ?), (?, ?)"
          project-id organization-id other-project-id other-organization-id])
        (jdbc/execute!
         conn
         [(slurp (io/resource
                  "app/migrations/sql/0170-add-logos-project-team-grants.sql"))])
        (check conn {:organization-id organization-id
                     :other-organization-id other-organization-id
                     :project-id project-id
                     :other-project-id other-project-id
                     :team-id team-id
                     :profile-id profile-id}))
      (finally
        (.rollback conn)))))

(t/deftest migration-adds-empty-scoped-grant-relation-and-enforces-role-status
  (run-0170-in-isolated-schema!
   (fn [conn {:keys [organization-id other-organization-id project-id
                     other-project-id team-id profile-id]}]
     (t/is (= 0 (:n (db/exec-one! conn
                                  ["SELECT count(*) AS n FROM logos_project_team_grant"])))
           "existing memberships do not become grants")
     (jdbc/execute!
      conn
      ["INSERT INTO logos_project_team_grant
         (organization_id, project_id, team_id, role, created_by)
       VALUES (?, ?, ?, 'ux-ui-designer', ?)"
       organization-id project-id team-id profile-id])
     (t/is (rejected-by-database?
            conn
            ["INSERT INTO logos_project_team_grant
               (organization_id, project_id, team_id, role)
             VALUES (?, ?, ?, 'developer')"
             organization-id project-id team-id])
           "only one active Project/Team grant exists")
     (t/is (rejected-by-database?
            conn
            ["INSERT INTO logos_project_team_grant
               (organization_id, project_id, team_id, role)
             VALUES (?, ?, ?, 'product-designer')"
             organization-id other-project-id team-id])
           "unsupported roles are rejected")
     (t/is (rejected-by-database?
            conn
            ["INSERT INTO logos_project_team_grant
               (organization_id, project_id, team_id, role)
             VALUES (?, ?, ?, 'developer')"
             organization-id other-project-id team-id])
           "the Organization scope must match the Project")
     (t/is (rejected-by-database?
            conn
            ["UPDATE logos_project_team_grant
                 SET status = 'revoked'"])
           "revoked status requires a revocation timestamp")
     (jdbc/execute!
      conn
      ["UPDATE logos_project_team_grant
          SET status = 'revoked', revoked_at = clock_timestamp(), revoked_by = ?"
       profile-id])
     (t/is (= 0 (:n (db/exec-one! conn
                                  ["SELECT count(*) AS n
                                      FROM logos_project_team_grant
                                     WHERE status = 'active'"])))))))
