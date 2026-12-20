;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.

(ns backend-tests.logos-team-scope-reconciliation-test
  (:require
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.nitrate :as nitrate]
   [app.rpc.logos-team-scope-reconciliation :as reconciliation]
   [backend-tests.helpers :as th]
   [clojure.java.io :as io]
   [clojure.test :as t]
   [next.jdbc :as jdbc]))

(t/use-fixtures :once th/state-init)

(def project-org "org-project")
(def team-org "org-team")

(defn grant
  [overrides]
  (merge {:grant-id "grant-1"
          :project-id "project-1"
          :project-organization-id project-org
          :project-state "active"
          :organization-status "active"
          :team-id "team-1"
          :team-state "active"
          :grant-status "active"}
         overrides))

(t/deftest reconcile-reports-match-and-mismatch
  (let [report (reconciliation/reconcile
                [(grant {}) (grant {:grant-id "grant-2"
                                    :team-id "team-2"})]
                {:status :ok
                 :scopes {"team-1" {:status :ok
                                    :organization-id project-org
                                    :organization-status "active"}
                          "team-2" {:status :ok
                                    :organization-id team-org
                                    :organization-status "active"}}})]
    (t/is (= {:match 1 :mismatch 1 :unknown 0 :error 0}
             (:summary report)))
    (t/is (= [:match :mismatch]
             (mapv :classification (:records report))))))

(t/deftest reconcile-fails-closed-for-missing-and-invalid-nitrate-data
  (let [report (reconciliation/reconcile
                [(grant {:grant-id "missing" :team-id "missing-team"})
                 (grant {:grant-id "invalid" :team-id "invalid-team"})
                 (grant {:grant-id "inactive" :team-id "inactive-team"})]
                {:status :ok
                 :scopes {"invalid-team" {:status :error
                                          :reason :nitrate-scope-invalid}
                          "inactive-team" {:status :ok
                                           :organization-id project-org
                                           :organization-status "inactive"}}})]
    (t/is (= {:match 0 :mismatch 0 :unknown 2 :error 1}
             (:summary report)))
    (t/is (= [:unknown :error :unknown]
             (mapv :classification (:records report))))))

(t/deftest reconcile-propagates-nitrate-service-failure
  (let [report (reconciliation/reconcile
                [(grant {})]
                {:status :error :reason :nitrate-unavailable})]
    (t/is (= {:match 0 :mismatch 0 :unknown 1 :error 0}
             (:summary report)))
    (t/is (= :nitrate-unavailable
             (get-in report [:records 0 :reason])))))

(t/deftest reconcile-reports-missing-local-references
  (let [report (reconciliation/reconcile
                [(grant {:project-state "missing"})
                 (grant {:grant-id "org" :organization-status nil})
                 (grant {:grant-id "team" :team-state "missing"})]
                {:status :ok :scopes {}})]
    (t/is (= {:match 0 :mismatch 0 :unknown 0 :error 3}
             (:summary report)))
    (t/is (= [:project-missing :project-organization-missing :team-missing]
             (mapv :reason (:records report))))))

(t/deftest normalize-limit-rejects-invalid-values
  (doseq [limit [0 -1 1001 "2" 1.5]]
    (t/is (= :invalid-reconciliation-limit
             (:code (ex-data (try
                               (reconciliation/reconcile []
                                                         {:status :ok :scopes {}}
                                                         {:limit limit})
                               (catch clojure.lang.ExceptionInfo cause
                                 cause))))))))

(t/deftest get-report-propagates-nitrate-exception
  (let [rows [(grant {})]
        report (with-redefs [reconciliation/get-active-grants
                             (fn [_ _] {:rows rows :truncated? false})
                             nitrate/call
                             (fn [& _]
                               (throw (ex-info "nitrate unavailable" {})))]
                 (reconciliation/get-report {} {:profile-id "operator-1"}))]
    (t/is (= :unknown (get-in report [:records 0 :classification])))
    (t/is (= :nitrate-unavailable (get-in report [:records 0 :reason])))))

(t/deftest reconcile-pagination-boundaries
  (doseq [[rows limit expected-count truncated?]
          [[[] 2 0 false]
           [[(grant {})] 1 1 false]
           [[(grant {}) (grant {:grant-id "grant-2"})] 2 2 false]
           [[(grant {}) (grant {:grant-id "grant-2"}) (grant {:grant-id "grant-3"})]
            2 2 true]
           [(vec (repeat 1001 (grant {}))) 1000 1000 true]]]
    (let [report (reconciliation/reconcile
                  (take (if truncated? (inc limit) limit) rows)
                  {:status :ok :scopes {}}
                  {:limit limit :truncated? truncated?})]
      (t/is (= expected-count (count (:records report))))
      (t/is (= truncated? (:truncated? report))))))

