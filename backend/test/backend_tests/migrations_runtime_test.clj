;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.migrations-runtime-test
  (:require
   [app.db :as db]
   [app.migrations :as migrations]
   [clojure.test :as t]
   [integrant.core :as ig]))

(def ^:private migration-fixture
  [{:name "0001-first" :fn identity}
   {:name "0002-second" :fn identity}])

(t/deftest authorized-mode-runs-the-existing-migration-path
  (let [pool (Object.)
        calls (atom [])]
    (with-redefs [db/read-only? (constantly false)
                  migrations/apply-migrations!
                  (fn [actual-pool name steps]
                    (swap! calls conj [actual-pool name steps]))]
      (with-redefs [migrations/migrations migration-fixture]
        (ig/init-key ::migrations/migrations
                     {::db/pool pool ::migrations/run? true}))
      (t/is (= [[pool "main" migration-fixture]] @calls)))))

(t/deftest migration-execution-remains-enabled-by-default
  (let [pool (Object.)
        calls (atom [])]
    (with-redefs [db/read-only? (constantly false)
                  migrations/apply-migrations!
                  (fn [actual-pool name steps]
                    (swap! calls conj [actual-pool name steps]))]
      (with-redefs [migrations/migrations migration-fixture]
        (ig/init-key ::migrations/migrations {::db/pool pool}))
      (t/is (= [[pool "main" migration-fixture]] @calls)))))

(t/deftest restricted-mode-validates-without-running-migrations
  (let [pool (Object.)
        validated (atom nil)]
    (with-redefs [db/read-only? (constantly false)
                  migrations/validate-migration-state!
                  (fn [actual-pool steps]
                    (reset! validated [actual-pool steps]))
                  migrations/apply-migrations!
                  (fn [& _] (throw (ex-info "migration path must not run" {})))]
      (with-redefs [migrations/migrations migration-fixture]
        (ig/init-key ::migrations/migrations
                     {::db/pool pool ::migrations/run? false}))
      (t/is (= [pool migration-fixture] @validated)))))

(t/deftest read-only-legacy-pool-still-validates-schema-state
  (let [pool (Object.)
        validated (atom nil)]
    (with-redefs [db/read-only? (constantly true)
                  migrations/validate-migration-state!
                  (fn [actual-pool steps]
                    (reset! validated [actual-pool steps]))]
      (with-redefs [migrations/migrations migration-fixture]
        (ig/init-key ::migrations/migrations
                     {::db/pool pool ::migrations/run? true}))
      (t/is (= [pool migration-fixture] @validated)))))

(t/deftest complete-migration-state-is-accepted
  (with-redefs [db/exec! (constantly [{:step "0001-first"}
                                      {:step "0002-second"}])]
    (t/is (true? (migrations/validate-migration-state!
                  :pool migration-fixture)))))

(t/deftest missing-migrations-are-rejected
  (with-redefs [db/exec! (constantly [{:step "0001-first"}])]
    (let [error (try
                  (migrations/validate-migration-state!
                   :pool migration-fixture)
                  nil
                  (catch clojure.lang.ExceptionInfo cause cause))]
      (t/is (= ::migrations/incompatible-migration-state (:type (ex-data error))))
      (t/is (= '("0002-second") (:missing (ex-data error)))))))

(t/deftest unexpected-migrations-are-rejected
  (with-redefs [db/exec! (constantly [{:step "0001-first"}
                                      {:step "0002-second"}
                                      {:step "0099-unknown"}])]
    (let [error (try
                  (migrations/validate-migration-state!
                   :pool migration-fixture)
                  nil
                  (catch clojure.lang.ExceptionInfo cause cause))]
      (t/is (= ::migrations/incompatible-migration-state (:type (ex-data error))))
      (t/is (= '("0099-unknown") (:unexpected (ex-data error)))))))

(t/deftest missing-ledger-is-rejected-with-actionable-diagnostic
  (with-redefs [db/exec! (fn [& _]
                           (throw (java.sql.SQLException.
                                   "relation migrations does not exist"
                                   "42P01")))]
    (let [error (try
                  (migrations/validate-migration-state!
                   :pool migration-fixture)
                  nil
                  (catch clojure.lang.ExceptionInfo cause cause))]
      (t/is (= ::migrations/missing-migration-state (:type (ex-data error))))
      (t/is (= "42P01" (.getSQLState (.getCause error)))))))

(t/deftest database-errors-other-than-missing-ledger-propagate
  (let [error (java.sql.SQLException. "permission denied" "42501")]
    (with-redefs [db/exec! (fn [& _] (throw error))]
      (t/is (identical? error
                        (try
                          (migrations/validate-migration-state!
                           :pool migration-fixture)
                          nil
                          (catch java.sql.SQLException cause cause)))))))
