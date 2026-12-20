;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.

(ns backend-tests.logos-team-scope-reconciliation-test
  (:require
   [app.rpc.logos-team-scope-reconciliation :as reconciliation]
   [clojure.test :as t]))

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
                {"team-1" {:organization-id project-org
                           :organization-status "active"}
                 "team-2" {:organization-id team-org
                           :organization-status "active"}})]
    (t/is (= {:match 1 :mismatch 1 :unknown 0 :error 0}
             (:summary report)))
    (t/is (= [:match :mismatch]
             (mapv :classification (:records report))))))

(t/deftest reconcile-fails-closed-for-missing-and-invalid-nitrate-data
  (let [report (reconciliation/reconcile
                [(grant {:grant-id "missing" :team-id "missing-team"})
                 (grant {:grant-id "invalid" :team-id "invalid-team"})
                 (grant {:grant-id "inactive" :team-id "inactive-team"})]
                {"invalid-team" {:organization-status "active"}
                 "inactive-team" {:organization-id project-org
                                  :organization-status "inactive"}})]
    (t/is (= {:match 0 :mismatch 0 :unknown 2 :error 1}
             (:summary report)))
    (t/is (= [:unknown :error :unknown]
             (mapv :classification (:records report))))))

(t/deftest reconcile-keeps-output-bounded-and-deterministic
  (let [rows (mapv #(grant {:grant-id (str "grant-" %)
                            :team-id (str "team-" %)}) (range 5))
        report (reconciliation/reconcile rows {} {:limit 2})]
    (t/is (= 2 (count (:records report))))
    (t/is (true? (:truncated? report)))
    (t/is (= {:match 0 :mismatch 0 :unknown 2 :error 0}
             (:summary report)))))

(t/deftest get-report-uses-one-read-only-nitrate-batch
  (let [calls (atom [])
        rows [(grant {})]
        cfg {:db/conn :read-only-connection}
        report (with-redefs [reconciliation/get-active-grants
                             (fn [_ _] rows)
                             reconciliation/get-nitrate-scopes
                             (fn [_ profile-id team-ids]
                               (swap! calls conj [profile-id team-ids])
                               {"team-1" {:organization-id project-org
                                          :organization-status "active"}})]
                 (reconciliation/get-report cfg {:profile-id "operator-1"}))]
    (t/is (= ["operator-1" ["team-1"]] (first @calls)))
    (t/is (= 1 (get-in report [:summary :match])))))
