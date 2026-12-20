;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.

(ns backend-tests.rpc-logos-branch-reviews-http-guard-test
  (:require
   [backend-tests.rpc-logos-branch-reviews-http-test :as http]
   [clojure.test :as t]))

(def valid-target
  {:disposable? "true"
   :authorized-database-uri "postgresql://postgres:5432/penpot_ci_qa1"
   :database-uri "postgresql://postgres:5432/penpot_ci_qa1"
   :expected-redis-uri "redis://redis/1"
   :redis-uri "redis://redis/1"
   :test-redis-uri "redis://redis/1"
   :expected-database "penpot_ci_qa1"
   :expected-postgres-port 5432})

(defn- valid?
  [overrides]
  (http/isolated-target-config-valid? (merge valid-target overrides)))

(t/deftest accepts-a-fully-declared-disposable-target
  (t/is (true? (valid? {}))))

(t/deftest rejects-missing-disposable-authorization
  (t/is (false? (valid? {:disposable? nil}))))

(t/deftest rejects-missing-identity-declarations
  (t/is (false? (valid? {:expected-database nil})))
  (t/is (false? (valid? {:expected-postgres-port nil})))
  (t/is (false? (valid? {:expected-redis-uri nil}))))

(t/deftest rejects-database-identity-mismatch
  (t/is (false? (valid? {:database-uri
                         "postgresql://postgres:5432/other"})))
  (t/is (false? (valid? {:authorized-database-uri
                         "postgresql://postgres:5432/other"})))
  (t/is (false? (valid? {:expected-database "other"})))
  (t/is (false? (valid? {:expected-postgres-port 5544}))))

(t/deftest rejects-valkey-identity-mismatch
  (t/is (false? (valid? {:redis-uri "redis://other/1"})))
  (t/is (false? (valid? {:test-redis-uri "redis://other/1"}))))

(t/deftest rejects-malformed-database-uri
  (t/is (false? (valid? {:database-uri "not-a-uri"}))))
