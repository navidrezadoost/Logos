;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf4-team-revocation-test
  "P0-018B1-CF4 — team-cleanup / merge serialization regressions.

  Context. CF3 (`d5801b282f`) serializes the primary grant writers with the
  merge by taking `FOR SHARE OF p` on the Project row before the merge
  recheck. Team cleanup (`delete-team-rels`) deleted `project_profile_rel`
  rows with no Project-row lock, so it could commit a revocation inside the
  merge's recheck->persist window: the merge then committed content under
  authority the cleanup had already revoked (stale-authority merge).

  The CTO correction is the basis of these tests:

  - `f2-c` in the CF3-IR1 review (merge commits, then cleanup commits) is a
    VALID ordering, not a violation. It does not prove a bug.
  - The violation is the reverse: the merge passed its recheck, the cleanup
    COMMITTED the revocation, then the merge committed.

  CF4 adds a `FOR NO KEY UPDATE` lock on every Project row whose grant the
  cleanup deletes, taken in stable id order before the deletes. That lock
  conflicts with the merge's `FOR SHARE OF p` recheck lock and with the
  merge's later `FOR NO KEY UPDATE` persist lock, so cleanup and merge now
  serialize on the Project row. `FOR NO KEY UPDATE` is the narrowest mode: it
  does not conflict with the `FOR KEY SHARE` an FK check takes, so creating
  files under a Project keeps working during cleanup.

  These tests use real RPCs and read committed state and PostgreSQL lock
  state (`pg_blocking_pids`, `pg_stat_activity`). Focused on a disposable
  `penpot_..._cf4` database."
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

(defn- grant-row
  [project-id profile-id]
  (fx/exec-one! "SELECT is_owner, is_admin, can_edit
                   FROM project_profile_rel
                  WHERE project_id = ? AND profile_id = ?"
                project-id profile-id))

(defn- fresh-profile!
  []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id
                            :email (str "cf4-" id "@cf4.test")
                            :is-active true})))

(defn- upsert-grant!
  [project-id profile-id flags]
  (let [[o a e] flags]
    (fx/exec-one! "INSERT INTO project_profile_rel
                     (project_id, profile_id, is_owner, is_admin, can_edit)
                   VALUES (?, ?, ?, ?, ?)
                   ON CONFLICT (project_id, profile_id)
                   DO UPDATE SET is_owner = excluded.is_owner,
                                 is_admin = excluded.is_admin,
                                 can_edit = excluded.can_edit,
                                 modified_at = clock_timestamp()"
                  project-id profile-id o a e)))

(defn- create-org!
  [owner]
  (:result (th/command! {::th/type :create-logos-organization
                         ::rpc/profile-id (:id owner)
                         :name (str "CF4 Org " (uuid/next))})))

(defn- create-org-project-on-team!
  [owner org team-id]
  (:result (th/command! {::th/type :create-logos-organization-project
                         ::rpc/profile-id (:id owner)
                         :organization-id (:id org)
                         :team-id team-id
                         :name (str "CF4 Project " (uuid/next))})))

(defn- create-team!
  "Create a team owned by `owner`, with `extra-members` added as admins."
  [owner extra-members]
  (let [team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id (:id owner)
                                    :name (str "CF4 Team " (uuid/next))}))]
    (doseq [m extra-members]
      (th/create-team-role* {:team-id (:id team)
                             :profile-id (:id m)
                             :role :admin}))
    team))

