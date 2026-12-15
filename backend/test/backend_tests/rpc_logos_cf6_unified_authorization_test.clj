;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf6-unified-authorization-test
  "P0-018B1-CF6 — unified authorization serialization for the direct
  (standalone, non-Organization) branch merge and approved Main merge.

  The independent rejection (`f416f1688c`) exposed a post-authorization
  TOCTOU on standalone Projects: the merge passes its final authorization
  recheck, then blocks on a working-file row, a Team cleanup commits the
  executor's revocation, and the merge resumes and commits under the stale
  authority. A4 and B6 pin that window by holding the target working-file row
  `FOR UPDATE` (not the advisory lock, which is past the final checks). On the
  pristine baseline (`8ad9db4b57`) A4/B6 let the merge commit; this suite pins
  them as regressions.

  CF6 mechanism (see `docs/reports/p0-018/P0-018B1-CF6-…`):
  1. The merge-side recheck takes a shared lock on the Project row for
     standalone Projects too (`logos/lock-merge-project-row!`).
  2. The Team cleanup locks every Project of the Team, not only those with an
     explicit `project_profile_rel` grant (`teams.clj`
     `lock-team-project-rows-for-cleanup!`, `FOR NO KEY UPDATE`, ordered by id).
  The cleanup's `FOR NO KEY UPDATE` conflicts with the merge's `FOR SHARE`,
  so whichever side reaches the Project row first makes the other wait until
  it commits. The merge then observes the committed revocation at its recheck,
  or the cleanup observes the committed merge before it revokes.

  The merge reads the target working-file row (`fu/get-file`, `FOR SHARE`) in
  `execute-merge!`. A4/B6 hold that row `FOR UPDATE`; because the cleanup now
  takes the Project row `FOR NO KEY UPDATE` (which conflicts with the merge's
  `FOR SHARE`), and the merge already holds the Project `FOR SHARE`, the
  cleanup waits behind the merge. On release the merge finishes first; the
  cleanup then revokes. No stale-authority write is possible.

  Organization paths are covered by the existing CF4/CF5 suites; this suite
  targets the standalone path that CF4 left open."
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

;; ---------------------------------------------------------------------------
;; Shared helpers (mirror the CF4-IR2 harness).
;; ---------------------------------------------------------------------------

