;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.migrations-logos-handoff-lifecycle-test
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

(def ^:private developer-current
  (java.util.UUID/fromString "00000000-0000-0000-0000-000000000001"))

(def ^:private developer-other
  (java.util.UUID/fromString "00000000-0000-0000-0000-000000000002"))

(defn- insert-legacy-handoff!
  [conn {:keys [id developer-id spec artifact-status artifact-reference
                status acknowledged-by]}]
  (jdbc/execute!
   conn
   ["INSERT INTO logos_branch_handoff
      (id, review_id, file_id, source_branch_id, generation, source_revn,
       preview_digest, developer_id, spec, artifact_status,
       artifact_reference, status, acknowledged_at, acknowledged_by,
       created_at, modified_at)
    VALUES (?, gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),
            1, 2, repeat('a', 64), ?, ?, ?, ?, ?,
            CASE WHEN ? THEN now() ELSE NULL END, ?, now(), now())"
    id developer-id spec artifact-status artifact-reference status
    (some? acknowledged-by) acknowledged-by]))

(defn- run-0168-in-isolated-schema!
  [check]
  (with-open [conn (db/open th/*pool*)]
    (.setAutoCommit conn false)
    (try
      (let [schema (str "handoff_0168_" (uuid/next))
            schema (cstr/replace schema "-" "")]
        (jdbc/execute! conn [(str "CREATE SCHEMA \"" schema "\"")])
        (jdbc/execute! conn [(str "SET LOCAL search_path TO \"" schema "\"")])
        (jdbc/execute! conn ["CREATE TABLE profile (id uuid PRIMARY KEY)"])
        (jdbc/execute! conn ["INSERT INTO profile (id) VALUES (?), (?)"
                             developer-current developer-other])
        (jdbc/execute!
         conn
         ["CREATE TABLE logos_branch_handoff (
             id uuid PRIMARY KEY,
             review_id uuid NOT NULL,
             file_id uuid NOT NULL,
             source_branch_id uuid NOT NULL,
             generation integer NOT NULL,
             source_revn bigint NOT NULL,
             base_snapshot_id uuid NULL,
             preview_digest text NOT NULL,
             created_by uuid NULL,
             developer_id uuid NULL,
             spec text NOT NULL,
             artifact_status text NOT NULL,
             artifact_reference text NULL,
             status text NOT NULL,
             acknowledged_at timestamptz NULL,
             acknowledged_by uuid NULL,
             created_at timestamptz NOT NULL,
             modified_at timestamptz NOT NULL)"])
        (let [matching-id (uuid/next)
              mismatch-id (uuid/next)
              unassigned-id (uuid/next)
              requested-id (uuid/next)]
          (insert-legacy-handoff!
           conn {:id matching-id
                 :developer-id developer-current
                 :spec "accepted with matching acknowledgment"
                 :artifact-status "verified"
                 :artifact-reference "unverified-claim"
                 :status "accepted"
                 :acknowledged-by developer-current})
          (insert-legacy-handoff!
           conn {:id mismatch-id
                 :developer-id developer-current
                 :spec "accepted with another developer acknowledgment"
                 :artifact-status "not-verified"
                 :status "accepted"
                 :acknowledged-by developer-other})
          (insert-legacy-handoff!
           conn {:id unassigned-id
                 :spec "accepted without assigned developer"
                 :artifact-status "missing"
                 :status "accepted"})
          (insert-legacy-handoff!
           conn {:id requested-id
                 :developer-id developer-current
                 :spec "requested remains requested"
                 :artifact-status "not-verified"
                 :status "requested"
                 :acknowledged-by developer-current})
          (let [migration (slurp (io/resource
                                  "app/migrations/sql/0168-add-logos-branch-handoff-lifecycle.sql"))]
            (jdbc/execute! conn [migration]))
          (check conn {:matching-id matching-id
                       :mismatch-id mismatch-id
                       :unassigned-id unassigned-id
                       :requested-id requested-id})))
      (finally
        (.rollback conn)))))

(t/deftest migration-0168-imports-legacy-handoff-state-safely
  (run-0168-in-isolated-schema!
   (fn [conn {:keys [matching-id mismatch-id unassigned-id requested-id]}]
     (let [rows (db/exec! conn
                          ["SELECT id, status, acknowledged_by, accepted_by,
                                  artifact_status
                             FROM logos_branch_handoff"])
           rows (into {} (map (juxt :id identity) rows))
           events (db/exec! conn
                            ["SELECT event_type, from_status, to_status
                                FROM logos_branch_handoff_event"])
           matching (get rows matching-id)]
       (t/is (= "acknowledged" (:status matching)))
       (t/is (= developer-current (:acknowledged-by matching)))
       (t/is (nil? (:accepted-by matching)))
       (t/is (= "not-verified" (:artifact-status matching)))
       (t/is (= "requested" (:status (get rows mismatch-id))))
       (t/is (nil? (:acknowledged-by (get rows mismatch-id))))
       (t/is (= "draft" (:status (get rows unassigned-id))))
       (t/is (= "requested" (:status (get rows requested-id))))
       (t/is (= 4 (count (filter #(= "legacy-imported" (:event-type %)) events))))
       (t/is (= 1 (count (filter #(= "artifact-claim-downgraded"
                                     (:event-type %))
                                 events))))))))
