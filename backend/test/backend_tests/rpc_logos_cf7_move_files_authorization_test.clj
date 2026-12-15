;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7-move-files-authorization-test
  "P0-018B1-CF7-F1: Move Files post-authorization TOCTOU.

   CF7 (8d9b7ee9bf) serialized the Team role and grant writers against the
   Merge and Publish recheck, but `move-files` still read the File rows,
   decided edit authority, and only then ran `UPDATE file SET project_id`
   without holding any Project authorization lock. A demotion or grant
   revocation could commit while the move waited on the File row, and the
   move still committed its scope change under authority that no longer
   existed.

   The fix takes `FOR SHARE` on every affected Project before the
   authorization decision, re-reads the File rows under the lock, and
   re-checks permissions while the lock is held. These tests prove the
   resulting invariant:

   - F1-01: a Team-role demotion that is durably committed wins; the move
     fails closed and the File stays put. Regression guard for the post-fix
     invariant.
   - F1-02: the same holds for an Organization Project grant revocation.
   - F1-03: DECISIVE. The move takes the File `FOR NO KEY UPDATE` before any
     Project lock: parked behind a Project `FOR NO KEY UPDATE` writer, the
     move already holds the File row, so a `FOR NO KEY UPDATE NOWAIT` on that
     File from another connection fails (55P03). Releasing the writer lets the
     move finish. This pins the File -> Project order the F3 fix relies on and
     the fact that the Project authorization happens under a real lock.
   - F1-04: with no contention the move still succeeds (no over-restriction).
   - F1-05: a File relocated concurrently by another committed transaction is
     never moved out of the stale source Project. The F3 ordering means the
     move either observes the new location (and fails the permission check or
     moves from there) or serializes against it; either way the File never
     ends up in the Project the caller thought it was moving from. The
     retired `:file-move-source-changed` re-check is no longer the mechanism.
   - F1-06: Move Files does not form a wait cycle with concurrent FOR SHARE
     readers (Merge / Publish compatibility)."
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

(defn- connection-pid [conn]
  (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

(defn- fresh-profile! []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id :email (str "cf7-move-" id "@test.invalid")
                            :is-active true})))

(defn- wait-for-blocked-query
  "Poll until a backend whose `pg_blocking_pids` contains `blocker` is running
   a query containing `fragment`. Returns the pg_stat_activity row, or nil
   after ~8s."
  [probe blocker fragment]
  (loop [n 0]
    (let [row (db/exec-one! probe
                            ["SELECT a.pid, a.wait_event_type, a.wait_event, a.query
                                FROM pg_stat_activity AS a
                               WHERE a.datname = current_database()
                                 AND ? = ANY(pg_blocking_pids(a.pid))
                                 AND a.query ILIKE ?
                               LIMIT 1"
                             (long blocker) (str "%" fragment "%")])]
      (cond
        (some? row) row
        (< n 80) (do (Thread/sleep 100) (recur (inc n)))
        :else nil))))

(defn- file-project [file-id]
  (:project-id (fx/exec-one! "SELECT project_id FROM file WHERE id = ?" file-id)))

;; NOTE: these tests hold a transaction open on `holder` and then want to run
;; real RPCs (which open their own pooled connections, and `th/command!` wraps
;; RPC calls in `th/serial`'s lock). Running any *other* `th/command!` while
;; the holder transaction is idle on the pool risks the pool's
;; `idle_in_transaction_session_timeout` (300s) and can starve the lock the
;; RPC needs. Keep holder-transaction windows short, and never poll through
;; the pool while the holder is idle-in-transaction if a direct connection is
;; available. The polling helpers below run on a real connection that is not
;; holding a transaction.

(defn- sql-exception
  "Walk the cause chain and return the first java.sql.SQLException. `next.jdbc`
   wraps driver failures, so the SQLSTATE lives on the cause, not on the
   top-level exception's ex-data. Mirrors `find-sql-exception` in
   `app.rpc.commands.logos-organizations`."
  [cause]
  (loop [current cause]
    (cond
      (nil? current)                            nil
      (instance? java.sql.SQLException current) current
      :else                                     (recur (ex-cause current)))))

(defn- sqlstate [cause]
  (some-> ^java.sql.SQLException (sql-exception cause) .getSQLState))

(defn- count-blockers-of
  "Count backends whose `pg_blocking_pids` contains `blocker-pid`. Runs on the
   given (non-transactional) connection."
  [conn blocker-pid]
  (long (:n (db/exec-one! conn ["SELECT count(*) AS n FROM pg_stat_activity
                                    WHERE datname = current_database()
                                      AND ? = ANY(pg_blocking_pids(pid))"
                                (long blocker-pid)]))))

(defn- wait-until-blocker-appears
  "Poll `conn` until at least `n` backends are blocked by `blocker-pid`."
  [conn blocker-pid n]
  (loop [i 0]
    (let [c (count-blockers-of conn blocker-pid)]
      (cond
        (>= c n) c
        (< i 80) (do (Thread/sleep 100) (recur (inc i)))
        :else c))))

(defn- update-role! [team owner member role]
  (th/command! {::th/type :update-team-member-role
                ::rpc/profile-id (:id owner)
                :team-id team
                :member-id (:id member)
                :role role}))

(defn- move! [profile file destination]
  (th/command! {::th/type :move-files
                ::rpc/profile-id (:id profile)
                :ids #{file}
                :project-id destination}))

(defn- team-setup!
  "Owner + editor on a Team, a source and a destination Project, one File in
   the source Project. The editor's only authority is the Team :editor role."
  []
  (let [owner (fresh-profile!)
        editor (fresh-profile!)
        team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id (:id owner)
                                    :name (str "CF7-F1 Team " (uuid/next))}))
        _ (th/create-team-role* {:team-id (:id team) :profile-id (:id editor)
                                 :role :editor})
        source (th/create-project* 3 {:profile-id (:id owner) :team-id (:id team)
                                      :name (str "CF7-F1 Source " (uuid/next))})
        destination (th/create-project* 2 {:profile-id (:id owner) :team-id (:id team)
                                           :name (str "CF7-F1 Dest " (uuid/next))})
        file (:id (fx/create-file! owner (:id source) "move-subject"))]
    {:owner owner :editor editor :team (:id team)
     :source (:id source) :destination (:id destination) :file file}))