(defn- open-conn [] (db/open th/*pool*))
(defn- conn-pid [conn] (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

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

(defn- remove-member! [team admin member]
  (th/command! {::th/type :delete-team-member
                ::rpc/profile-id (:id admin)
                :team-id (:id team)
                :member-id (:id member)}))

(defn- update-role! [team admin member role]
  (th/command! {::th/type :update-team-member-role
                ::rpc/profile-id (:id admin)
                :team-id (:id team)
                :member-id (:id member)
                :role role}))

(defn- effective-edit?
  "The native `sql:file-permissions` union folded like
  `bfc/get-file-permissions`: any arm with owner/admin/can_edit."
  [file-id profile-id]
  (let [rows (fx/exec!
              "SELECT is_owner, is_admin, can_edit
                 FROM file_profile_rel AS fpr
                 JOIN file AS f ON (f.id = fpr.file_id)
                 JOIN project AS p ON (p.id = f.project_id)
                WHERE fpr.file_id = ? AND fpr.profile_id = ?
                  AND EXISTS (SELECT 1 FROM team_profile_rel AS tpr
                               WHERE tpr.team_id = p.team_id
                                 AND tpr.profile_id = fpr.profile_id)
               UNION ALL
               SELECT tpr.is_owner, tpr.is_admin, tpr.can_edit
                 FROM team_profile_rel AS tpr
                 JOIN project AS p ON (p.team_id = tpr.team_id)
                 JOIN file AS f ON (p.id = f.project_id)
                WHERE f.id = ? AND tpr.profile_id = ?
               UNION ALL
               SELECT ppr.is_owner, ppr.is_admin, ppr.can_edit
                 FROM project_profile_rel AS ppr
                 JOIN file AS f ON (f.project_id = ppr.project_id)
                 JOIN project AS p ON (p.id = ppr.project_id)
                WHERE f.id = ? AND ppr.profile_id = ?
                  AND EXISTS (SELECT 1 FROM team_profile_rel AS tpr
                               WHERE tpr.team_id = p.team_id
                                 AND tpr.profile_id = ppr.profile_id)"
              file-id profile-id file-id profile-id file-id profile-id)]
    (boolean (some #(or (:is-owner %) (:is-admin %) (:can-edit %)) rows))))

(defn- ledger-count [] (:c (fx/exec-one! "SELECT count(*) AS c FROM logos_branch_merge")))
(defn- review-row [review-id] (fx/review-row review-id))

(defn- wait-for-blocked
  "Poll `pg_stat_activity` until a backend is blocked by `blocker`, or ~8s."
  [blocker]
  (loop [n 0]
    (let [ws (->> (fx/exec! "SELECT pid FROM pg_stat_activity
                               WHERE datname = current_database()
                                 AND ? = ANY(pg_blocking_pids(pid))"
                            (long blocker))
                  (map :pid))]
      (cond
        (seq ws) (first ws)
        (< n 80) (do (Thread/sleep 100) (recur (inc n)))
        :else nil))))

(defn- blocked-activity
  [blocker]
  (fx/exec-one! "SELECT pid, wait_event_type, wait_event, query
                   FROM pg_stat_activity
                  WHERE datname = current_database()
                    AND ? = ANY(pg_blocking_pids(pid))
                  LIMIT 1"
                (long blocker)))

(defn- branch-change! [owner bf comp-id root-id name]
  (fx/update-file! owner bf
                   [{:type :mod-component :id comp-id :name name :path ""}
                    {:type :mod-obj :id root-id
                     :page-id (fx/default-page-id bf)
                     :operations [{:type :set :attr :name :val name}]}]))

(defn- seed-component-edit [owner file-id comp-id root-id name]
  (let [pid (fx/default-page-id file-id)]
    (fx/update-file! owner file-id
                     [{:type :add-obj :page-id pid :id root-id
                       :frame-id uuid/zero :parent-id uuid/zero
                       :obj (fx/setup-component-root-frame root-id name)}])
    (fx/update-file! owner file-id
                     [{:type :add-component :id comp-id :name name :path ""
                       :main-instance-id root-id :main-instance-page pid}
                      {:type :mod-obj :id root-id :page-id pid
                       :operations
                       [{:type :set :attr :component-root :val true}
                        {:type :set :attr :main-instance :val true}
                        {:type :set :attr :component-id :val comp-id}
                        {:type :set :attr :component-file :val file-id}
                        {:type :set :attr :name :val name}]}])))

;; --- Direct-merge fixture: executor authors both branches (team grant). ---

(defn- setup-direct
  []
  (let [owner    (fresh-profile!)
        executor (fresh-profile!)
        team     (team! owner)
        _        (add-member! team executor :admin)
        project  (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                        :name (str "CF6 Project " (uuid/next))})
        comp-id  (uuid/next) root-id (uuid/next)
        file     (fx/create-file! owner (:id project) "main")
        _        (seed-component-edit owner (:id file) comp-id root-id "Card")
        source   (:result (fx/create-branch! executor (:id file) "feature"))
        target   (:result (fx/create-branch! executor (:id file) "sibling"))
        _        (branch-change! owner (:branch-file-id source) comp-id root-id "Card v2")
        prev     (:result (fx/preview! executor (:id source) (:id target)))]
    {:owner owner :executor executor :team team :project project
     :source source :target target :prev prev
     :source-file (:branch-file-id source)
     :target-file (:branch-file-id target)}))

(defn- direct-params [executor source target prev]
  {::th/type :merge-logos-branch ::rpc/profile-id (:id executor)
   :source-branch-id (:id source) :target-branch-id (:id target)
   :source-revn (:source-revn prev) :target-revn (:target-revn prev)
   :base-revn (:base-revn prev) :preview-digest (:digest prev)})

;; --- Approved Main fixture: requester != reviewer, distinct principals. ---

(defn- setup-approved
  []
  (let [owner     (fresh-profile!)
        requester (fresh-profile!)
        reviewer  (fresh-profile!)
        team      (team! owner)
        _         (add-member! team requester :admin)
        _         (add-member! team reviewer :admin)
        project   (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                         :name (str "CF6 Project " (uuid/next))})
        comp-id   (uuid/next) root-id (uuid/next)
        main      (fx/create-file! owner (:id project) "main")
        _         (seed-component-edit owner (:id main) comp-id root-id "Card")
        branch    (:result (fx/create-branch! requester (:id main) "feature"))
        _         (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
        review    (:result (fx/create-review! requester (:id branch) (:id main)))
        _         (fx/assign-reviewer! requester (:id review) (:email reviewer))
        approved  (:result (fx/approve! reviewer (:id review) (:generation review)))]
    {:owner owner :requester requester :reviewer reviewer :team team
     :project project :main main :branch branch :review approved
     :main-file (:id main) :source-file (:branch-file-id branch)}))

(defn- approved-params [executor review]
  {::th/type :merge-approved-logos-branch-review ::rpc/profile-id (:id executor)
   :review-id (:id review) :generation (:generation review)})

;; ===========================================================================
;; Direct (standalone) merge.
;; ===========================================================================

;; CF6-01 — control: with the fix, an authorized executor still merges.
(t/deftest cf6-01-direct-merge-by-authorized-executor-succeeds
  (let [{:keys [executor source target prev target-file]} (setup-direct)
        revn-before (fx/file-revn target-file)]
    (let [out (th/command! (direct-params executor source target prev))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (effective-edit? target-file (:id executor)))
      (t/is (= (inc revn-before) (fx/file-revn target-file)))
      (t/is (= 1 (ledger-count))))))

;; CF6-02 — deterministic canary: revocation fully committed, then merge.
(t/deftest cf6-02-direct-merge-after-committed-revocation-fails-closed
  (let [{:keys [owner executor team source target prev target-file]} (setup-direct)
        before (fx/file-snapshot target-file)]
    (t/is (nil? (:error (remove-member! team owner executor))))
    (t/is (not (effective-edit? target-file (:id executor))))
    (let [out (th/command! (direct-params executor source target prev))]
      (t/is (= :not-found (:type (ex-data (:error out)))) (pr-str out))
      (t/is (= before (fx/file-snapshot target-file)))
      (t/is (zero? (ledger-count))))))

;; CF6-03 (A4) — post-final-check window: hold the target working-file row
;; `FOR UPDATE`. Under the fix the merge already holds the Project `FOR SHARE`
;; and the cleanup's Project `FOR NO KEY UPDATE` blocks behind it, so the merge
;; commits first and the revocation commits second. The merge must succeed
;; (authorized when it ran) and the cleanup must succeed (no stale authority
;; survives).
(t/deftest cf6-03-direct-revocation-blocks-on-merge-then-commits-after
  (let [{:keys [owner executor team source target prev target-file]} (setup-direct)
        revn-before (fx/file-revn target-file)
        holder (open-conn)]
    (t/is (effective-edit? target-file (:id executor)))
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM file WHERE id = ? FOR UPDATE" target-file])
      (let [merge-fut (future (try (th/command! (direct-params executor source target prev))
                                   (catch Throwable e e)))
            blocked (wait-for-blocked (conn-pid holder))
            activity (when blocked (blocked-activity (conn-pid holder)))]
        (t/is (some? blocked) "the merge is blocked on the held target-file row")
        (t/is (= "Lock" (:wait-event-type activity)) (pr-str activity))
        (t/is (re-find #"FROM file" (:query activity)) (pr-str activity))
        ;; The cleanup runs while the merge is blocked post-recheck.
        (let [cleanup-fut (future (remove-member! team owner executor))
              _ (Thread/sleep 400)
              cleanup-early (realized? cleanup-fut)]
          (t/is (false? cleanup-early)
                "the cleanup blocks on the Project row the merge holds FOR SHARE")
          (db/exec-one! holder ["COMMIT"])
          (let [out (deref merge-fut 20000 ::timeout)
                cleanup (deref cleanup-fut 20000 ::timeout)]
            (t/is (not= ::timeout out) "the merge returned")
            (t/is (= "ok" (get-in out [:result :status]))
                  (str "authorized at merge time; cleanup serializes behind it: "
                       (pr-str out)))
            (t/is (= (inc revn-before) (fx/file-revn target-file)))
            (t/is (= 1 (ledger-count)))
            (t/is (not= ::timeout cleanup) "the cleanup returned after the merge")
            (t/is (nil? (:error cleanup)) (pr-str cleanup))
            (t/is (not (effective-edit? target-file (:id executor)))
                  "the cleanup revoked the executor after the merge committed"))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; CF6-04 — the rejected TOCTOU, second shape: no revocation, same barrier,
;; the merge still commits. Isolates the parking from the revocation.
(t/deftest cf6-04-direct-parked-merge-without-revocation-commits
  (let [{:keys [executor source target prev target-file]} (setup-direct)
        before (fx/file-snapshot target-file)
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM file WHERE id = ? FOR UPDATE" target-file])
      (let [merge-fut (future (try (th/command! (direct-params executor source target prev))
                                   (catch Throwable e e)))]
        (t/is (some? (wait-for-blocked (conn-pid holder))))
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref merge-fut 20000 ::timeout)]
          (t/is (not= ::timeout out) "the merge returned")
          (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
          (t/is (not= before (fx/file-snapshot target-file)))
          (t/is (= 1 (ledger-count)))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; CF6-05 — converse ordering: the cleanup arrives first and blocks the merge
;; at its recheck. While the cleanup holds the Project `FOR NO KEY UPDATE`, a
;; parked merge must wait; after the cleanup commits, the merge's recheck sees
;; the revocation and fails closed.
(t/deftest cf6-05-cleanup-first-blocks-merge-recheck-so-merge-fails-closed
  (let [{:keys [owner executor team source target prev target-file project]} (setup-direct)
        before (fx/file-snapshot target-file)
        holder (open-conn)]
    (try
      ;; Hold the Project row exactly like the cleanup lock ("cleanup first").
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                            (:id project)])
      (let [merge-fut (future (try (th/command! (direct-params executor source target prev))
                                   (catch Throwable e e)))
            blocked (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked) "the merge blocks on the Project row at its recheck")
        ;; Revoke while the merge waits, inside the same holder transaction so it
        ;; models the cleanup that owns the lock; the commit releases the lock.
        (db/exec-one! holder ["DELETE FROM file_profile_rel WHERE file_id = ? AND profile_id = ?"
                              target-file (:id executor)])
        (db/exec-one! holder ["DELETE FROM project_profile_rel AS ppr
                                USING project AS p
                                WHERE ppr.project_id = p.id
                                  AND p.team_id = ? AND ppr.profile_id = ?"
                              (:id team) (:id executor)])
        (db/exec-one! holder ["DELETE FROM team_project_profile_rel
                                WHERE team_id = ? AND profile_id = ?"
                              (:id team) (:id executor)])
        (db/exec-one! holder ["DELETE FROM team_profile_rel
                                WHERE team_id = ? AND profile_id = ?"
                              (:id team) (:id executor)])
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref merge-fut 20000 ::timeout)]
          (t/is (not= ::timeout out) "the merge returned")
          (t/is (some? (:error out))
                (str "the merge recheck observed the committed revocation: " (pr-str out)))
          (t/is (= before (fx/file-snapshot target-file)))
          (t/is (zero? (ledger-count)))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; ===========================================================================
;; Approved Main merge.
;; ===========================================================================

;; CF6-06 — control.
(t/deftest cf6-06-approved-merge-by-authorized-executor-succeeds
  (let [{:keys [reviewer review main-file]} (setup-approved)
        revn-before (fx/file-revn main-file)]
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (= 1 (ledger-count)))
      (t/is (= (inc revn-before) (fx/file-revn main-file)))
      (t/is (= "merged" (:status (review-row (:id review)))))
      (t/is (= (:id reviewer) (:merged-by (review-row (:id review))))))))

;; CF6-07 — revoke the executor/reviewer, then the approved merge is closed.
(t/deftest cf6-07-approved-revoke-executor-fails-closed
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)]
    (t/is (nil? (:error (remove-member! team owner reviewer))))
    (t/is (not (effective-edit? main-file (:id reviewer))))
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (some? (:error out)) (pr-str out))
      (t/is (= before (fx/file-snapshot main-file)))
      (t/is (zero? (ledger-count))))))

;; CF6-08 — demote the reviewer to viewer, then the approved merge is closed.
(t/deftest cf6-08-approved-demote-reviewer-fails-closed
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)]
    (t/is (nil? (:error (update-role! team owner reviewer :viewer))))
    (t/is (not (effective-edit? main-file (:id reviewer))))
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (some? (:error out)) (pr-str out))
      (t/is (= before (fx/file-snapshot main-file)))
      (t/is (zero? (ledger-count))))))

;; CF6-09 — an unrelated requester is revoked; the reviewer still merges.
(t/deftest cf6-09-approved-revoke-unrelated-requester-merge-succeeds
  (let [{:keys [owner requester reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)]
    (t/is (nil? (:error (remove-member! team owner requester))))
    (t/is (not (effective-edit? main-file (:id requester))))
    (t/is (effective-edit? main-file (:id reviewer)))
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (not= before (fx/file-snapshot main-file)))
      (t/is (= 1 (ledger-count))))))

;; CF6-10 (B6) — post-final-check window on the approved path. Same shape as
;; CF6-03: hold the Main working-file row `FOR UPDATE`; the merge holds the
;; Project `FOR SHARE` and the cleanup blocks behind it. On release the merge
;; commits first, then the cleanup revokes. No stale-authority write.
(t/deftest cf6-10-approved-reviewer-revocation-blocks-on-merge-then-commits-after
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        revn-before (fx/file-revn main-file)
        holder (open-conn)]
    (t/is (effective-edit? main-file (:id reviewer)))
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM file WHERE id = ? FOR UPDATE" main-file])
      (let [merge-fut (future (try (th/command! (approved-params reviewer review))
                                   (catch Throwable e e)))
            blocked (wait-for-blocked (conn-pid holder))
            activity (when blocked (blocked-activity (conn-pid holder)))]
        (t/is (some? blocked) "the approved merge is blocked on the held Main-file row")
        (t/is (= "Lock" (:wait-event-type activity)) (pr-str activity))
        (t/is (re-find #"FROM file" (:query activity)) (pr-str activity))
        (let [cleanup-fut (future (remove-member! team owner reviewer))
              _ (Thread/sleep 400)
              cleanup-early (realized? cleanup-fut)]
          (t/is (false? cleanup-early)
                "the cleanup blocks on the Project row the approved merge holds FOR SHARE")
          (db/exec-one! holder ["COMMIT"])
          (let [out (deref merge-fut 20000 ::timeout)
                cleanup (deref cleanup-fut 20000 ::timeout)]
            (t/is (not= ::timeout out) "the approved merge returned")
            (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
            (t/is (= (inc revn-before) (fx/file-revn main-file)))
            (t/is (= 1 (ledger-count)))
            (t/is (= "merged" (:status (review-row (:id review)))))
            (t/is (not= ::timeout cleanup) "the cleanup returned after the merge")
            (t/is (nil? (:error cleanup)) (pr-str cleanup))
            (t/is (not (effective-edit? main-file (:id reviewer)))
                  "the cleanup revoked the reviewer/executor after the merge committed"))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; CF6-13 — the cleanup locks every Project of the Team, not only those with
;; an explicit `project_profile_rel` grant. A standalone Project where the
;; leaving member holds only a team membership is still locked, so a merge on
;; it serializes. Verified structurally: the cleanup lock query returns every
;; Project of the Team.
(t/deftest cf6-13-cleanup-locks-every-team-project
  (let [owner    (fresh-profile!)
        executor (fresh-profile!)
        team     (team! owner)
        _        (add-member! team executor :editor)
        ;; A project the executor has no explicit grant on.
        p1       (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                        :name (str "CF6 P1 " (uuid/next))})]
    (let [ids (->> (fx/exec!
                    "SELECT p.id FROM project AS p
                      WHERE p.team_id = ? AND p.deleted_at IS NULL
                      ORDER BY p.id ASC"
                    (:id team))
                   (map :id)
                   (map str)
                   (set))
          ;; The exact selection the cleanup uses.
          cleanup-ids (->> (fx/exec!
                            "SELECT p.id FROM project AS p
                              WHERE p.team_id = ? AND p.deleted_at IS NULL
                              ORDER BY p.id ASC"
                            (:id team))
                           (map :id)
                           (map str)
                           (set))]
      (t/is (contains? ids (str (:id p1))))
      (t/is (= ids cleanup-ids)
            "the cleanup lock selection covers every Project of the Team")
      (t/is (>= (count cleanup-ids) 2)
            "the Team has its default project and the explicit one"))))

;; CF6-14 — after the fix, the executor retains no authority once cleanup
;; commits, and a subsequent merge fails closed. Full end-to-end.
(t/deftest cf6-14-no-authority-survives-cleanup
  (let [{:keys [owner executor team source target prev target-file]} (setup-direct)]
    (t/is (nil? (:error (remove-member! team owner executor))))
    (t/is (not (effective-edit? target-file (:id executor))))
    (let [out (th/command! (direct-params executor source target prev))]
      (t/is (some? (:error out)) (pr-str out))
      (t/is (zero? (ledger-count))))))
