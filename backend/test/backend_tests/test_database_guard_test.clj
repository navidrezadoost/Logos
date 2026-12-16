;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.test-database-guard-test
  (:require
   [backend-tests.helpers :as th]
   [clojure.test :as t]))

(defn- target
  [overrides]
  (merge {:actual-db "qa_fixture"
          :actual-user "qa_runner"
          :actual-port 5547
          :environment-uri "postgresql://127.0.0.1:5547/qa_fixture"
          :configured-uri "postgresql://127.0.0.1:5547/qa_fixture"
          :configured-user "qa_runner"
          :disposable-authorized? true}
         overrides))

(defn- error-code
  [f]
  (try
    (f)
    nil
    (catch clojure.lang.ExceptionInfo cause
      (:code (ex-data cause)))))

(t/deftest destructive-test-database-guard-requires-explicit-authorization
  (t/is (= :test-database-not-authorized
           (error-code #(th/assert-test-database-authorization!
                         (target {:disposable-authorized? false}))))))

(t/deftest destructive-test-database-guard-requires-explicit-matching-uri
  (t/is (= :test-database-uri-required
           (error-code #(th/assert-test-database-authorization!
                         (target {:environment-uri nil})))))
  (t/is (= :test-database-uri-mismatch
           (error-code #(th/assert-test-database-authorization!
                         (target {:configured-uri "postgresql://127.0.0.1/other"}))))))

(t/deftest destructive-test-database-guard-checks-live-identity
  (t/is (= :test-database-identity-mismatch
           (error-code #(th/assert-test-database-authorization!
                         (target {:actual-db "penpot"})))))
  (t/is (= :test-database-role-mismatch
           (error-code #(th/assert-test-database-authorization!
                         (target {:actual-user "postgres"})))))
  (t/is (= :test-database-port-mismatch
           (error-code #(th/assert-test-database-authorization!
                         (target {:actual-port 5432}))))))

(t/deftest destructive-test-database-guard-accepts-explicit-verified-target
  (t/is (true? (th/assert-test-database-authorization! (target {})))))

(t/deftest database-reset-refuses-before-running-destructive-sql
  (let [sql-ran?  (atom false)
        next-ran? (atom false)]
    (with-redefs [th/verify-test-database-authorization!
                  (fn [_]
                    (throw (ex-info "not authorized" {:code :test-database-not-authorized})))
                  app.db/transact!
                  (fn [& _] (reset! sql-ran? true))]
      (t/is (= :test-database-not-authorized
               (error-code (fn []
                             (binding [th/*pool* ::unverified-pool]
                               (th/database-reset (fn []
                                                    (reset! next-ran? true)))))))
            "reset refuses before opening a destructive transaction")
      (t/is (false? @sql-ran?))
      (t/is (false? @next-ran?)))))
