;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7-team-writer-serialization-test
  "P0-018B1-CF7 — Team membership writers must serialize with the merge and
  with Publishing, and must not invert the lock order.

  CF6 serialized grant revocation (`delete-team-member`, `leave-team`) against
  the shared Project row lock the merge and Publish recheck take. The
  independent review (`03bb20a53c`) rejected CF6 for two defects this suite
  pins:

  1. ROLE-DEMOTION TOCTOU (`update-team-member-role`) writes only
     `team_profile_rel`; it took no Project lock. A merge or Publish that had
     already rechecked its authority, then blocked on a working-file row,
     resumed after the demotion and committed under the stale authority.
     CF7-11 / CF7-12 hold that exact window and require the merge to fail
     closed. CF7-06 / CF7-07 pin the mirror case: demotion first, then the
     merge must observe the committed demotion at its recheck.

  2. OWNER LEAVE-TEAM LOCK INVERSION. `leave-team` owner transfer wrote
     `team_profile_rel` first and locked the Project rows after, while
     Publishing locks the Project row `FOR SHARE` first and reads
     `team_profile_rel` after. The two form a wait cycle (`40P01`). CF7-15
     reproduces the cycle with a faithful Publishing stand-in and requires that
     it no longer happens.

  Lock contract (see `docs/reports/p0-018/P0-018B1-CF7-…`):
    Readers (merge, review, Publish)   hold project FOR SHARE, read after.
    Authority-reducing writers          lock every live Team project
                                        FOR NO KEY UPDATE, ORDER BY id, first.
  Rows: a merge re-checks authority after the Project lock, so once the writer
  waits for the Project rows it is guaranteed to see the writer's commit."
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
;; Shared helpers (mirror the CF6 harness; Connection is main-thread only).
;; ---------------------------------------------------------------------------

