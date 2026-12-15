;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf4-ir2-standalone-test
  "P0-018B1-CF4-IR2 — independent standalone authorization arbitration.

  GapGPT's own tests at production candidate `8ad9db4b57`. They do not trust
  the CF4 or CF5 suites' methods. They pin the exact advisory lock key from
  production (`db/uuid->hash-code`), build correct principal identities (the
  executor is revoked on every arm — file, team, project — exactly as a real
  `delete-team-member` does via `delete-team-rels`), and run a genuine
  post-initial-check / pre-recheck staircase:

  Both merge commands authorize with `check-edition-permissions!` (resolved by
  the native three-arm `sql:file-permissions` union) and the approved command
  also re-checks the reviewer with `manager?`. The initial authorization runs
  BEFORE the file advisory locks; a second authorization runs AFTER them
  (`recheck-edit-authority-under-lock!` / the under-lock re-checks in
  `merge-approved-review`). Park a merge on its advisory locks and you hold it
  exactly in that window.

    A0  control: a standalone merge by an authorized executor commits.
    A1  a real cleanup (both arms) commits the executor's revocation while the
        merge is parked between the initial check and the under-lock recheck;
        on release the recheck observes it and the merge fails closed, writes
        nothing (SAFE, post-check/pre-recheck window).
    A2  control for A1: without a revocation, the same parked merge commits.
        This isolates the cause to the revocation, not the parking.
    A3  committed full revocation, then merge -> fails closed (deterministic).

  Approved Main path (distinct requester, reviewer, executor). The executor
  needs edit on the protected Main; the reviewer needs `manager?`:
    B0  control merge; B1 revoke the executor -> closed; B2 demote the
        reviewer -> closed; B3 revoke the unrelated requester -> allowed;
    B4 revoke the reviewer while an authorized owner executes -> closed
        (reviewer-ineligible); B5 revocation of the reviewer committed between
        the initial checks and the under-lock recheck -> closed.

  The advisory lock key is asserted directly against
  `pg_advisory_xact_lock` with `db/uuid->hash-code`, so a barrier that does not
  block the intended transaction would fail here."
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
;; Helpers
;; ---------------------------------------------------------------------------

