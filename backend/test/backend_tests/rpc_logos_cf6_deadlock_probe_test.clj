;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf6-deadlock-probe-test
  "P0-018B1-CF6 — owner `leave-team` vs Publishing serialization probe.

  The current lock order intentionally prevents the historical ABBA cycle:
  Publishing holds Project `FOR SHARE`; `leave-team` waits for Project `FOR
  NO KEY UPDATE`, while Publishing can finish its membership read without
  waiting on `leave-team`. The test proves that observable serialization and
  final authorization state, rather than requiring an obsolete `40P01`."
  (:require
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [backend-tests.helpers :as th]
   [backend-tests.logos-merge-fixtures :as fx]
   [clojure.test :as t]))

(t/use-fixtures :once
  (partial th/init-config [:enable-logos-branches
                           :enable-logos-organizations
                           :enable-logos-organization-projects
                           :enable-logos-branch-reviews])
  th/init-system)

(t/use-fixtures :each (th/serial fx/reset-database th/clean-storage))

(defn- open-conn [] (db/open th/*pool*))

(defn- conn-pid [conn]
  (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

(defn- fresh-profile!
  []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id
                            :email (str "cf6-" id "@cf6.test")
                            :is-active true})))

(defn- team!
  [owner]
  (:result (th/command! {::th/type :create-team
                         ::rpc/profile-id (:id owner)
                         :name (str "CF6 Team " (uuid/next))})))

(defn- add-member! [team member role]
  (th/create-team-role* {:team-id (:id team) :profile-id (:id member) :role role}))

(defn- leave-team!
  [member team reassign-to]
  (th/command! {::th/type :leave-team
                ::rpc/profile-id (:id member)
                :id (:id team)
                :reassign-to (:id reassign-to)}))

;; --- SQL matching Publishing's publish-tx step 1 and 2 (40414b719f). --------

(def ^:private sql:pub-lock-project-for-share
  "SELECT id FROM project WHERE id = ? AND deleted_at IS NULL FOR SHARE")

(def ^:private sql:pub-lock-team-grant-for-share
  "SELECT team_id FROM team_profile_rel
    WHERE team_id = ? AND profile_id = ?
    FOR SHARE")

(defn- wait-until
  "Poll `pred` up to ~8s; return its first truthy value."
  [pred]
  (loop [n 0]
    (let [value (pred)]
      (cond
        value value
        (< n 80) (do (Thread/sleep 100) (recur (inc n)))
        :else nil))))

(defn- blocked-by?
  "Return the blocked backend and lock evidence for blocker, if present."
  [probe blocker]
  (db/exec-one! probe
                ["SELECT a.pid AS blocked_pid,
                         ? AS blocker_pid,
                         waiting.mode AS waiting_mode,
                         waiting.relation::regclass::text AS relation,
                         a.query AS blocked_query
                    FROM pg_stat_activity AS a
                    JOIN pg_locks AS waiting
                      ON waiting.pid = a.pid
                     AND NOT waiting.granted
                   WHERE a.datname = current_database()
                     AND ? = ANY(pg_blocking_pids(a.pid))
                   LIMIT 1"
                 (long blocker)
                 (long blocker)]))

(t/deftest owner-leave-team-vs-publishing-serializes-without-deadlock
  ;; A standalone Project whose publisher IS the Team owner, so the same
  ;; team_profile_rel row is touched by both transactions.
  (let [owner   (fresh-profile!)
        heir    (fresh-profile!)
        team    (team! owner)
        _       (add-member! team heir :editor)
        project (th/create-project* 1 {:profile-id (:id owner)
                                       :team-id (:id team)
                                       :name (str "CF6 Project " (uuid/next))})
        holder  (open-conn)   ; main-thread-only: the Publishing stand-in
        probe   (open-conn)]  ; main-thread-only: watches pg_stat_activity
    (try
      ;; Publishing stand-in holds the Project FOR SHARE (publish-tx step 1).
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SET LOCAL deadlock_timeout = '200ms'"])
      (db/exec-one! holder [sql:pub-lock-project-for-share (:id project)])

      ;; Real leave-team in the background (own pooled conn). It waits for
      ;; the Project FOR NO KEY UPDATE before changing membership rows.
      (let [leave-fut (future (try (leave-team! owner team heir)
                                   (catch Throwable e e)))]
        ;; leave-team reaches the Project lock (blocked by the holder). The
        ;; lock evidence identifies the blocked backend and requested mode.
        (let [lock-state (wait-until #(blocked-by? probe (conn-pid holder)))]
          (t/is (some? lock-state)
                "leave-team blocks on the Project FOR NO KEY UPDATE")
          (t/is (and (pos? (:blocked-pid lock-state))
                     (pos? (:blocker-pid lock-state)))
                (str "lock evidence has backend PIDs: " (pr-str lock-state)))
          (t/is (re-find #"(?i)project" (or (:blocked-query lock-state) ""))
                (str "leave-team waits in the Project lock query: "
                     (pr-str lock-state)))
          (t/is (some? (:waiting-mode lock-state))
                (str "lock evidence includes the waiting mode: "
                     (pr-str lock-state)))

          ;; Publishing reads the membership row while leave-team waits on
          ;; Project. It must complete without a deadlock or timeout.
          (let [pub-result (try
                             (db/exec-one! holder [sql:pub-lock-team-grant-for-share
                                                   (:id team) (:id owner)])
                             :granted
                             (catch java.sql.SQLException e (.getSQLState e)))]
            (t/is (= :granted pub-result)
                  (str "Publishing membership read failed: "
                       (pr-str pub-result)))
            (db/exec-one! holder ["COMMIT"])
            (let [leave-result (deref leave-fut 15000 ::timeout)]
              (t/is (not= ::timeout leave-result)
                    "leave-team completes after Publishing releases Project")
              (t/is (and (map? leave-result)
                         (nil? (:error leave-result))
                         (nil? (:result leave-result)))
                    (str "leave-team returned an unexpected result: "
                         (pr-str leave-result)))
              (let [roles (db/exec! probe
                                    ["SELECT profile_id, is_owner
                                      FROM team_profile_rel
                                      WHERE team_id = ?
                                      ORDER BY profile_id"
                                     (:id team)])
                    owner-role (some #(when (= (:profile-id %) (:id owner)) %) roles)
                    heir-role  (some #(when (= (:profile-id %) (:id heir)) %) roles)]
                (t/is (nil? owner-role)
                      "departing owner membership is removed")
                (t/is (true? (:is-owner heir-role))
                      "reassigned heir remains the Team owner"))))))
      (finally
        (doseq [c [holder probe]]
          (try (db/exec-one! c ["ROLLBACK"]) (catch Throwable _ nil))
          (.close c))))))