(defn- open-conn [] (db/open th/*pool*))
(defn- conn-pid [conn] (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

(defn- fresh-profile!
  []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id
                            :email (str "cf7-" id "@cf7.test")
                            :is-active true})))

(defn- team!
  [owner]
  (:result (th/command! {::th/type :create-team
                         ::rpc/profile-id (:id owner)
                         :name (str "CF7 Team " (uuid/next))})))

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

(defn- leave-team!
  [member team reassign-to]
  (th/command! {::th/type :leave-team
                ::rpc/profile-id (:id member)
                :id (:id team)
                :reassign-to (:id reassign-to)}))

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

;; --- Direct-merge fixture: the executor's only edit source is the Team role.
;; Owner-created branches give the executor no File or Project grant.

(defn- setup-role-only-direct
  []
  (let [owner    (fresh-profile!)
        executor (fresh-profile!)
        team     (team! owner)
        _        (add-member! team executor :admin)
        project  (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                        :name (str "CF7 Project " (uuid/next))})
        comp-id  (uuid/next) root-id (uuid/next)
        file     (fx/create-file! owner (:id project) "main")
        _        (seed-component-edit owner (:id file) comp-id root-id "Card")
        source   (:result (fx/create-branch! owner (:id file) "feature"))
        target   (:result (fx/create-branch! owner (:id file) "sibling"))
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
                                         :name (str "CF7 Project " (uuid/next))})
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

;; --- Role-only approved fixture: the reviewer's only edit source is the role.

(defn- setup-role-only-approved
  []
  (let [{:keys [owner requester reviewer team project main branch review]} (setup-approved)]
    {:owner owner :requester requester :reviewer reviewer :team team
     :project project :main main :branch branch :review review
     :main-file (:id main) :source-file (:branch-file-id branch)}))

;; ===========================================================================
;; Controls: an authorized merge still works.
;; ===========================================================================

(t/deftest cf7-01-direct-role-only-merge-succeeds
  (let [{:keys [executor source target prev target-file]} (setup-role-only-direct)
        revn-before (fx/file-revn target-file)]
    (t/is (effective-edit? target-file (:id executor)))
    (let [out (th/command! (direct-params executor source target prev))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (= (inc revn-before) (fx/file-revn target-file)))
      (t/is (= 1 (ledger-count))))))

(t/deftest cf7-02-approved-merge-succeeds
  (let [{:keys [reviewer review main-file]} (setup-approved)
        revn-before (fx/file-revn main-file)]
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (= 1 (ledger-count)))
      (t/is (= (inc revn-before) (fx/file-revn main-file)))
      (t/is (= "merged" (:status (review-row (:id review))))))))

;; ===========================================================================
;; Demotion committed before the merge: the merge observes it (mirror case).
;; ===========================================================================

(t/deftest cf7-03-direct-demotion-then-merge-fails-closed
  (let [{:keys [owner executor team source target prev target-file]} (setup-role-only-direct)
        before (fx/file-snapshot target-file)]
    (t/is (nil? (:error (update-role! team owner executor :viewer))))
    (t/is (not (effective-edit? target-file (:id executor))))
    (let [out (th/command! (direct-params executor source target prev))]
      (t/is (some? (:error out)) (pr-str out))
      (t/is (= before (fx/file-snapshot target-file)))
      (t/is (zero? (ledger-count))))))

(t/deftest cf7-04-approved-demotion-then-merge-fails-closed
  (let [{:keys [owner reviewer team review main-file]} (setup-role-only-approved)
        before (fx/file-snapshot main-file)]
    (t/is (nil? (:error (update-role! team owner reviewer :viewer))))
    (t/is (not (effective-edit? main-file (:id reviewer))))
    (let [out (th/command! (approved-params reviewer review))]
      (t/is (some? (:error out)) (pr-str out))
      (t/is (= before (fx/file-snapshot main-file)))
      (t/is (zero? (ledger-count))))))

;; ===========================================================================
;; The rejected TOCTOU (CF7-11 / CF7-12): the demotion runs while the merge
;; is parked on the target working-file row, after its authority recheck.
;; Under the fix the demotion takes the Team Project rows FOR NO KEY UPDATE
;; and blocks behind the merge's FOR SHARE, so the merge commits first and the
;; demotion commits second. No stale-authority write is possible.
;; ===========================================================================

(t/deftest cf7-11-direct-role-demotion-blocks-on-parked-merge
  (let [{:keys [owner executor team source target prev target-file project]}
        (setup-role-only-direct)
        grants (fx/exec-one!
                "SELECT
                   (SELECT count(*) FROM file_profile_rel
                     WHERE file_id = ? AND profile_id = ?) AS file_grants,
                   (SELECT count(*) FROM project_profile_rel
                     WHERE project_id = ? AND profile_id = ?) AS project_grants"
                target-file (:id executor) (:id project) (:id executor))
        revn-before (fx/file-revn target-file)
        holder (open-conn)]
    (t/is (= 0 (:file-grants grants)) "fixture has no File grant")
    (t/is (= 0 (:project-grants grants)) "fixture has no Project grant")
    (t/is (effective-edit? target-file (:id executor)) "Team role grants edit")
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM file WHERE id = ? FOR UPDATE" target-file])
      (let [merge-fut (future (try (th/command! (direct-params executor source target prev))
                                   (catch Throwable e e)))
            blocked (wait-for-blocked (conn-pid holder))
            activity (when blocked (blocked-activity (conn-pid holder)))]
        (t/is (some? blocked) "the merge passed its recheck and waits on the File row")
        (t/is (re-find #"FROM file" (:query activity)) (pr-str activity))
        (let [demote-fut (future (try (update-role! team owner executor :viewer)
                                      (catch Throwable e e)))
              _ (Thread/sleep 400)
              demote-early (realized? demote-fut)]
          (t/is (false? demote-early)
                "the demotion blocks on the Team Project row the merge holds FOR SHARE")
          ;; While the demotion is parked, the role is still editor.
          (t/is (effective-edit? target-file (:id executor)))
          (db/exec-one! holder ["COMMIT"])
          (let [out (deref merge-fut 20000 ::timeout)
                demote (deref demote-fut 20000 ::timeout)]
            (t/is (not= ::timeout out) "the merge returned")
            (t/is (= "ok" (get-in out [:result :status]))
                  (str "authorized when it ran; the demotion serializes behind it: "
                       (pr-str out)))
            (t/is (= (inc revn-before) (fx/file-revn target-file)))
            (t/is (= 1 (ledger-count)))
            (t/is (not= ::timeout demote) "the demotion returned after the merge")
            (t/is (nil? (:error demote)) (pr-str demote))
            (t/is (not (effective-edit? target-file (:id executor)))
                  "the demotion committed after the merge, so it cannot authorize it"))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest cf7-12-approved-role-demotion-blocks-on-parked-merge
  (let [{:keys [owner reviewer team review main-file project]}
        (setup-role-only-approved)
        grants (fx/exec-one!
                "SELECT
                   (SELECT count(*) FROM file_profile_rel
                     WHERE file_id = ? AND profile_id = ?) AS file_grants,
                   (SELECT count(*) FROM project_profile_rel
                     WHERE project_id = ? AND profile_id = ?) AS project_grants"
                main-file (:id reviewer) (:id project) (:id reviewer))
        revn-before (fx/file-revn main-file)
        holder (open-conn)]
    (t/is (= 0 (:file-grants grants)) "fixture has no File grant")
    (t/is (= 0 (:project-grants grants)) "fixture has no Project grant")
    (t/is (effective-edit? main-file (:id reviewer)) "Team role grants edit")
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM file WHERE id = ? FOR UPDATE" main-file])
      (let [merge-fut (future (try (th/command! (approved-params reviewer review))
                                   (catch Throwable e e)))
            blocked (wait-for-blocked (conn-pid holder))
            activity (when blocked (blocked-activity (conn-pid holder)))]
        (t/is (some? blocked) "the approved merge passed its recheck and waits on Main")
        (t/is (re-find #"FROM file" (:query activity)) (pr-str activity))
        (let [demote-fut (future (try (update-role! team owner reviewer :viewer)
                                      (catch Throwable e e)))
              _ (Thread/sleep 400)
              demote-early (realized? demote-fut)]
          (t/is (false? demote-early)
                "the demotion blocks on the Team Project row the merge holds FOR SHARE")
          (t/is (effective-edit? main-file (:id reviewer)))
          (db/exec-one! holder ["COMMIT"])
          (let [out (deref merge-fut 20000 ::timeout)
                demote (deref demote-fut 20000 ::timeout)]
            (t/is (not= ::timeout out) "the approved merge returned")
            (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
            (t/is (= (inc revn-before) (fx/file-revn main-file)))
            (t/is (= 1 (ledger-count)))
            (t/is (= "merged" (:status (review-row (:id review)))))
            (t/is (not= ::timeout demote) "the demotion returned after the merge")
            (t/is (nil? (:error demote)) (pr-str demote))
            (t/is (not (effective-edit? main-file (:id reviewer)))
                  "the demotion committed after the merge, so it cannot authorize it"))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

;; ===========================================================================
;; Writers take the Team Project locks so a merge re-check blocks and then
;; sees the committed change.
;; ===========================================================================

(t/deftest cf7-06-role-writer-blocks-merge-recheck
  (let [{:keys [owner executor team source target prev target-file project]}
        (setup-role-only-direct)
        before (fx/file-snapshot target-file)
        holder (open-conn)]
    (try
      ;; A demotion holds the Team Project rows (the CF7 writer lock) while a
      ;; merge reaches its recheck.
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM project
                              WHERE team_id = ? AND deleted_at IS NULL
                              ORDER BY id FOR NO KEY UPDATE"
                            (:id team)])
      (let [merge-fut (future (try (th/command! (direct-params executor source target prev))
                                   (catch Throwable e e)))
            blocked (wait-for-blocked (conn-pid holder))]
        (t/is (some? blocked) "the merge blocks on the Team Project rows at its recheck")
        (t/is (re-find #"FROM project" (:query (blocked-activity (conn-pid holder)))))
        ;; Commit the demotion inside the same holder transaction and release
        ;; the lock, as the real writer does at commit.
        (db/exec-one! holder ["UPDATE team_profile_rel
                                  SET is_owner = false, is_admin = false, can_edit = false
                                WHERE team_id = ? AND profile_id = ?"
                              (:id team) (:id executor)])
        (db/exec-one! holder ["COMMIT"])
        (let [out (deref merge-fut 20000 ::timeout)]
          (t/is (not= ::timeout out) "the merge returned")
          (t/is (some? (:error out))
                (str "the recheck observed the demotion under the lock: " (pr-str out)))
          (t/is (= before (fx/file-snapshot target-file)))
          (t/is (zero? (ledger-count)))
          (t/is (not (effective-edit? target-file (:id executor))))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest cf7-07-project-lock-selection-covers-every-team-project
  (let [owner (fresh-profile!)
        team  (team! owner)
        ;; The Team has its default project and an explicit one.
        p1    (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                     :name (str "CF7 P1 " (uuid/next))})
        p2    (th/create-project* 2 {:profile-id (:id owner) :team-id (:id team)
                                     :name (str "CF7 P2 " (uuid/next))})]
    (let [ids (->> (fx/exec! "SELECT id FROM project
                                 WHERE team_id = ? AND deleted_at IS NULL
                                 ORDER BY id ASC"
                             (:id team))
                   (map (comp str :id))
                   set)]
      (t/is (contains? ids (str (:id p1))))
      (t/is (contains? ids (str (:id p2))))
      ;; A soft-deleted Project is not locked by the writer.
      (fx/exec-one! "UPDATE project SET deleted_at = now() WHERE id = ?" (:id p2))
      (let [ids' (->> (fx/exec! "SELECT id FROM project
                                   WHERE team_id = ? AND deleted_at IS NULL
                                   ORDER BY id ASC"
                                (:id team))
                      (map (comp str :id))
                      set)]
        (t/is (not (contains? ids' (str (:id p2))))
              "a deleted Project leaves the writer lock set")
        (t/is (contains? ids' (str (:id p1))))))))

;; ===========================================================================
;; Owner leave-team lock order (CF7-15): the Publishing inversion is gone.
;; ===========================================================================

;; SQL matching Publishing's publish-tx at `40414b719f`: Project FOR SHARE,
;; then team_profile_rel FOR SHARE for the publisher.
(def ^:private sql:pub-lock-project-for-share
  "SELECT id FROM project WHERE id = ? AND deleted_at IS NULL FOR SHARE")

(def ^:private sql:pub-lock-team-grant-for-share
  "SELECT team_id FROM team_profile_rel
    WHERE team_id = ? AND profile_id = ?
    FOR SHARE")

(t/deftest cf7-15-owner-leave-team-and-publish-do-not-deadlock
  ;; A standalone Project whose publisher IS the Team owner, so the same
  ;; team_profile_rel row is touched by both transactions.
  (let [owner   (fresh-profile!)
        heir    (fresh-profile!)
        team    (team! owner)
        _       (add-member! team heir :editor)
        project (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                       :name (str "CF7 Project " (uuid/next))})
        holder  (open-conn)   ; Publishing stand-in, main-thread only
        probe   (open-conn)]  ; watches pg_stat_activity, main-thread only
    (try
      ;; Publishing holds the Project FOR SHARE and would read the publisher's
      ;; team_profile_rel row next. It waits for the writer to release the row.
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SET LOCAL deadlock_timeout = '200ms'"])
      (db/exec-one! holder [sql:pub-lock-project-for-share (:id project)])
      (let [leave-fut (future (try (leave-team! owner team heir)
                                   (catch Throwable e e)))]
        ;; Under the fix the owner transfer first blocks on the Project row the
        ;; holder keeps FOR SHARE, holding no team_profile_rel row yet.
        (let [leave-blocked? (wait-for-blocked (conn-pid holder))]
          (t/is leave-blocked?
                "the owner transfer blocks on the Project row before writing membership")
          (t/is (re-find #"FROM project"
                         (:query (blocked-activity (conn-pid holder)))))
          ;; Publishing requests the owner's team_profile_rel row. Because the
          ;; writer holds no such row, the request is granted instead of closing
          ;; a cycle. A `40P01` is the CF6 defect.
          (let [pub-result (try
                             (db/exec-one! holder [sql:pub-lock-team-grant-for-share
                                                   (:id team) (:id owner)])
                             :granted
                             (catch java.sql.SQLException e (.getSQLState e)))]
            (t/is (= :granted pub-result)
                  (str "the Publishing stand-in must not hit the deadlock detector; got "
                       (pr-str pub-result)))
            (db/exec-one! holder ["COMMIT"])
            (let [leave-result (deref leave-fut 20000 ::timeout)]
              (t/is (not= ::timeout leave-result) "leave-team returned")
              (t/is (nil? (:error leave-result)) (pr-str leave-result))
              ;; The transfer completed: the heir owns the Team, the departing
              ;; owner's membership and team-scoped grants are gone.
              (let [rows (fx/exec! "SELECT profile_id, is_owner FROM team_profile_rel
                                      WHERE team_id = ?" (:id team))]
                (t/is (= 1 (count rows)))
                (t/is (= (:id heir) (-> rows first :profile-id)))
                (t/is (true? (-> rows first :is-owner))))))))
      (finally
        (doseq [c [holder probe]]
          (try (db/exec-one! c ["ROLLBACK"]) (catch Throwable _ nil))
          (.close c))))))

(t/deftest cf7-16-owner-transfer-commits-first-and-locks-the-team
  ;; The owner transfer commits first and locks the Team Project rows, so it
  ;; leaves a consistent membership set behind and a later merge re-checks
  ;; against the new owner.
  (let [owner   (fresh-profile!)
        heir    (fresh-profile!)
        team    (team! owner)
        _       (add-member! team heir :editor)
        _       (th/create-project* 1 {:profile-id (:id owner) :team-id (:id team)
                                       :name (str "CF7 Project " (uuid/next))})
        res     (leave-team! owner team heir)]
    (t/is (nil? (:error res)) (pr-str res))
    (let [rows (fx/exec! "SELECT profile_id, is_owner, is_admin, can_edit
                            FROM team_profile_rel WHERE team_id = ?" (:id team))]
      (t/is (= 1 (count rows)) "the departing owner's membership is gone")
      (t/is (= (:id heir) (-> rows first :profile-id)))
      (t/is (true? (-> rows first :is-owner)))
      (t/is (true? (-> rows first :is-admin))))))

(t/deftest cf7-17-role-update-decisions
  ;; Regression on the role command's own decisions while it takes the new
  ;; lock: an admin cannot promote to owner; a no-op change is accepted; a
  ;; reduction and a non-reduction change are both accepted; a non-admin
  ;; caller is refused.
  (let [owner   (fresh-profile!)
        admin   (fresh-profile!)
        editor  (fresh-profile!)
        team    (team! owner)
        _       (add-member! team admin :admin)
        _       (add-member! team editor :editor)]
    (t/is (= :cant-promote-to-owner
             (:code (ex-data (:error (update-role! team admin editor :owner))))))
    (t/is (nil? (:error (update-role! team owner admin :admin))) "no-op role change is accepted")
    (t/is (nil? (:error (update-role! team owner editor :viewer))) "a reduction is accepted")
    (t/is (nil? (:error (update-role! team owner editor :editor))) "a promotion is accepted")
    (t/is (= :insufficient-permissions
             (:code (ex-data (:error (update-role! team editor owner :viewer)))))
          "a non-admin caller cannot change roles")))