(t/deftest get-report-uses-one-read-only-nitrate-batch
  (let [calls (atom [])
        rows [(grant {})]
        report (with-redefs [reconciliation/get-active-grants
                             (fn [_ _] {:rows rows :truncated? false})
                             reconciliation/get-nitrate-scopes
                             (fn [_ profile-id team-ids]
                               (swap! calls conj [profile-id team-ids])
                               {:status :ok
                                :scopes {"team-1" {:status :ok
                                                   :organization-id project-org
                                                   :organization-status "active"}}})]
                 (reconciliation/get-report {} {:profile-id "operator-1"}))]
    (t/is (= ["operator-1" ["team-1"]] (first @calls)))
    (t/is (= 1 (get-in report [:summary :match])))))

(t/deftest get-active-grants-uses-real-postgresql-and-migration-0170
  (with-open [conn (db/open th/*pool*)]
    (.setAutoCommit conn false)
    (let [schema (str "logos_scope_" (uuid/next))
          org-id (uuid/next)
          inactive-org-id (uuid/next)
          project-id (uuid/next)
          deleted-project-id (uuid/next)
          inactive-project-id (uuid/next)
          team-id (uuid/next)
          deleted-team-id (uuid/next)
          revoked-team-id (uuid/next)
          profile-id (uuid/next)]
      (try
        (jdbc/execute! conn [(str "CREATE SCHEMA \"" schema "\"")])
        (jdbc/execute! conn [(str "SET LOCAL search_path TO \"" schema "\"")])
        (jdbc/execute! conn ["CREATE TABLE profile (id uuid PRIMARY KEY)"])
        (jdbc/execute! conn ["CREATE TABLE logos_organization (id uuid PRIMARY KEY, status text)"])
        (jdbc/execute! conn ["CREATE TABLE team (id uuid PRIMARY KEY, deleted_at timestamptz)"])
        (jdbc/execute! conn ["CREATE TABLE project (id uuid PRIMARY KEY, organization_id uuid,
          deleted_at timestamptz)"])
        (jdbc/execute! conn [(slurp (io/resource
                                     "app/migrations/sql/0170-add-logos-project-team-grants.sql"))])
        (jdbc/execute! conn ["INSERT INTO profile (id) VALUES (?)" profile-id])
        (jdbc/execute! conn ["INSERT INTO logos_organization (id, status) VALUES (?, 'active'), (?, 'disabled')"
                             org-id inactive-org-id])
        (jdbc/execute! conn ["INSERT INTO team (id, deleted_at) VALUES (?, NULL), (?, clock_timestamp()), (?, NULL)"
                             team-id deleted-team-id revoked-team-id])
        (jdbc/execute! conn ["INSERT INTO project (id, organization_id, deleted_at)
          VALUES (?, ?, NULL), (?, ?, clock_timestamp()), (?, ?, NULL)"
                             project-id org-id deleted-project-id org-id inactive-project-id inactive-org-id])
        (jdbc/execute! conn ["INSERT INTO logos_project_team_grant
          (organization_id, project_id, team_id, role, created_by)
          VALUES (?, ?, ?, 'developer', ?), (?, ?, ?, 'developer', ?), (?, ?, ?, 'developer', ?)"
                             org-id project-id team-id profile-id
                             org-id deleted-project-id team-id profile-id
                             inactive-org-id inactive-project-id deleted-team-id profile-id])
        (jdbc/execute! conn ["INSERT INTO logos_project_team_grant
          (organization_id, project_id, team_id, role, status, revoked_at, created_by)
          VALUES (?, ?, ?, 'developer', 'revoked', clock_timestamp(), ?)"
                             org-id project-id revoked-team-id profile-id])
        (let [all (reconciliation/get-active-grants conn {:limit 10})
              filtered (reconciliation/get-active-grants conn {:project-id deleted-project-id
                                                               :limit 1})]
          (t/is (= 3 (count (:rows all))))
          (t/is (false? (:truncated? all)))
          (t/is (= [project-id deleted-project-id inactive-project-id]
                   (mapv :project-id (:rows all))))
          (t/is (= "deleted" (:project-state (second (:rows all)))))
          (t/is (= "disabled" (:organization-status (nth (:rows all) 2))))
          (t/is (= [deleted-project-id] (mapv :project-id (:rows filtered))))
          (let [lookahead (reconciliation/get-active-grants conn {:limit 2})]
            (t/is (= 2 (count (:rows lookahead))))
            (t/is (true? (:truncated? lookahead)))))
        (finally
          (.rollback conn))))))