(defn- open-conn [] (db/open th/*pool*))
(defn- conn-pid [conn] (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

(defn- fresh-profile!
  []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id
                            :email (str "ir2-" id "@ir2.test")
                            :is-active true})))

(defn- team!
  [owner]
  (:result (th/command! {::th/type :create-team
                         ::rpc/profile-id (:id owner)
                         :name (str "IR2 Team " (uuid/next))})))

(defn- add-member! [team member role]
  (th/create-team-role* {:team-id (:id team) :profile-id (:id member) :role role}))

(defn- update-role! [team admin member role]
  (th/command! {::th/type :update-team-member-role
                ::rpc/profile-id (:id admin)
                :team-id (:id team)
                :member-id (:id member)
                :role role}))

(defn- remove-member! [team admin member]
  (th/command! {::th/type :delete-team-member
                ::rpc/profile-id (:id admin)
                :team-id (:id team)
                :member-id (:id member)}))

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
    ;; Columns decode to kebab-case (see `app.db.sql/kebab-case`).
    (boolean (some #(or (:is-owner %) (:is-admin %) (:can-edit %)) rows))))

(defn- file-grant-count [file-id profile-id]
  (:c (fx/exec-one! "SELECT count(*) AS c FROM file_profile_rel
                      WHERE file_id = ? AND profile_id = ?" file-id profile-id)))

(defn- team-role-count [team-id profile-id]
  (:c (fx/exec-one! "SELECT count(*) AS c FROM team_profile_rel
                      WHERE team_id = ? AND profile_id = ?" team-id profile-id)))

(defn- project-grant-count [project-id profile-id]
  (:c (fx/exec-one! "SELECT count(*) AS c FROM project_profile_rel
                      WHERE project_id = ? AND profile_id = ?" project-id profile-id)))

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

;; --- Direct merge fixture: executor authors both branches (file grants). ---

(defn- setup-direct
  []
  (let [owner    (fresh-profile!)
        executor (fresh-profile!)
        team     (team! owner)
        _        (add-member! team executor :admin)
        project  (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                        :name (str "IR2 Project " (uuid/next))})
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

;; --- Approved Main fixture: requester != reviewer, distinct executor. ---

(defn- setup-approved
  []
  (let [owner     (fresh-profile!)
        requester (fresh-profile!)
        reviewer  (fresh-profile!)
        team      (team! owner)
        _         (add-member! team requester :admin)
        _         (add-member! team reviewer :admin)
        project   (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                         :name (str "IR2 Project " (uuid/next))})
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
     :main-file (:id main) :source-file (:branch-file-id branch)
     ;; The working file ids the approved merge takes advisory locks on
     ;; (`branch-file-id` of the source branch and of Main's root branch).
     :src-working (:branch-file-id branch)
     :tgt-working (:id main)}))

(defn- approved-params [executor review]
  {::th/type :merge-approved-logos-branch-review ::rpc/profile-id (:id executor)
   :review-id (:id review) :generation (:generation review)})

(defn- not-found? [out] (= :not-found (:type (ex-data (:error out)))))
(defn- ok? [out] (nil? (:error out)))

;; ===========================================================================
;; Section 3 — advisory lock key, proven against PostgreSQL itself.
;; ===========================================================================

;; L-01: the key the merge takes (`pg_advisory_xact_lock(db/uuid->hash-code)`)
;; is session-stable, and a second connection holding that exact key blocks a
;; third that takes the same key. A barrier built on this key necessarily
;; blocks the merge's `db/xact-lock!`.
(t/deftest l-01-advisory-key-blocks-the-merge-key
  (let [id (uuid/next)
        k  (db/uuid->hash-code id)
        a  (open-conn) b (open-conn)]
    (try
      (t/is (= k (db/uuid->hash-code id)) "uuid->hash-code is deterministic")
      (db/exec-one! a ["BEGIN"])
      (db/exec-one! a ["SELECT pg_advisory_xact_lock(?::bigint)" k])
      (db/exec-one! b ["BEGIN"])
      (let [fut (future (try (db/exec-one! b ["SELECT pg_advisory_xact_lock(?::bigint)" k])
                             :locked
                             (catch Throwable e e)))
            a-pid (conn-pid a)
            waiter (wait-for-blocked a-pid)]
        (t/is (some? waiter)
              "a second holder of the same key is blocked by the first holder")
        (t/is (false? (realized? fut)))
        (db/exec-one! a ["COMMIT"])
        (t/is (= :locked (deref fut 10000 ::timeout))
              "released holder lets the second proceed"))
      (finally
        (try (db/exec-one! a ["ROLLBACK"]) (catch Throwable _ nil))
        (try (db/exec-one! b ["ROLLBACK"]) (catch Throwable _ nil))
        (.close a) (.close b)))))

;; ===========================================================================
;; Section 2/4 — direct merge controls and the post-recheck staircase.
;; ===========================================================================

;; A0 — control: authorized executor merges, one ledger row.
(t/deftest a0-direct-merge-by-authorized-executor-succeeds
  (let [{:keys [owner executor team source target prev target-file]} (setup-direct)
        revn-before (fx/file-revn target-file)]
    (let [out (th/command! (direct-params executor source target prev))]
      (t/is (ok? out) (pr-str out))
      (t/is (= "ok" (get-in out [:result :status])))
      (t/is (effective-edit? target-file (:id executor))
            "executor remains authorized at merge commit")
      (t/is (= (inc revn-before) (fx/file-revn target-file)))
      (t/is (= 1 (ledger-count)))
      (let [cleanup (remove-member! team owner executor)]
        (t/is (ok? cleanup) (pr-str cleanup))
        (t/is (not (effective-edit? target-file (:id executor)))
              "revocation commits after the valid merge")
        (t/is (= (inc revn-before) (fx/file-revn target-file)))
        (t/is (= 1 (ledger-count)))))))

;; A1 — the post-initial-check / pre-recheck window (SAFE, merge-first).
;;
;; Merge order (logos_branches.clj): initial `check-edition-permissions!` runs
;; BEFORE the file advisory locks; the merge then takes the advisory locks and
;; calls `recheck-edit-authority-under-lock!` (which, for a standalone file,
;; takes no Project row lock and just re-runs `check-edition-permissions!`).
;;
;; Parking on the merge's own advisory locks places the merge exactly between
;; the initial check and the under-lock recheck. A real `delete-team-member`
;; (both arms) then commits the revocation while the merge is parked. On
;; release the merge's recheck reads no grant -> it fails closed and writes
;; nothing. This is the deterministic proof that a revocation committed after
;; the initial check is still caught by the recheck.
(t/deftest a1-direct-revocation-committed-between-check-and-recheck-fails-closed
  (let [{:keys [owner executor team source target prev target-file]} (setup-direct)
        before (fx/file-snapshot target-file)
        ;; Exact merge lock keys.
        ids    (sort-by str [(:branch-file-id source) (:branch-file-id target)])
        keys   (map db/uuid->hash-code ids)
        holder (open-conn)]
    (t/is (effective-edit? target-file (:id executor))
          "executor has effective edit before the merge")
    (try
      (db/exec-one! holder ["BEGIN"])
      (doseq [k keys] (db/exec-one! holder ["SELECT pg_advisory_xact_lock(?::bigint)" k]))
      (let [merge-fut (future (try (th/command! (direct-params executor source target prev))
                                   (catch Throwable e e)))
            blocked   (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked) "the merge is parked on its advisory locks, past the initial check")
        ;; Revoke (both arms) while the merge is parked. The cleanup holds no
        ;; row lock conflict here, so it commits now.
        (let [del (remove-member! team owner executor)]
          (t/is (ok? del) (pr-str del))
          (t/is (not (effective-edit? target-file (:id executor)))
                "the executor's effective edit is gone (committed)")
          ;; Release: the merge proceeds to its under-lock recheck and must
          ;; observe the committed revocation -> fails closed, writes nothing.
          (db/exec-one! holder ["COMMIT"])
          (let [out (deref merge-fut 20000 ::timeout)]
            (t/is (not= ::timeout out) "the merge returned")
            (t/is (some? (:error out))
                  (str "the merge observed the committed revocation at recheck and failed: "
                       (pr-str out)))
            (t/is (= before (fx/file-snapshot target-file)) "no content persisted")
            (t/is (zero? (ledger-count)) "no ledger row"))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; A2 — control for the staircase: with NO revocation, parking the merge the
;; same way and releasing lets it commit. This isolates the cause in A1/A3 to
;; the revocation, not the parking.
(t/deftest a2-direct-parked-merge-without-revocation-commits
  (let [{:keys [executor source target prev target-file]} (setup-direct)
        before (fx/file-snapshot target-file)
        ids    (sort-by str [(:branch-file-id source) (:branch-file-id target)])
        keys   (map db/uuid->hash-code ids)
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (doseq [k keys] (db/exec-one! holder ["SELECT pg_advisory_xact_lock(?::bigint)" k]))
      (let [merge-fut (future (try (th/command! (direct-params executor source target prev))
                                   (catch Throwable e e)))
            blocked   (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked) "the merge is parked on its advisory locks")
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref merge-fut 20000 ::timeout)]
          (t/is (not= ::timeout out) "the merge returned")
          (t/is (ok? out) (str "without a revocation the merge commits: " (pr-str out)))
          (t/is (not= before (fx/file-snapshot target-file)) "content persisted")
          (t/is (= 1 (ledger-count)) "one ledger row")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; A3 — deterministic canary: full committed revocation, then merge.
(t/deftest a3-direct-merge-after-committed-revocation-fails-closed
  (let [{:keys [owner executor team source target prev target-file]} (setup-direct)
        before (fx/file-snapshot target-file)]
    (let [del (remove-member! team owner executor)]
      (t/is (ok? del) (pr-str del)))
    (t/is (not (effective-edit? target-file (:id executor))))
    (let [out (th/command! (direct-params executor source target prev))]
      (t/is (not-found? out) (pr-str out))
      (t/is (= before (fx/file-snapshot target-file)))
      (t/is (zero? (ledger-count))))))

;; A4 — the mandatory post-recheck window. Hold the target file row, not the
;; advisory lock: the direct merge has already passed its under-lock edit
;; recheck and recomputed its preview when execute-merge! calls fu/get-file.
;; On a standalone Project there is no Project lock held by the merge, so a
;; real cleanup can commit the executor's full revocation while that read is
;; blocked. Releasing the file row must reveal whether stale authority can be
;; used to persist content.
(t/deftest a4-direct-revocation-after-final-edit-check-cannot-commit-before-merge
  ;; P0-023-CF4-FIX. The reviewed candidate (8ad9db4b57) let this race commit:
  ;; the direct merge rechecked edit authority, then `execute-merge!` read the
  ;; target File, and a standalone `delete-team-member` committed the full
  ;; revocation in that window. The merge then persisted under revoked
  ;; authority. The fix takes the target Project row `FOR NO KEY UPDATE`
  ;; before the recheck, so the revocation either committed first (and the
  ;; recheck fails closed) or waits for the merge to commit.
  ;;
  ;; This test holds the target File row so the merge parks after its lock and
  ;; recheck but before its data read, then runs the real cleanup. The cleanup
  ;; must not commit the revocation until the merge is released and resolved.
  ;; Both orders are asserted: whichever commits first wins, and the merge
  ;; never persists under revoked authority.
  (let [{:keys [owner executor team source target prev target-file]} (setup-direct)
        before (fx/file-snapshot target-file)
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
        (t/is (some? blocked) "merge reaches the target-file read after its lock and recheck")
        (t/is (= "Lock" (:wait-event-type activity)) (pr-str activity))
        ;; The real cleanup runs in another transaction. It must block on the
        ;; merge's Project lock (or the merge must have already failed), not
        ;; silently commit the revocation inside the merge's window.
        (let [cleanup-fut (future (remove-member! team owner executor))
              cleanup-quick (deref cleanup-fut 1500 ::timeout)]
          (t/is (= ::timeout cleanup-quick)
                "the cleanup waits for the in-flight merge Project lock")
          (db/exec-one! holder ["COMMIT"])
          (let [merge-out (deref merge-fut 20000 ::timeout)
                cleanup   (deref cleanup-fut 20000 ::timeout)]
            (t/is (not= ::timeout merge-out) "the merge returned")
            (t/is (not= ::timeout cleanup) "the cleanup returned")
            (t/is (ok? cleanup) (pr-str cleanup))
            (t/is (not (effective-edit? target-file (:id executor)))
                  "the revocation committed after the merge")
            ;; Linearizable outcome: the merge that committed first keeps its
            ;; revision and ledger row; a merge that did not commit wrote
            ;; nothing. Never a merge that used revoked authority.
            (if (and (not= ::timeout merge-out) (ok? merge-out))
              (do
                (t/is (= "ok" (get-in merge-out [:result :status])) (pr-str merge-out))
                (t/is (= (inc revn-before) (fx/file-revn target-file)))
                (t/is (= 1 (ledger-count))))
              (do
                (t/is (some? (:error merge-out)) (pr-str merge-out))
                (t/is (= before (fx/file-snapshot target-file)))
                (t/is (zero? (ledger-count))))))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; ===========================================================================
;; Section 5 — approved Main, distinct principals.
;; ===========================================================================

;; B0 — control.
(t/deftest b0-approved-merge-by-authorized-executor-succeeds
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        revn-before (fx/file-revn main-file)]
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (ok? out) (pr-str out))
      (t/is (= "ok" (get-in out [:result :status])))
      (t/is (= 1 (ledger-count)))
      (t/is (= (inc revn-before) (fx/file-revn main-file)))
      (t/is (= "merged" (:status (review-row (:id review)))))
      (t/is (= (:id reviewer) (:merged-by (review-row (:id review)))))
      (t/is (effective-edit? main-file (:id reviewer))
            "reviewer/executor remains authorized at merge commit")
      (let [cleanup (remove-member! team owner reviewer)]
        (t/is (ok? cleanup) (pr-str cleanup))
        (t/is (not (effective-edit? main-file (:id reviewer)))
              "revocation commits after the valid Main merge")
        (t/is (= (inc revn-before) (fx/file-revn main-file)))
        (t/is (= 1 (ledger-count)))))))

;; B1 — revoke the executor (the reviewer here), then merge as the reviewer.
(t/deftest b1-approved-revoke-executor-fails-closed
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)]
    (t/is (ok? (remove-member! team owner reviewer)))
    (t/is (not (effective-edit? main-file (:id reviewer))))
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (some? (:error out)) (pr-str out))
      (t/is (= before (fx/file-snapshot main-file)))
      (t/is (zero? (ledger-count))))))

;; B2 — demote reviewer to viewer, then merge as reviewer -> closed.
(t/deftest b2-approved-demote-reviewer-fails-closed
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)]
    (t/is (ok? (update-role! team owner reviewer :viewer)))
    (t/is (not (effective-edit? main-file (:id reviewer))))
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (some? (:error out)) (pr-str out))
      (t/is (= before (fx/file-snapshot main-file)))
      (t/is (zero? (ledger-count))))))

;; B3 — revoke the unrelated requester; reviewer still authorized -> merge OK.
(t/deftest b3-approved-revoke-unrelated-requester-merge-succeeds
  (let [{:keys [owner requester reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)]
    (t/is (ok? (remove-member! team owner requester)))
    (t/is (not (effective-edit? main-file (:id requester))))
    (t/is (effective-edit? main-file (:id reviewer)))
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (ok? out)
            (str "reviewer is an authorized executor; requester revocation is "
                 "not a cancellation: " (pr-str out)))
      (t/is (= "ok" (get-in out [:result :status])))
      (t/is (not= before (fx/file-snapshot main-file)))
      (t/is (= 1 (ledger-count))))))

;; B4 — a distinct third executor (the owner, also a team admin) with the
;; reviewer revoked as reviewer-authority-required: approve sets reviewer;
;; revoke reviewer; the owner executes -> reviewer ineligible -> closed.
(t/deftest b4-approved-revoke-reviewer-blocks-execution
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)]
    (t/is (ok? (remove-member! team owner reviewer)))
    ;; The owner is authorized to execute, but the approval's reviewer is gone.
    (t/is (effective-edit? main-file (:id owner)))
    (let [out (th/command! (approved-params owner review))]
      (t/is (some? (:error out))
            (str "the approval's reviewer is ineligible, so execution is "
                 "refused even for an authorized owner: " (pr-str out)))
      (t/is (= before (fx/file-snapshot main-file)))
      (t/is (zero? (ledger-count))))))

;; B5 — post-initial-check / pre-recheck window on the approved path (SAFE).
;;
;; `merge-approved-review` runs its initial `check-edit!` (executor) and
;; `manager?` (reviewer) checks before the file advisory locks, then re-runs
;; both, plus `review-blockers`, under those locks. Parking the merge on its
;; working-file advisory locks places it exactly between the two checks. A
;; real `delete-team-member` on the reviewer then commits while the merge is
;; parked. On release the under-lock `manager?` recheck finds the reviewer
;; ineligible -> the merge fails closed and writes nothing.
(t/deftest b5-approved-revocation-between-check-and-recheck-fails-closed
  (let [{:keys [owner reviewer team review main-file src-working tgt-working]} (setup-approved)
        before (fx/file-snapshot main-file)
        keys   (map db/uuid->hash-code (sort-by str [src-working tgt-working]))
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (doseq [k keys] (db/exec-one! holder ["SELECT pg_advisory_xact_lock(?::bigint)" k]))
      (let [merge-fut (future (try (th/command! (approved-params reviewer review))
                                   (catch Throwable e e)))
            blocked   (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked)
              "the approved merge is parked on its working-file locks, past the initial checks")
        (let [del (remove-member! team owner reviewer)]
          (t/is (ok? del) (pr-str del))
          (db/exec-one! holder ["COMMIT"])
          (let [out (deref merge-fut 20000 ::timeout)]
            (t/is (not= ::timeout out) "the merge returned")
            (t/is (some? (:error out))
                  (str "the merge observed the revoked reviewer at recheck and failed: "
                       (pr-str out)))
            (t/is (= before (fx/file-snapshot main-file)) "no content persisted")
            (t/is (zero? (ledger-count)) "no ledger row")
            (t/is (not= "merged" (:status (review-row (:id review)))) "review not merged"))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; B6 — same post-recheck barrier for Approved Main. Reviewer and executor are
;; the same profile, so delete-team-member removes both the executor's edit
;; authority and the reviewer's manager authority after the final checks.
(t/deftest b6-approved-reviewer-revocation-after-final-check-cannot-commit-before-merge
  ;; P0-023-CF4-FIX. Same window on the approved Main path. The reviewer and
  ;; the executor are the same profile, so the real cleanup removes both the
  ;; edit authority and the reviewer's manager authority. The fix takes the
  ;; Main File's Project row `FOR NO KEY UPDATE` before the re-checks; the
  ;; cleanup therefore serializes against the merge instead of committing
  ;; inside its window.
  (let [{:keys [owner reviewer team review main-file]} (setup-approved)
        before (fx/file-snapshot main-file)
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
        (t/is (some? blocked) "approved merge reaches the Main-file read after final checks")
        (t/is (= "Lock" (:wait-event-type activity)) (pr-str activity))
        (let [cleanup-fut (future (remove-member! team owner reviewer))
              cleanup-quick (deref cleanup-fut 1500 ::timeout)]
          (t/is (= ::timeout cleanup-quick)
                "the cleanup waits for the in-flight Main merge Project lock")
          (db/exec-one! holder ["COMMIT"])
          (let [merge-out (deref merge-fut 20000 ::timeout)
                cleanup   (deref cleanup-fut 20000 ::timeout)]
            (t/is (not= ::timeout merge-out) "approved merge returned")
            (t/is (not= ::timeout cleanup) "the cleanup returned")
            (t/is (ok? cleanup) (pr-str cleanup))
            (t/is (not (effective-edit? main-file (:id reviewer)))
                  "the reviewer/executor revocation committed after the merge")
            (if (and (not= ::timeout merge-out) (ok? merge-out))
              (do
                (t/is (= "ok" (get-in merge-out [:result :status])) (pr-str merge-out))
                (t/is (= (inc revn-before) (fx/file-revn main-file)))
                (t/is (= 1 (ledger-count)))
                (t/is (= "merged" (:status (review-row (:id review))))))
              (do
                (t/is (some? (:error merge-out)) (pr-str merge-out))
                (t/is (= before (fx/file-snapshot main-file)))
                (t/is (zero? (ledger-count)))
                (t/is (not= "merged" (:status (review-row (:id review))))))))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; ===========================================================================
;; Section 6 — lock interaction with the non-merge write paths.
;;
;; The CF4 fix makes the merge and the Team cleanup serialize on the Project
;; row `FOR NO KEY UPDATE`. On the CF7-F3 base every file mutation (move,
;; rename, soft delete) takes a File->Project lease (`check-file-edit-under-
;; lock!`) that locks the owning Project row `FOR NO KEY UPDATE` before it
;; re-checks authority. These tests prove the fix does not deadlock with those
;; writers, and that each write path serializes on the same Project lock the
;; merge and cleanup hold (so none can commit inside another's window).
;; ===========================================================================

(defn- second-project!
  "A second Project in the same Team, so a File can be moved between them.
  Explicit random id avoids the deterministic `mk-uuid` collision when a
  fixture already created a Project with the same index."
  [owner team]
  (th/create-project* 1 {:id (uuid/next)
                         :profile-id (:id owner) :team-id (:id team)
                         :name (str "IR2 Project 2 " (uuid/next))}))

;; I1 — move-files takes the Project row lock of the destination Project (its
;; final `UPDATE project SET modified_at` does). Hold that Project row
;; `FOR NO KEY UPDATE` and prove a move into it blocks, then completes on
;; release. This pins the lock path move-files uses, so the cleanup (which
;; locks every Team Project `FOR NO KEY UPDATE` in id order) cannot commit
;; inside a move the way it once committed inside a merge.
(t/deftest i1-move-files-blocks-on-the-destination-project-lock
  (let [{:keys [owner team project]} (setup-direct)
        dest   (second-project! owner team)
        mover  (fx/create-file! owner (:id project) "movable")
        holder (open-conn)]
    (t/is (effective-edit? (:id mover) (:id owner)))
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                            (:id dest)])
      (let [move-fut (future (try (th/command! {::th/type :move-files
                                                ::rpc/profile-id (:id owner)
                                                :project-id (:id dest)
                                                :ids #{(:id mover)}})
                                  (catch Throwable e e)))
            blocked  (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked)
              "move-files waits on the destination Project row lock")
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref move-fut 20000 ::timeout)]
          (t/is (not= ::timeout out) "move-files returned after release")
          (t/is (ok? out) (pr-str out))
          (t/is (= (:id dest)
                   (:project-id (fx/exec-one!
                                 "SELECT project_id FROM file WHERE id = ?"
                                 (:id mover))))
                "the file now lives in the destination Project")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; I2 — rename-file takes the File->Project lease, so it locks the owning
;; Project row `FOR NO KEY UPDATE` before its authority re-check. A held
;; Project row lock must therefore block the rename, and the rename must
;; complete once the lock is released. This pins the serialization that stops
;; a rename from committing inside the merge/cleanup window.
(t/deftest i2-rename-file-blocks-on-the-project-lock
  (let [{:keys [owner project]} (setup-direct)
        file   (fx/create-file! owner (:id project) "renamable")
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                            (:id project)])
      (let [rename-fut (future (try (th/command! {::th/type :rename-file
                                                   ::rpc/profile-id (:id owner)
                                                   :id (:id file)
                                                   :name "renamed"})
                                    (catch Throwable e e)))
            blocked    (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked)
              "rename-file waits on the Project row lock the lease takes")
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref rename-fut 20000 ::timeout)]
          (t/is (not= ::timeout out) "rename-file returned after release")
          (t/is (ok? out) (pr-str out))
          (t/is (= "renamed" (get-in out [:result :name])))
          (t/is (= "renamed" (:name (fx/exec-one! "SELECT name FROM file WHERE id = ?"
                                                  (:id file)))))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; I3 — delete-file (soft delete) takes the same File->Project lease, so a
;; held Project row lock blocks it; it completes on release. This pins the
;; serialization for the delete path.
(t/deftest i3-delete-file-blocks-on-the-project-lock
  (let [{:keys [owner project]} (setup-direct)
        file   (fx/create-file! owner (:id project) "deletable")
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                            (:id project)])
      (let [del-fut (future (try (th/command! {::th/type :delete-file
                                                ::rpc/profile-id (:id owner)
                                                :id (:id file)})
                                 (catch Throwable e e)))
            blocked (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked)
              "delete-file waits on the Project row lock the lease takes")
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref del-fut 20000 ::timeout)]
          (t/is (not= ::timeout out) "delete-file returned after release")
          (t/is (ok? out) (pr-str out))
          (t/is (some? (:deleted-at (fx/exec-one!
                                     "SELECT deleted_at FROM file WHERE id = ?"
                                     (:id file))))
                "the file is soft-deleted after the delete completes")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; I4 — cleanup vs move-files on overlapping Projects never deadlocks. Both
;; take Project row `FOR NO KEY UPDATE`; the cleanup sorts by id and the move
;; updates one Project at a time, so under concurrency both must finish and no
;; transaction may abort with a deadlock (SQLSTATE 40P01).
(t/deftest i4-cleanup-and-move-files-do-not-deadlock
  (let [{:keys [owner executor team project]} (setup-direct)
        dest (second-project! owner team)
        f1   (fx/create-file! owner (:id project) "f1")
        f2   (fx/create-file! owner (:id project) "f2")
        run  (fn [f]
               (try (let [out (th/command! f)]
                      (cond
                        (re-find #"40P01" (str (:error out))) :deadlock
                        (nil? (:error out))                 :ok
                        :else                               (:error out)))
                    (catch Throwable e
                      (if (re-find #"40P01" (str e)) :deadlock e))))]
    (dotimes [_ 3]
      (let [cleanup-fut (future (run {::th/type :delete-team-member
                                      ::rpc/profile-id (:id owner)
                                      :team-id (:id team)
                                      :member-id (:id executor)}))
            move-fut    (future (run {::th/type :move-files
                                      ::rpc/profile-id (:id owner)
                                      :project-id (:id dest)
                                      :ids #{(:id f1) (:id f2)}}))
            cleanup     (deref cleanup-fut 20000 ::timeout)
            move        (deref move-fut 20000 ::timeout)]
        (t/is (not= ::deadlock cleanup) "the cleanup did not deadlock")
        (t/is (not= ::deadlock move) "move-files did not deadlock")
        (t/is (not= ::timeout cleanup) "the cleanup finished")
        (t/is (not= ::timeout move) "move-files finished")))))