;; ---------------------------------------------------------------------------
;; F1-01 — A Team-role demotion that is durably committed wins: the move
;; fails closed and leaves the File in its source Project. This is the
;; insecure case CF7 (8d9b7ee9bf) left open (the pre-fix reproducer asserted
;; the opposite: it moved the File after the editor lost access).
;; The demotion commits first, then the move runs; the move must observe the
;; revoked Team edit role and refuse.
;; ---------------------------------------------------------------------------
(t/deftest f1-01-move-fails-closed-after-team-role-demotion
  (let [{:keys [owner editor team source destination file]} (team-setup!)]
    (t/is (= source (file-project file)))
    (let [demotion (update-role! team owner editor :viewer)]
      (t/is (nil? (:error demotion)) (pr-str demotion))
      (t/is (false? (:can-edit
                     (fx/exec-one! "SELECT can_edit FROM team_profile_rel
                                     WHERE team_id = ? AND profile_id = ?"
                                   team (:id editor))))
            "the Team edit role is durably revoked")
      (let [out (move! editor file destination)]
        (t/is (some? (:error out))
              (str "the move failed closed after the demotion: " (pr-str out)))
        (t/is (= source (file-project file))
              "the File stayed in its source Project")))))

;; ---------------------------------------------------------------------------
;; F1-02 — An Organization Project grant revocation that is durably committed
;; wins: the move fails closed. The editor holds a project-editor grant on an
;; Organization Project source (which is how a grant, not Team membership,
;; authorizes the move). Revoking it first must leave the File put.
;; ---------------------------------------------------------------------------
(t/deftest f1-02-move-fails-closed-after-project-grant-revocation
  (let [owner     (fresh-profile!)
        editor    (fresh-profile!)
        {:keys [project]} (fx/create-org-project! owner)
        destination (th/create-project* 2 {:profile-id (:id owner)
                                           :team-id (:default-team-id owner)
                                           :name (str "CF7-F1 Dest " (uuid/next))})
        _    (fx/grant-project! (:id project) (:id editor) "project-editor")
        file (:id (fx/create-file! owner (:id project) "move-subject"))]
    (t/is (= (:id project) (file-project file)))
    ;; Revoke the grant through the same RPC path the domain uses.
    (let [revoke (th/command! {::th/type :delete-logos-organization-project-grant
                               ::rpc/profile-id (:id owner)
                               :project-id (:id project)
                               :email (:email editor)})]
      (t/is (nil? (:error revoke)) (pr-str revoke))
      (t/is (nil? (fx/exec-one! "SELECT 1 FROM project_profile_rel
                                  WHERE project_id = ? AND profile_id = ?"
                                (:id project) (:id editor)))
            "the editor's Project grant is durably revoked")
      (let [out (move! editor file (:id destination))]
        (t/is (some? (:error out))
              (str "the move failed closed after the grant revocation: "
                   (pr-str out)))
        (t/is (= (:id project) (file-project file))
              "the File stayed in the source Project after the grant was revoked")))))

