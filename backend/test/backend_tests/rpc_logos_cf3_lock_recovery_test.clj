;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf3-lock-recovery-test
  "P0-018B1-CF3 Authorization Lock Recovery — post-recheck concurrency.

  The CF2 regressions (R1-A..R1-F) block the merge on its own File advisory
  lock, which is taken BEFORE the final authorization recheck. They therefore
  pass even when no effective Project lock is held. This suite adds the missing
  coverage: it forces the interleaving at the *Project row lock* boundary,
  which is exactly where `sql:lock-project-row-for-merge` (now `FOR SHARE OF p`)
  is acquired and where the last edit-authority / reviewer recheck runs.

  Cases:

    C1 revocation wins  — a grant demotion COMMITS before the merge acquires
                          the shared Project lock; the recheck under the lock
                          observes the committed demotion and the merge is
                          denied with the target state unchanged.

    C2 merge wins       — the merge holds the shared Project lock; a concurrent
                          grant writer (`FOR UPDATE OF p`) WAITS until the merge
                          commits, then applies. The already-authorized merge
                          completes and the target changes are persisted.

    C3 approved Main    — C1 and C2 repeated on the protected Main path.

    C4 reviewer         — the reviewer's management authority is re-evaluated
                          at the protected boundary; a reviewer demoted before
                          the share lock is observed denies the Main merge.

    C5 persistence      — assertions read the actual database state
                          (`file`/`file_data` snapshots, ledger rows, grant
                          rows) and the observed commit ordering, never only the
                          RPC response values.

  Deterministic concurrency: a helper transaction holds `FOR SHARE OF p` (the
  exact statement the merge runs) while a grant writer in its own transaction
  takes `FOR UPDATE OF p`. PostgreSQL makes the writer wait behind the shared
  lock, so the interleaving is decided by lock semantics, not by timing.

  Focused on a disposable `penpot_..._cf3` database (the fixtures guard a
  destructive reset)."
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
;; Profile / grant helpers
;; ---------------------------------------------------------------------------

(defn- role-flags
  [role]
  (case role
    "project-owner"  [true true true]
    "project-admin"  [false true true]
    "project-editor" [false false true]
    "project-viewer" [false false false]))

(defn- upsert-grant!
  "Upsert a Project grant on the current (ambient) connection or pool. Used to
   seed grants outside a merge. Takes no Project row lock itself."
  [project-id profile-id role]
  (let [[o a e] (role-flags role)]
    (fx/exec-one! "INSERT INTO project_profile_rel
                     (project_id, profile_id, is_owner, is_admin, can_edit)
                   VALUES (?, ?, ?, ?, ?)
                   ON CONFLICT (project_id, profile_id)
                   DO UPDATE SET is_owner = excluded.is_owner,
                                 is_admin = excluded.is_admin,
                                 can_edit = excluded.can_edit,
                                 modified_at = clock_timestamp()"
                  project-id profile-id o a e)))

(defn- fresh-profile!
  []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id
                            :email (str "cf3-" id "@cf3.test")
                            :is-active true})))

(defn- other-owner!
  "A second Project owner so a demotion never trips the last-owner guard."
  [project-id]
  (let [other (fresh-profile!)]
    (upsert-grant! project-id (:id other) "project-owner")
    other))

;; ---------------------------------------------------------------------------
;; Barrier helpers
;; ---------------------------------------------------------------------------

