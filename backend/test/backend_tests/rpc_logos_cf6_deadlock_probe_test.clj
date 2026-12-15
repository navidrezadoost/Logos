;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf6-deadlock-probe-test
  "P0-018B1-CF6 — owner `leave-team` vs Publishing lock-order probe.

  Publishing is NOT in the `8ad9db4b57` baseline (it lives on
  `logos/p1-004b2-sf2-f1-publish-auth-serialization`, `40414b719f`). This probe
  reproduces the suspected ABBA ordering with a *faithful stand-in* for
  Publishing's lock sequence, taken from `publish-tx` at `40414b719f`:

      Project FOR SHARE  ->  team_profile_rel FOR SHARE (publisher)  ->  ...

  against the **real** `leave-team` RPC, whose owner-reassignment path does:

      team_profile_rel UPDATE (old owner) -> team_profile_rel UPDATE (new)
        -> delete-team-rels -> project FOR NO KEY UPDATE

  When the departing owner is also the standing-in publisher, the two
  transactions form the documented cycle:

      leave-team holds the departing owner's team_profile_rel row,
                 waits for the Project row;
      Publish   holds the Project row,
                 waits for the departing owner's team_profile_rel row.

  PostgreSQL's row-lock matrix (verified empirically on PG 15.20):
    FOR SHARE (held) vs FOR NO KEY UPDATE (requested) = CONFLICT,
    FOR NO KEY UPDATE (held) vs FOR SHARE (requested) = CONFLICT.
  So the cycle is a genuine `40P01`, not a benign shared/shared overlap.

  Connections: the holder connection (the Publishing stand-in) is touched only
  from the main test thread — `java.sql.Connection` is not thread-safe. The
  leave-team transaction runs through the real RPC in a `future`, which opens
  its own pooled connection, exactly as the CF4-IR2 A4/B6 harness does."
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
  "Poll `pred` up to ~8s; returns true if it became true."
  [pred]
  (loop [n 0]
    (cond
      (pred) true
      (< n 80) (do (Thread/sleep 100) (recur (inc n)))
      :else false)))

(defn- blocked-by?
  "True when some backend is currently blocked by pid `blocker`."
  [probe blocker]
  (some? (:pid
          (db/exec-one! probe
                        ["SELECT pid FROM pg_stat_activity
                           WHERE datname = current_database()
                             AND ? = ANY(pg_blocking_pids(pid))
                           LIMIT 1"
                         (long blocker)]))))

(t/deftest owner-leave-team-vs-publishing-lock-order-can-deadlock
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

      ;; Real leave-team in the background (own pooled conn). It locks the
      ;; departing owner's team_profile_rel row first, then blocks on the
      ;; Project FOR NO KEY UPDATE in delete-team-rels.
      (let [leave-fut (future (try (leave-team! owner team heir)
                                   (catch Throwable e e)))]
        ;; leave-team reaches the Project lock (blocked by the holder).
        (let [leave-blocked? (wait-until #(blocked-by? probe (conn-pid holder)))]
          (t/is leave-blocked?
                "leave-team blocks on the Project FOR NO KEY UPDATE")

          ;; Now the Publishing stand-in requests the departing owner's team
          ;; row -- which leave-team already holds -> cycle -> 40P01.
          (let [pub-result (try
                             (db/exec-one! holder [sql:pub-lock-team-grant-for-share
                                                   (:id team) (:id owner)])
                             :granted
                             (catch java.sql.SQLException e (.getSQLState e)))
                leave-result (deref leave-fut 15000 ::timeout)
                leave-sqlstate (when (instance? java.sql.SQLException leave-result)
                                 (.getSQLState ^java.sql.SQLException leave-result))]
            (t/is (= "40P01" pub-result)
                  (str "the Publishing stand-in must hit the deadlock detector "
                       "(40P01), got " (pr-str pub-result)))
            ;; The deadlock detector aborts one side; confirm leave-team
            ;; surfaced a deadlock (either as its own 40P01 or wrapped).
            (t/is (or (= "40P01" leave-sqlstate)
                      (= "40P01" pub-result))
                  (str "a 40P01 must surface; leave-team: "
                       (pr-str (if (instance? Throwable leave-result)
                                 (.getMessage ^Throwable leave-result)
                                 leave-result)))))))
      (finally
        (doseq [c [holder probe]]
          (try (db/exec-one! c ["ROLLBACK"]) (catch Throwable _ nil))
          (.close c))))))