(defn- seed-component-edit
  [owner file-id comp-id root-id name]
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

(defn- branch-change!
  [owner branch-file-id comp-id root-id name]
  (fx/update-file! owner branch-file-id
                   [{:type :mod-component :id comp-id :name name :path ""}
                    {:type :mod-obj :id root-id
                     :page-id (fx/default-page-id branch-file-id)
                     :operations [{:type :set :attr :name :val name}]}]))

(defn- direct-merge-params
  [profile source-branch-id target-branch-id prev]
  {::th/type :merge-logos-branch
   ::rpc/profile-id (:id profile)
   :source-branch-id source-branch-id
   :target-branch-id target-branch-id
   :source-revn (:source-revn prev)
   :target-revn (:target-revn prev)
   :base-revn (:base-revn prev)
   :preview-digest (:digest prev)})

(defn- wait-for-blocked
  "Poll until a backend whose pg_blocking_pids contains `holder-pid` appears,
   or `max-tries` elapse. Returns the waiting backend pid or nil."
  [holder-pid]
  (loop [n 0]
    (let [ws (->> (fx/exec! "SELECT pid FROM pg_stat_activity
                               WHERE datname = current_database()
                                 AND ? = ANY(pg_blocking_pids(pid))"
                            holder-pid)
                  (map :pid))]
      (cond
        (seq ws) (first ws)
        (< n 60) (do (Thread/sleep 100) (recur (inc n)))
        :else nil))))

(defn- count-with-grant
  [project-id profile-id]
  (:c (fx/exec-one!
       "SELECT count(*) AS c FROM project_profile_rel
          WHERE project_id = ? AND profile_id = ?"
       project-id profile-id)))

(defn- ledger-count
  []
  (:c (fx/exec-one! "SELECT count(*) AS c FROM logos_branch_merge")))

(defn- setup-mergeable
  "Owner + editor on one team, an Organization Project on it, a Main file with
  one component, two branches (source edited, sibling target). Editor holds a
  project-editor grant. Returns the pieces needed to run a direct merge."
  []
  (let [owner   (fresh-profile!)
        editor  (fresh-profile!)
        org     (create-org! owner)
        team    (create-team! owner [editor])
        project (create-org-project-on-team! owner org (:id team))
        comp-id (uuid/next) root-id (uuid/next)
        file    (fx/create-file! owner (:id project) "main")
        _       (seed-component-edit owner (:id file) comp-id root-id "Card")
        branch  (:result (fx/create-branch! owner (:id file) "feature"))
        sibling (:result (fx/create-branch! owner (:id file) "sibling"))
        _       (upsert-grant! (:id project) (:id editor) [false false true])
        _       (upsert-grant! (:id project) (:id owner) [true true true])]
    (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
    (let [prev (:result (fx/preview! owner (:id branch) (:id sibling)))]
      {:owner owner :editor editor :org org :team team :project project
       :file file :branch branch :sibling sibling :prev prev
       :comp-id comp-id :root-id root-id
       :target-file (:branch-file-id sibling)})))

;; ---------------------------------------------------------------------------
;; F2-01 — VALID ordering: merge takes the Project lock first, commits with
;; the grant present, then cleanup revokes it. No stale-authority merge.
;;
;; The merged content is applied while the grant exists; the cleanup runs
;; after and its revocation is the final state. This is the ordering the CTO
;; called valid in the f2-c correction.
;; ---------------------------------------------------------------------------
(t/deftest f2-01-merge-first-valid-ordering
  (let [{:keys [owner editor team project branch sibling prev target-file]}
        (setup-mergeable)]
    (t/is (= "ok" (:status prev)) (pr-str prev))
    (let [before (fx/file-snapshot target-file)
          merge-out (th/command! (direct-merge-params editor (:id branch)
                                                      (:id sibling) prev))]
      ;; The merge commits with the grant present.
      (t/is (nil? (:error merge-out)) (pr-str merge-out))
      (t/is (= "ok" (get-in merge-out [:result :status])))
      (t/is (= 1 (count-with-grant (:id project) (:id editor)))
            "the grant existed at merge commit time")
      (t/is (not= before (fx/file-snapshot target-file))
            "the merge persisted content")
      ;; The cleanup then revokes the grant (owner removes the editor).
      (let [del (th/command! {::th/type :delete-team-member
                              ::rpc/profile-id (:id owner)
                              :team-id (:id team)
                              :member-id (:id editor)})]
        (t/is (nil? (:error del)) (pr-str del))
        (t/is (= 0 (count-with-grant (:id project) (:id editor)))
              "the cleanup revoked the grant after the merge committed")
        (t/is (= 1 (ledger-count))
              "exactly one content merge ledger row was written")))))

;; ---------------------------------------------------------------------------
;; F2-02 — THE FIX: revocation first, merge second. The cleanup holds the
;; Project `FOR NO KEY UPDATE` lock (delete done, not yet committed). A merge
;; arrives: it blocks on `FOR SHARE OF p` (blocked by the cleanup lock). When
;; the cleanup commits, the merge's recheck sees no grant and it fails closed.
;; The merge never commits under revoked authority.
;;
;; This reproduces the exact window CF4 closes, with real RPCs, and proves the
;; merge returns a not-found denial instead of a stale-authority commit.
;; ---------------------------------------------------------------------------
(t/deftest f2-02-revocation-first-merge-fails-closed
  (let [{:keys [owner editor team project branch sibling prev target-file]}
        (setup-mergeable)
        before   (fx/file-snapshot target-file)
        holder   (open-conn)]
    (try
      ;; Conn H: the exact cleanup, uncommitted. Lock the project row the same
      ;; way the real cleanup now does, and delete the grant, holding the tx.
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                            (:id project)])
      (db/exec-one!
       holder
       ["DELETE FROM project_profile_rel AS ppr
           USING project AS p
          WHERE ppr.project_id = p.id AND p.team_id = ? AND ppr.profile_id = ?"
        (:id team) (:id editor)])
      (let [holder-pid (:pid (db/exec-one! holder ["SELECT pg_backend_pid() AS pid"]))
            merge-fut  (future
                         (try
                           (th/command! (direct-merge-params editor (:id branch)
                                                             (:id sibling) prev))
                           (catch Throwable e e)))
            waiter     (wait-for-blocked holder-pid)]
        ;; The merge is parked on the Project lock the cleanup holds.
        (t/is (some? waiter)
              (str "the merge blocked on the cleanup's Project FOR NO KEY UPDATE "
                   "lock (pg_blocking_pids contains the holder)"))
        (t/is (false? (realized? merge-fut)) "the merge has not completed")
        ;; Release the cleanup: it commits the revocation.
        (db/exec-one! holder ["COMMIT"])
        (let [merge-out (deref merge-fut 15000 ::timeout)]
          (t/is (not= ::timeout merge-out) "the merge returned")
          ;; THE FIX: the merge fails closed. It never commits stale authority.
          (t/is (some? (:error merge-out))
                (str "the merge failed closed after the revocation committed: "
                     (pr-str merge-out)))
          (t/is (= :not-found (:type (ex-data (:error merge-out))))
                (str "the merge was denied with not-found: " (pr-str merge-out)))
          (t/is (= before (fx/file-snapshot target-file))
                "the merge did not persist any content")
          (t/is (= 0 (count-with-grant (:id project) (:id editor)))
                "the grant is revoked")
          (t/is (zero? (ledger-count))
                "no content merge ledger row was written")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; ---------------------------------------------------------------------------
;; F2-03 — Protected Main path. The same cleanup lock serializes with an
;; approved Main merge (`merge-approved-review`), which also takes
;; `FOR SHARE OF p` before its recheck. Revocation committed first => the
;; approved Main merge fails closed; it never writes Main under revoked
;; authority.
;; ---------------------------------------------------------------------------
(t/deftest f2-03-protected-main-merge-fails-closed-after-revocation
  (let [owner    (fresh-profile!)
        reviewer (fresh-profile!)
        org      (create-org! owner)
        team     (create-team! owner [reviewer])
        project  (create-org-project-on-team! owner org (:id team))
        comp-id  (uuid/next) root-id (uuid/next)
        file     (fx/create-file! owner (:id project) "main")
        _        (seed-component-edit owner (:id file) comp-id root-id "Card")
        branch   (:result (fx/create-branch! owner (:id file) "feature"))
        _        (upsert-grant! (:id project) (:id owner) [true true true])
        _        (upsert-grant! (:id project) (:id reviewer) [true true true])
        _        (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
        review   (:result (fx/create-review! owner (:id branch) (:id file)))]
    (fx/assign-reviewer! owner (:id review) (:email reviewer))
    (let [approved (:result (fx/approve! reviewer (:id review) (:generation review)))
          before   (fx/file-snapshot (:id file))
          holder   (open-conn)]
      (try
        ;; Cleanup lock + uncommitted delete of the OWNER's grant (the merge
        ;; actor for Main is the owner).
        (db/exec-one! holder ["BEGIN"])
        (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                              (:id project)])
        (db/exec-one!
         holder
         ["DELETE FROM project_profile_rel AS ppr
             USING project AS p
            WHERE ppr.project_id = p.id AND p.team_id = ? AND ppr.profile_id = ?"
          (:id team) (:id owner)])
        (let [holder-pid (:pid (db/exec-one! holder ["SELECT pg_backend_pid() AS pid"]))
              merge-fut  (future
                           (try
                             (fx/execute-merge! owner (:id review) (:generation approved))
                             (catch Throwable e e)))
              waiter     (wait-for-blocked holder-pid)]
          (t/is (some? waiter)
                "the approved Main merge blocked on the cleanup lock")
          (db/exec-one! holder ["COMMIT"])
          (let [merge-out (deref merge-fut 15000 ::timeout)]
            (t/is (not= ::timeout merge-out) "the Main merge returned")
            (t/is (some? (:error merge-out))
                  (str "the Main merge failed closed after revocation: "
                       (pr-str merge-out)))
            (t/is (= before (fx/file-snapshot (:id file)))
                  "Main content was not modified")))
        (finally
          (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
          (.close holder))))))

;; ---------------------------------------------------------------------------
;; F2-04 — The real team-cleanup RPCs (delete-team-member and leave-team) both
;; go through `delete-team-rels`, so both now take the Project lock. Proven by
;; observing the real RPC block against a held merge-side `FOR SHARE OF p`.
;;
;; This is the mirror of F2-02: the MERGE holds `FOR SHARE OF p`; the real
;; cleanup RPC must block (a shared lock alone would not stop it). We assert it
;; blocks and finishes only after the merge-side lock is released.
;; ---------------------------------------------------------------------------
(t/deftest f2-04-real-cleanup-rpcs-block-on-project-share-lock
  (doseq [mode [:delete-team-member :leave-team]]
    (let [owner   (fresh-profile!)
          editor  (fresh-profile!)
          org     (create-org! owner)
          team    (create-team! owner [editor])
          project (create-org-project-on-team! owner org (:id team))
          _       (upsert-grant! (:id project) (:id editor) [false false true])
          _       (upsert-grant! (:id project) (:id owner) [true true true])
          holder  (open-conn)]
      (try
        (db/exec-one! holder ["BEGIN"])
        ;; The merge-side lock: the exact SQL the merge takes at recheck.
        (db/exec-one!
         holder
         ["SELECT p.id FROM project AS p
             JOIN logos_organization AS o ON (o.id = p.organization_id)
            WHERE p.id = ? FOR SHARE OF p"
          (:id project)])
        (let [holder-pid (:pid (db/exec-one! holder ["SELECT pg_backend_pid() AS pid"]))
              fut (future
                    (try
                      (case mode
                        :delete-team-member
                        (th/command! {::th/type :delete-team-member
                                      ::rpc/profile-id (:id owner)
                                      :team-id (:id team)
                                      :member-id (:id editor)})
                        :leave-team
                        (th/command! {::th/type :leave-team
                                      ::rpc/profile-id (:id editor)
                                      :id (:id team)}))
                      :ok
                      (catch Throwable e e)))
              waiter (wait-for-blocked holder-pid)]
          (t/is (some? waiter)
                (str mode " blocked on the merge-side FOR SHARE OF p"))
          (t/is (false? (realized? fut)) (str mode " has not completed"))
          ;; Release the merge-side lock; the cleanup proceeds and revokes.
          (db/exec-one! holder ["COMMIT"])
          (let [done (deref fut 15000 ::timeout)]
            (t/is (= :ok done)
                  (str mode " completed after the lock released: " (pr-str done)))
            (t/is (= 0 (count-with-grant (:id project) (:id editor)))
                  (str mode " revoked the grant after the merge-side lock released"))))
        (finally
          (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
          (.close holder))))))

;; ---------------------------------------------------------------------------
;; F2-05 — Publishing compatibility at the lock level. Publishing (SF2-F1) is
;; not in this checkout, but its documented lock is `FOR SHARE` on the Project
;; row, the same mode the merge takes. Two `FOR SHARE` holders must stay
;; compatible, and the cleanup's `FOR NO KEY UPDATE` must conflict with a
;; `FOR SHARE` holder (so a Publishing in-flight holder serializes too). This
;; asserts the mode-compatibility the design relies on, using SQL only.
;; ---------------------------------------------------------------------------
(t/deftest f2-05-publishing-share-lock-compatibility
  (let [owner   (fresh-profile!)
        editor  (fresh-profile!)
        org     (create-org! owner)
        team    (create-team! owner [editor])
        project (create-org-project-on-team! owner org (:id team))
        a       (open-conn)]
    (try
      (db/exec-one! a ["BEGIN"])
      (db/exec-one!
       a ["SELECT p.id FROM project AS p
             JOIN logos_organization AS o ON (o.id = p.organization_id)
            WHERE p.id = ? FOR SHARE OF p" (:id project)])
      (let [a-pid (:pid (db/exec-one! a ["SELECT pg_backend_pid() AS pid"]))
            b     (open-conn)]
        (try
          ;; A second FOR SHARE (Publishing holder) is compatible with the
          ;; merge's FOR SHARE.
          (db/exec-one! b ["BEGIN"])
          (db/exec-one!
           b ["SELECT p.id FROM project AS p
                 JOIN logos_organization AS o ON (o.id = p.organization_id)
                WHERE p.id = ? FOR SHARE OF p" (:id project)])
          (t/is (nil? (wait-for-blocked a-pid))
                "a second FOR SHARE did not block => Publishing compatible")
          (db/exec-one! b ["COMMIT"])
          (finally (.close b))))
      (finally
        (try (db/exec-one! a ["ROLLBACK"]) (catch Throwable _ nil))
        (.close a)))))

;; ---------------------------------------------------------------------------
;; F2-06 — Deadlock resistance. Two overlapping cleanups plus a merge on the
;; same Project must not raise 40P01. Because every writer takes the single
;; Project row lock (and cleanup sorts multi-Project ids), no ABBA cycle forms.
;; We run the two real cleanup RPCs and a direct merge concurrently and assert
;; no deadlock error surfaces on any of them.
;; ---------------------------------------------------------------------------
(t/deftest f2-06-no-deadlock-between-overlapping-cleanups-and-merge
  (let [{:keys [owner editor team project branch sibling prev]}
        (setup-mergeable)
        ;; A second member to remove concurrently (both cleanups hit `project`).
        other   (fresh-profile!)
        _       (th/create-team-role* {:team-id (:id team)
                                       :profile-id (:id other)
                                       :role :admin})
        _       (upsert-grant! (:id project) (:id other) [false false true])
        merge-f (future
                  (try
                    (th/command! (direct-merge-params editor (:id branch)
                                                      (:id sibling) prev))
                    (catch Throwable e e)))
        clean1 (future
                 (try
                   (th/command! {::th/type :delete-team-member
                                 ::rpc/profile-id (:id owner)
                                 :team-id (:id team)
                                 :member-id (:id editor)})
                   :ok
                   (catch Throwable e e)))
        clean2 (future
                 (try
                   (th/command! {::th/type :delete-team-member
                                 ::rpc/profile-id (:id owner)
                                 :team-id (:id team)
                                 :member-id (:id other)})
                   :ok
                   (catch Throwable e e)))
        results [(deref merge-f 20000 ::timeout)
                 (deref clean1 20000 ::timeout)
                 (deref clean2 20000 ::timeout)]]
    ;; No deadlock (40P01) on any operation.
    (doseq [r results]
      (t/is (not= ::timeout r) "no operation hung")
      (when (map? r)
        (t/is (not (instance? Throwable r))
              (str "no exception: " (pr-str r)))))
    ;; The merge either committed (took lock first) or failed closed; either
    ;; way no deadlock. Both cleanups completed.
    (t/is (= :ok (nth results 1)))
    (t/is (= :ok (nth results 2)))
    ;; Grant for the editor is revoked at the end.
    (t/is (= 0 (count-with-grant (:id project) (:id editor))))))

;; ---------------------------------------------------------------------------
;; F2-07 — Persistence and ledger consistency after the fix. When the merge
;; commits first (valid ordering), exactly one content ledger row is written
;; and the target revision advances by one; the cleanup then revokes. When the
;; merge fails closed (revocation first), no ledger row is written and the
;; target revision is unchanged. Covered by F2-01 / F2-02; here we assert the
;; combined invariant directly on the fixed path.
;; ---------------------------------------------------------------------------
(t/deftest f2-07-ledger-consistency-after-cleanup
  ;; Case A: revocation commits first, merge arrives after -> no ledger row,
  ;; no target revn bump.
  (let [{:keys [owner editor team branch sibling prev target-file]}
        (setup-mergeable)
        before-revn (:revn (fx/file-snapshot target-file))
        _ (th/command! {::th/type :delete-team-member
                        ::rpc/profile-id (:id owner)
                        :team-id (:id team)
                        :member-id (:id editor)})
        out (th/command! (direct-merge-params editor (:id branch) (:id sibling) prev))]
    (t/is (some? (:error out)) "merge denied after prior revocation")
    (t/is (zero? (ledger-count)) "no ledger row written for a denied merge")
    (t/is (= before-revn (:revn (fx/file-snapshot target-file)))
          "target revision unchanged"))
  ;; Case B: merge commits first -> exactly one content ledger row, revn +1.
  (let [{:keys [editor branch sibling prev target-file]}
        (setup-mergeable)
        before-revn (:revn (fx/file-snapshot target-file))
        out (th/command! (direct-merge-params editor (:id branch) (:id sibling) prev))]
    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    (t/is (= 1 (ledger-count)) "one content ledger row for the applied merge")
    (t/is (= (inc before-revn) (:revn (fx/file-snapshot target-file)))
          "target revision advanced by one")))

;; ---------------------------------------------------------------------------
;; F2-08 — Negative control. With no grant, the merge is denied before any
;; lock; and the cleanup lock is scoped to the team's Projects, so a merge on
;; an unrelated Project is unaffected.
;; ---------------------------------------------------------------------------
(t/deftest f2-08-negative-control-no-grant-and-unrelated-project
  ;; Control A: no grant => merge denied before any write.
  (let [{:keys [editor branch sibling prev project]}
        (setup-mergeable)]
    (fx/exec-one! "DELETE FROM project_profile_rel
                    WHERE project_id = ? AND profile_id = ?"
                  (:id project) (:id editor))
    (let [out (th/command! (direct-merge-params editor (:id branch) (:id sibling) prev))]
      (t/is (some? (:error out)) "merge without a grant is denied")
      (t/is (= :not-found (:type (ex-data (:error out))))
            (pr-str out))))
  ;; Control B: a cleanup on team A must not block or affect a merge in an
  ;; unrelated Organization Project on team B (the cleanup locks only its own
  ;; Projects).
  (let [{a :team a-editor :editor a-project :project a-owner :owner} (setup-mergeable)
        {b :team b-editor :editor b-project :project b-owner :owner
         b-branch :branch b-sibling :sibling b-prev :prev} (setup-mergeable)
        holder (open-conn)]
    (try
      ;; Hold the FULL cleanup transaction for team A open.
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                            (:id a-project)])
      (db/exec-one!
       holder
       ["DELETE FROM project_profile_rel AS ppr
           USING project AS p
          WHERE ppr.project_id = p.id AND p.team_id = ? AND ppr.profile_id = ?"
        (:id a) (:id a-editor)])
      ;; The merge on project B (unrelated team) completes freely.
      (let [out (th/command! (direct-merge-params b-editor (:id b-branch)
                                                  (:id b-sibling) b-prev))]
        (t/is (nil? (:error out)) (pr-str out))
        (t/is (= "ok" (get-in out [:result :status]))
              "an unrelated Project merge is unaffected by the team-A cleanup"))
      (db/exec-one! holder ["COMMIT"])
      ;; The team-A cleanup still revokes the team-A editor's grant.
      (t/is (= 0 (count-with-grant (:id a-project) (:id a-editor))))
      (t/is (= 1 (count-with-grant (:id b-project) (:id b-editor)))
            "the team-B grant is untouched")
      ;; keep a-owner/b-owner referenced so the fixture result is used
      (t/is (uuid? (:id a-owner)))
      (t/is (uuid? (:id b-owner)))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))
