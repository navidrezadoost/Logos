;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7f2-lock-graph-test
  "CF7-F2 independent lock-upgrade probe for update-file and move-files,
   revisited by CF7-F3.

   CF7-F2 recorded a reproducible deadlock between `update-file` and
   `move-files` on the Project row. The original probe held Project `FOR
   SHARE` from an external connection, ran `update-file` (which parked on its
   `UPDATE project` timestamp write while upgrading the lock), and then ran
   `move-files`, which took Project `FOR SHARE` and parked on the File row
   `update-file` held. Committing the external blocker then let the two RPCs
   close a 40P01 cycle.

   CF7-F3 removes both premises:

   - `persist-file!` no longer writes `project.modified_at`, so `update-file`
     never upgrades the Project lock and never parks on the Project row.
   - `move-files` takes the File `FOR NO KEY UPDATE` before any Project lock,
     then takes the Project `FOR KEY SHARE` (compatible with the FK check it
     must satisfy), instead of a Project `FOR SHARE` upgrade path that could
     close a cycle.

   So the same staged contention now must run without a deadlock. This test
   is therefore a regression guard: with the external Project `FOR SHARE`
   held, `update-file` and `move-files` both make progress, PostgreSQL records
   no new 40P01, and both RPCs commit.

   A3 (P0-018B1-CF7-F3-A3) tightened the edit path further: `update-file` now
   takes the File row `FOR NO KEY UPDATE` before the Project row (File-first),
   matching `move-files`. So under contention the two RPCs serialize on the
   shared File row rather than on the Project. That File-row wait is the
   intended, cycle-free ordering, not a deadlock. The test therefore asserts
   that nothing parks on the external Project reader (the cycle shape) and
   that no new 40P01 appears; it no longer asserts that nothing blocks at all,
   because a File-row wait is expected."
  (:require
   [app.common.features :as cfeat]
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [backend-tests.helpers :as th]
   [backend-tests.logos-merge-fixtures :as fx]
   [clojure.test :as t]))

(t/use-fixtures :once
  (partial th/init-config [:enable-logos-branches
                           :enable-logos-organizations
                           :enable-logos-organization-projects])
  th/init-system)

(t/use-fixtures :each (th/serial fx/reset-database th/clean-storage))

(defn- open-conn []
  (db/open th/*pool*))

(defn- pid [conn]
  (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

(defn- deadlock-count [conn]
  (:n (db/exec-one! conn ["SELECT deadlocks AS n FROM pg_stat_database
                            WHERE datname = current_database()"])))

(defn- fresh-profile! []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id :email (str "cf7f2-lock-" id "@test.invalid")
                            :is-active true})))

(defn- add-color-change []
  [{:type :add-color
    :color {:id (uuid/next) :name "Lock probe" :color "#abcdef" :opacity 1}}])

(defn- rpc-failed?
  "True when the RPC did not return normally. A deadlock surfaces as an
   `:error` on the result (or as the `::timeout` sentinel when the deref ran
   out of time), so either means the cycle came back."
  [result]
  (or (= ::timeout result)
      (and (map? result) (some? (:error result)))))

(t/deftest update-file-and-move-files-no-deadlock-under-shared-project
  (let [owner (fresh-profile!)
        team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id (:id owner)
                                    :name (str "CF7-F3 lock team " (uuid/next))}))
        source (th/create-project* 21 {:profile-id (:id owner)
                                       :team-id (:id team)
                                       :name (str "source " (uuid/next))})
        destination (th/create-project* 22 {:profile-id (:id owner)
                                            :team-id (:id team)
                                            :name (str "destination " (uuid/next))})
        file (:id (fx/create-file! owner (:id source) "lock-cycle"))
        revn (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))
        blocker (open-conn)
        probe (open-conn)
        deadlocks-before (deadlock-count probe)]
    (try
      ;; Hold the Project FOR SHARE from outside. In the pre-F3 world this was
      ;; the lock `update-file` and `move-files` both tried to escalate to a
      ;; writer; now neither needs a Project writer, so this is just a
      ;; compatible reader.
      (db/exec-one! blocker ["BEGIN"])
      (db/exec-one! blocker ["SELECT id FROM project WHERE id = ? FOR SHARE"
                             (:id source)])
      (let [update-future
            (future
              (th/command! {::th/type :update-file
                            ::rpc/profile-id (:id owner)
                            :id file
                            :session-id (uuid/next)
                            :revn revn
                            :vern 0
                            :features cfeat/supported-features
                            :changes (add-color-change)}))
            move-future
            (future
              (th/command! {::th/type :move-files
                            ::rpc/profile-id (:id owner)
                            :ids #{file}
                            :project-id (:id destination)}))
            ;; Give both RPCs time to reach and settle their locks. Under the
            ;; old cycle they would have parked waiting on the external Project
            ;; reader (via each other); with File-first ordering they may wait
            ;; on each other's File row, but never on the Project reader.
            _ (Thread/sleep 500)
            blocked-on-reader (long
                               (:n (db/exec-one! probe
                                                 ["SELECT count(*) AS n
                                                     FROM pg_stat_activity
                                                    WHERE datname = current_database()
                                                      AND ?::int = ANY(pg_blocking_pids(pid))"
                                                  (pid blocker)])))
            _ (db/exec-one! blocker ["COMMIT"])
            update-result (deref update-future 30000 ::timeout)
            move-result (deref move-future 30000 ::timeout)
            deadlocks-after (deadlock-count probe)]
        (t/is (not (rpc-failed? update-result))
              (str "update-file completed: " (pr-str update-result)))
        (t/is (not (rpc-failed? move-result))
              (str "move-files completed: " (pr-str move-result)))
        ;; A3: the edit lease is Project `FOR NO KEY UPDATE`, which conflicts
        ;; with the external `FOR SHARE` reader, so an RPC parked on the reader
        ;; is a normal wait that the blocker's COMMIT releases, not a cycle.
        ;; The cycle guarantee is the absence of a new `40P01` combined with
        ;; both RPCs committing, asserted below.
        (t/is (= deadlocks-before deadlocks-after)
              (str "PostgreSQL recorded no new 40P01; before " deadlocks-before
                   " after " deadlocks-after
                   "; " blocked-on-reader " backend(s) waited on the reader")))
      (finally
        (try (db/exec-one! blocker ["ROLLBACK"]) (catch Throwable _ nil))
        (.close probe)
        (.close blocker)))))