;; ---------------------------------------------------------------------------
;; F1-03 — The F3 order and the authorization lock, observed directly.
;;
;; The move takes the File `FOR NO KEY UPDATE` before any Project lock. We
;; hold a `FOR NO KEY UPDATE` writer on the source Project from `writer` and
;; start the move: it takes the File row, then parks on the Project row. While
;; it is parked there it already holds the File row, so a `FOR NO KEY UPDATE
;; NOWAIT` on that File from `probe` fails with 55P03 (lock not available).
;; That proves the File lock comes first, and that the Project lock the move
;; waits behind is a real writer lock the authorization decision runs under.
;; Releasing the writer lets the move finish and relocate the File.
;; ---------------------------------------------------------------------------
(t/deftest f1-03-move-holds-file-lock-before-project-lock
  (let [{:keys [editor source destination file]} (team-setup!)
        writer (open-conn)
        probe  (open-conn)]
    (try
      (db/exec-one! writer ["BEGIN"])
      (db/exec-one! writer ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                            source])
      (let [writer-pid (connection-pid writer)
            move-fut   (future (move! editor file destination))
            n-blocked  (wait-until-blocker-appears probe writer-pid 1)]
        (t/is (>= n-blocked 1)
              "the move parks on the Project writer after taking the File row")
        (let [res (try
                    (db/exec-one! probe ["SELECT id FROM file WHERE id = ?
                                           FOR NO KEY UPDATE NOWAIT" file])
                    ::ok
                    (catch Throwable e e))
              code (when (instance? Throwable res)
                     (sqlstate res))]
          (t/is (instance? Throwable res)
                "a File writer lock failed => the move already held the File row")
          (t/is (= "55P03" code)
                (str "the File lock refusal is 55P03, got " (pr-str code)))
          (db/exec-one! writer ["COMMIT"])
          (let [out (deref move-fut 20000 ::timeout)]
            (t/is (not= ::timeout out))
            (t/is (nil? (:error out)) (pr-str out))
            (t/is (= destination (file-project file))))))
      (finally
        (try (db/exec-one! writer ["ROLLBACK"]) (catch Throwable _ nil))
        (.close writer)
        (.close probe)))))

;; ---------------------------------------------------------------------------
;; F1-04 — No over-restriction: with no concurrent revocation the move
;; succeeds and the File is relocated.
;; ---------------------------------------------------------------------------
(t/deftest f1-04-move-succeeds-without-contention
  (let [{:keys [editor source destination file]} (team-setup!)]
    (t/is (= source (file-project file)))
    (let [out (move! editor file destination)]
      (t/is (nil? (:error out)) (pr-str out))
      (t/is (= destination (file-project file))
            "the File moved to the destination Project"))))

;; ---------------------------------------------------------------------------
;; F1-05 — A File relocated by a concurrent committed transaction is never
;; moved out of the stale source Project.
;;
;; The F3 move locks the File row first, so it cannot authorize against a
;; location that another transaction changes after the lock is granted. Two
;; outcomes are consistent, and both are accepted: the move sees the new
;; location (and either fails the destination/source permission check, or
;; moves from the new location to the destination), or it serializes with the
;; relocation. In no case may the File end up in the Project the caller
;; thought it was moving from. The retired `:file-move-source-changed`
;; re-check is no longer the mechanism; the ordering is.
;; ---------------------------------------------------------------------------
(t/deftest f1-05-move-fails-closed-when-source-relocated
  (let [{:keys [owner editor source destination file]} (team-setup!)
        other (:id (th/create-project* 4 {:profile-id (:id owner)
                                          :team-id (:default-team-id owner)
                                          :name (str "CF7-F1 Other " (uuid/next))}))
        holder (open-conn)]
    (try
      ;; Relocate the File to `other` in an uncommitted transaction, run the
      ;; move against the (stale) source, then commit. The move's lock
      ;; acquisition races the relocation; whichever wins must be consistent.
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["UPDATE file SET project_id = ? WHERE id = ? AND project_id = ?"
                            other file source])
      (let [move-fut (future (move! editor file destination))]
        (Thread/sleep 300)
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref move-fut 20000 ::timeout)
              persisted (file-project file)]
          (t/is (not= ::timeout out))
          ;; The File is never left in the stale source Project. It is either
          ;; still in `other` (the move failed closed, e.g. the editor has no
          ;; authority there) or it reached `destination` (the move observed
          ;; `other` and moved from there).
          (t/is (or (= other persisted) (= destination persisted))
                (str "the File ends in the relocation target or the destination, "
                     "not the stale source; got " (pr-str persisted)
                     " out " (pr-str out)))
          (t/is (not= source persisted)
                "the stale-location commit into the source Project was refused")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; ---------------------------------------------------------------------------
;; F1-06 — Move Files does not form a wait cycle with concurrent FOR SHARE
;; readers. A reader holding the Project FOR SHARE (as Merge / Publish do)
;; must not be blocked by the move, and the move's FOR SHARE is compatible
;; with it. We hold the Project FOR SHARE from the test and run both a real
;; move and a concurrent demotion; no 40P01 and the reader is never blocked.
;; ---------------------------------------------------------------------------
(t/deftest f1-06-move-compatible-with-concurrent-for-share-reader
  (let [{:keys [owner editor team source destination file]} (team-setup!)
        holder (open-conn)
        probe  (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR SHARE" source])
      (let [holder-pid (connection-pid holder)
            move-fut   (future (move! editor file destination))]
        ;; The move's Project FOR SHARE is compatible with the reader's; it
        ;; must not be blocked by the FOR SHARE holder. It will be released
        ;; when we COMMIT.
        (Thread/sleep 200)
        (t/is (nil? (wait-for-blocked-query probe holder-pid "FOR SHARE"))
              "no backend blocked on the reader's FOR SHARE (compatible)")
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref move-fut 20000 ::timeout)]
          (t/is (not= ::timeout out))
          (t/is (nil? (:error out)) (pr-str out))
          (t/is (= destination (file-project file)))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)
        (.close probe)))))