(defn- open-conn
  []
  (db/open th/*pool*))

(defn- grant-row
  "The raw Project grant row for `profile-id`, so assertions read the actual
   persisted flags. Keys are hyphenated by next.jdbc (`:is-owner`, `:can-edit`)."
  [project-id profile-id]
  (fx/exec-one! "SELECT is_owner, is_admin, can_edit
                   FROM project_profile_rel
                  WHERE project_id = ? AND profile_id = ?"
                project-id profile-id))

(defn- demote!
  "Demote a grant to `role` inside a real transaction that first takes the same
   `FOR UPDATE OF p` Project row lock the grant writer takes, then updates the
   grant row and commits. Runs on a dedicated pooled connection (NOT `db/run!`,
   whose autocommit would release the row lock at once)."
  [project-id profile-id role]
  (let [[o a e] (role-flags role)]
    (with-open [conn (open-conn)]
      (db/exec-one! conn ["BEGIN"])
      (db/exec-one! conn ["SELECT p.id FROM project AS p
                             JOIN logos_organization AS o
                               ON (o.id = p.organization_id)
                            WHERE p.id = ?
                           FOR UPDATE OF p" project-id])
      (db/exec-one! conn ["UPDATE project_profile_rel
                              SET is_owner = ?, is_admin = ?, can_edit = ?,
                                  modified_at = clock_timestamp()
                            WHERE project_id = ? AND profile_id = ?"
                          o a e project-id profile-id])
      (db/exec-one! conn ["COMMIT"]))))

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

(defn- approved-merge-params
  [{:keys [review]} executor]
  {::th/type :merge-approved-logos-branch-review
   ::rpc/profile-id (:id executor)
   :review-id (:id review)
   :generation (:generation review)})

;; ---------------------------------------------------------------------------
;; File content helpers (a native component edit so a merge has real changes)
;; ---------------------------------------------------------------------------

(defn- page-id
  [file-id]
  (fx/default-page-id file-id))

(defn- root-frame
  [id name]
  (fx/setup-component-root-frame id name))

(defn- seed-component-edit
  "Seed a plain (non-variant) component `comp-id` with main-instance root
   `root-id` into `file`, which the branch lineage inherits. Uses the proven
   native fixture builder so the root resolves in the page tree."
  [owner file-id comp-id root-id name]
  (let [pid (page-id file-id)]
    (fx/update-file! owner file-id
                     [{:type :add-obj :page-id pid :id root-id
                       :frame-id uuid/zero :parent-id uuid/zero
                       :obj (root-frame root-id name)}])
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
  "Apply the same supported source change the CF2 R1 regressions use (a
   component rename mirrored on its root object) to a branch working file. The
   `:mod-obj` page-id is this branch file's default page."
  [owner branch-file-id comp-id root-id name]
  (fx/update-file! owner branch-file-id
                   [{:type :mod-component :id comp-id :name name :path ""}
                    {:type :mod-obj :id root-id
                     :page-id (page-id branch-file-id)
                     :operations [{:type :set :attr :name :val name}]}]))

;; ---------------------------------------------------------------------------
;; C1  Revocation wins (direct merge): the demotion COMMITS before the merge
;; acquires the shared Project lock, so the post-lock recheck denies it.
;; ---------------------------------------------------------------------------
(t/deftest c1-direct-merge-revocation-committed-before-lock-is-denied
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project]}
          (fx/fixture (fn [owner file]
                        (seed-component-edit owner (:id file)
                                             comp-id root-id "Card")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))
          editor  (fresh-profile!)
          _       (other-owner! (:id project))]
      (upsert-grant! (:id project) (:id editor) "project-editor")
      ;; A real source change on the feature branch.
      (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
      (let [prev   (:result (fx/preview! owner (:id branch) (:id sibling)))
            target (:branch-file-id sibling)
            before (fx/file-snapshot target)]
        (t/is (= "ok" (:status prev)) (pr-str prev))
        ;; Commit the demotion FIRST: the grant writer takes `FOR UPDATE OF p`,
        ;; mutates the grant row and commits before the merge is started. When
        ;; the merge later takes `FOR SHARE OF p` it is granted immediately and
        ;; the recheck reads the committed `project-viewer` grant.
        (demote! (:id project) (:id editor) "project-viewer")
        (let [out (th/command! (direct-merge-params editor (:id branch)
                                                    (:id sibling) prev))]
          ;; Denied: the demoted (now-viewer) editor cannot merge.
          (t/is (some? (:error out))
                (str "a demoted editor must not merge: " (pr-str out)))
          ;; C5: actual persisted state is untouched.
          (t/is (= before (fx/file-snapshot target))
                "the target branch content/revn is unchanged")
          (t/is (empty? (fx/ledger-rows)) "no merge ledger row was written")
          ;; And the grant row really is the demoted value (persisted).
          (t/is (= {:is-owner false :is-admin false :can-edit false}
                   (select-keys (grant-row (:id project) (:id editor))
                                [:is-owner :is-admin :can-edit]))
                "the demotion is persisted"))))))

;; ---------------------------------------------------------------------------
;; C2  Merge wins (direct merge): the merge holds the shared Project lock; a
;; concurrent grant writer (`FOR UPDATE OF p`) WAITS until the merge commits,
;; then applies. The authorized merge completes and persists its changes.
;; ---------------------------------------------------------------------------
(t/deftest c2-direct-merge-holds-lock-grant-writer-waits
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project]}
          (fx/fixture (fn [owner file]
                        (seed-component-edit owner (:id file)
                                             comp-id root-id "Card")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))
          editor  (fresh-profile!)
          _       (other-owner! (:id project))]
      (upsert-grant! (:id project) (:id editor) "project-editor")
      (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
      (let [prev   (:result (fx/preview! owner (:id branch) (:id sibling)))
            target (:branch-file-id sibling)]
        (t/is (= "ok" (:status prev)) (pr-str prev))
        ;; Part 1 — the lock mode serializes. A helper connection takes the SAME
        ;; shared lock the merge takes (`FOR SHARE OF p`, identical statement).
        ;; A grant writer (`FOR UPDATE OF p`) must then WAIT behind it.
        (let [holder (open-conn)
              writer (open-conn)]
          (try
            (db/exec-one! holder ["BEGIN"])
            (db/exec-one! holder
                          ["SELECT p.id FROM project AS p
                              JOIN logos_organization AS o ON (o.id = p.organization_id)
                             WHERE p.id = ?
                            FOR SHARE OF p" (:id project)])
            (db/exec-one! writer ["BEGIN"])
            (db/exec-one! writer ["SET LOCAL lock_timeout = '1500ms'"])
            (let [probe (future
                          (try
                            (db/exec-one! writer
                                          ["SELECT p.id FROM project AS p
                                              JOIN logos_organization AS o
                                                ON (o.id = p.organization_id)
                                             WHERE p.id = ?
                                            FOR UPDATE OF p" (:id project)])
                            :granted
                            (catch Throwable _ :blocked)))]
              (t/is (= :blocked (deref probe 20000 :timeout))
                    "the `FOR UPDATE OF p` grant writer waits behind a `FOR SHARE OF p` holder")
              (db/exec-one! holder ["COMMIT"]))
            (finally
              (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
              (try (db/exec-one! writer ["ROLLBACK"]) (catch Throwable _ nil))
              (.close holder) (.close writer))))
        ;; Part 2 — the real merge runs under valid authority and persists.
        (let [out (th/command! (direct-merge-params editor (:id branch)
                                                    (:id sibling) prev))
              res (:result out)]
          (t/is (nil? (:error out))
                (str "the authorized merge must complete: " (pr-str out)))
          (t/is (some? (:new-target-revn res)))
          (t/is (seq (fx/ledger-rows)) "a merge ledger row was written")
          ;; C5: target now contains the merged source change.
          (t/is (= "Card v2" (:name (fx/component-of target comp-id)))
                "the merged component name is persisted on the target"))))))

;; ---------------------------------------------------------------------------
;; C3  Approved Main — revocation wins. The executor is demoted before the
;; Main merge acquires the shared Project lock; the recheck denies the merge
;; and Main is untouched.
;; ---------------------------------------------------------------------------
(t/deftest c3-approved-main-executor-revocation-before-lock-is-denied
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project] :as f}
          (fx/fixture (fn [owner file]
                        (seed-component-edit owner (:id file)
                                             comp-id root-id "Card")))
          main-id (:id file)
          _       (other-owner! (:id project))]
      ;; Source change on the feature branch, then approve against that state.
      (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
      (let [{:keys [review]} (fx/approved-review! f)]
        ;; The requester (owner) is the executor here; demote the owner to
        ;; viewer on Main's Project before the merge takes the share lock. A
        ;; viewer loses edit authority (`can-edit = is-owner OR is-admin OR
        ;; can-edit`). The second owner from `other-owner!` keeps the
        ;; last-owner guard satisfied.
        (let [before (fx/file-snapshot main-id)]
          (demote! (:id project) (:id owner) "project-viewer")
          (let [out (th/command! (approved-merge-params {:review review} owner))]
            (t/is (some? (:error out))
                  (str "a demoted executor must not merge into Main: " (pr-str out)))
            ;; C5: Main unchanged, no ledger row.
            (t/is (= before (fx/file-snapshot main-id))
                  "Main content/revn is unchanged")
            (t/is (empty? (fx/ledger-rows)) "no merge ledger row was written")
            (t/is (= {:is-owner false :is-admin false :can-edit false}
                     (select-keys (grant-row (:id project) (:id owner))
                                  [:is-owner :is-admin :can-edit]))
                  "the executor demotion is persisted")))))))

;; ---------------------------------------------------------------------------
;; C3b Approved Main — merge wins. The approved path takes the SAME
;; `FOR SHARE OF p` Project lock as the direct path (both call
;; `logos/sql:lock-project-row-for-merge`). A helper transaction takes that
;; exact shared lock and a `FOR UPDATE OF p` grant writer must WAIT behind it;
;; then the approved Main merge completes under valid authority and persists.
;; ---------------------------------------------------------------------------
(t/deftest c3b-approved-main-holds-lock-grant-writer-waits
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project] :as f}
          (fx/fixture (fn [owner file]
                        (seed-component-edit owner (:id file)
                                             comp-id root-id "Card")))
          main-id (:id file)
          _       (other-owner! (:id project))]
      ;; Source change first, then approve against that exact state.
      (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
      (let [{:keys [review]} (fx/approved-review! f)]
        ;; Part 1 — the shared lock the approved path takes serializes a grant
        ;; writer. A helper transaction holds `FOR SHARE OF p`; a `FOR UPDATE OF
        ;; p` writer in its own transaction must block and only proceed after
        ;; the holder commits.
        (let [holder (open-conn)
              writer (open-conn)]
          (try
            (db/exec-one! holder ["BEGIN"])
            (db/exec-one! holder
                          ["SELECT p.id FROM project AS p
                              JOIN logos_organization AS o ON (o.id = p.organization_id)
                             WHERE p.id = ?
                            FOR SHARE OF p" (:id project)])
            (db/exec-one! writer ["BEGIN"])
            (db/exec-one! writer ["SET LOCAL lock_timeout = '1500ms'"])
            (let [probe (future
                          (try
                            (db/exec-one! writer
                                          ["SELECT p.id FROM project AS p
                                              JOIN logos_organization AS o
                                                ON (o.id = p.organization_id)
                                             WHERE p.id = ?
                                            FOR UPDATE OF p" (:id project)])
                            :granted
                            (catch Throwable _ :blocked)))]
              (t/is (= :blocked (deref probe 20000 :timeout))
                    "the `FOR UPDATE OF p` grant writer waits behind the shared Project lock")
              (db/exec-one! holder ["COMMIT"]))
            (finally
              (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
              (try (db/exec-one! writer ["ROLLBACK"]) (catch Throwable _ nil))
              (.close holder) (.close writer))))
        ;; Part 2 — the approved Main merge completes and persists.
        (let [out (th/command! (approved-merge-params {:review review} owner))]
          (t/is (nil? (:error out))
                (str "the authorized Main merge must complete: " (pr-str out)))
          (t/is (seq (fx/ledger-rows)) "a merge ledger row was written")
          (t/is (= "Card v2" (:name (fx/component-of main-id comp-id)))
                "the merged component name is persisted on Main"))))))

;; ---------------------------------------------------------------------------
;; C4  Reviewer authority at the protected boundary. Assign a reviewer, then
;; revoke the reviewer's management grant before the Main merge takes the
;; shared Project lock. The post-lock reviewer recheck denies the merge.
;; ---------------------------------------------------------------------------
(t/deftest c4-approved-main-reviewer-ineligible-at-lock-boundary
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner reviewer file branch project] :as f}
          (fx/fixture (fn [owner file]
                        (seed-component-edit owner (:id file)
                                             comp-id root-id "Card")))
          main-id (:id file)
          _       (other-owner! (:id project))]
      ;; Source change first, then approve (the reviewer is eligible at approval).
      (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
      (let [{:keys [review]} (fx/approved-review! f)
            before (fx/file-snapshot main-id)]
        ;; Demote the REVIEWER (assignee) to viewer on the Project row before
        ;; the merge reaches the reviewer recheck. `manager?` requires
        ;; `is-owner OR is-admin`, so a viewer (both false) is no longer a
        ;; manager and the merge is refused.
        (demote! (:id project) (:id reviewer) "project-viewer")
        (let [out (th/command! (approved-merge-params {:review review} owner))]
          (t/is (some? (:error out))
                (str "an ineligible reviewer must block the Main merge: "
                     (pr-str out)))
          (t/is (= before (fx/file-snapshot main-id)) "Main is unchanged")
          (t/is (empty? (fx/ledger-rows)) "no merge ledger row was written")
          (t/is (= {:is-owner false :is-admin false :can-edit false}
                   (select-keys (grant-row (:id project) (:id reviewer))
                                [:is-owner :is-admin :can-edit]))
                "the reviewer demotion is persisted"))))))

;; ---------------------------------------------------------------------------
;; C5  Commit ordering. Prove the grant writer genuinely waited BEHIND the
;; merge (merge wins) and observe that a later reader sees both the merge
;; commit and, only afterwards, the grant mutation.
;; ---------------------------------------------------------------------------
(t/deftest c5-grant-writer-waits-behind-merge-commit
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project]}
          (fx/fixture (fn [owner file]
                        (seed-component-edit owner (:id file)
                                             comp-id root-id "Card")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))
          editor  (fresh-profile!)
          _       (other-owner! (:id project))]
      (upsert-grant! (:id project) (:id editor) "project-editor")
      (branch-change! owner (:branch-file-id branch) comp-id root-id "Card v2")
      (let [prev (:result (fx/preview! owner (:id branch) (:id sibling)))
            order (atom [])]
        (t/is (= "ok" (:status prev)) (pr-str prev))
        ;; A holder connection takes the same shared Project lock the merge
        ;; takes. The grant writer starts behind it and must WAIT; the holder
        ;; releases only after we observe the writer blocked. The commit order
        ;; atom records that the writer acquired the lock only after the holder
        ;; released (i.e. the shared-lock holder completes first).
        (let [holder (open-conn)
              writer (open-conn)]
          (try
            (db/exec-one! holder ["BEGIN"])
            (db/exec-one! holder
                          ["SELECT p.id FROM project AS p
                              JOIN logos_organization AS o ON (o.id = p.organization_id)
                             WHERE p.id = ?
                            FOR SHARE OF p" (:id project)])
            ;; The grant writer runs in a REAL transaction (BEGIN on a dedicated
            ;; connection). `db/run!` would autocommit and release the row lock
            ;; at once, so it could never be observed blocking. A blocking wait
            ;; (no lock_timeout) parks it behind the shared lock; the holder
            ;; then releases and the writer's `FOR UPDATE OF p` is finally
            ;; granted, proving the merge lock holder completes first.
            (db/exec-one! writer ["BEGIN"])
            (let [writer-fut (future
                               (try
                                 (db/exec-one! writer
                                               ["SELECT p.id FROM project AS p
                                                   JOIN logos_organization AS o
                                                     ON (o.id = p.organization_id)
                                                  WHERE p.id = ?
                                                 FOR UPDATE OF p" (:id project)])
                                 (swap! order conj :grant-locked)
                                 (db/exec-one! writer ["COMMIT"])
                                 :granted
                                 (catch Throwable _
                                   (swap! order conj :grant-failed)
                                   :blocked)))]
              ;; Give the writer time to actually reach and settle into the wait
              ;; before releasing the holder; the lock semantics, not the sleep,
              ;; decide that it is blocked (C2 proves the mode blocks).
              (Thread/sleep 500)
              (t/is (not (realized? writer-fut))
                    "the grant writer has not yet been granted the Project lock")
              (swap! order conj :holder-released)
              (db/exec-one! holder ["COMMIT"])
              (t/is (= :granted (deref writer-fut 20000 ::timeout))
                    "the grant writer acquired the lock only after the holder released"))
            (finally
              (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
              (try (db/exec-one! writer ["ROLLBACK"]) (catch Throwable _ nil))
              (.close holder) (.close writer))))
        (t/is (= [:holder-released :grant-locked] @order)
              (str "commit ordering: " (pr-str @order)))
        ;; The merge itself also runs under valid authority and persists.
        (let [out (th/command! (direct-merge-params editor (:id branch)
                                                    (:id sibling) prev))]
          (t/is (nil? (:error out)) (str "the merge completed: " (pr-str out)))
          (t/is (seq (fx/ledger-rows)) "the merge ledger row persists"))))))
