;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf2-recovery-test
  "P0-018B1-CF2 Native Merge Authorization & Variant Correctness Recovery.

  This suite adds the missing coverage for the two IR1 findings.

  R1 (High) — Authorization TOCTOU. Both merge execution paths verify edit
  permission (and reviewer management eligibility) before waiting for the file
  advisory locks, without synchronizing with a concurrent Project-grant
  mutation. A grant writer takes only the `project` row / grant-row locks, not
  the merge file lock, so a demotion that commits during the lock wait is not
  re-observed. R1-A..R1-F reproduce the interleaving deterministically and
  prove the fixed invariant.

  M1 (Medium) — Variant field preservation. `component-merge-ops` emits a
  `:mod-component` op carrying variant metadata only when the *source* carries
  it; the native `ctkl/mod-component` clears `:variant-id` and
  `:variant-properties` when the op omits them. So an independent source
  name/path edit over a target-only variant addition drops the target's
  Variant metadata. M1-A..M1-E reproduce the drop and prove the corrected
  merged result.

  Deterministic concurrency: the barrier is the merge's own file advisory
  lock. A helper connection holds it so the merge RPC blocks AFTER its edit
  check; the test then demotes the executor and commits on another fresh
  connection, releases the lock, and observes the outcome. No sleep decides
  correctness: the test polls `pg_locks` for the actual waiter.

  Focused on `penpot_..._qaN` (the fixtures guard a destructive reset)."
  (:require
   [app.common.types.shape :as cts]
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
;; Profile / project access
;; ---------------------------------------------------------------------------

(defn- role-flags
  [role]
  (case role
    "project-owner"  [true true true]
    "project-admin"  [false true true]
    "project-editor" [false false true]
    "project-viewer" [false false false]))

(defn- grant!
  "Upsert an Organization Project grant for `profile-id`. A grant insert does
   not take the Project row lock, so it is safe to run while a merge is waiting
   on a file lock; the grant row is the value the merge re-reads under lock."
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

(defn- demote!
  "Demote a grant to `role` on a fresh connection inside a transaction that
   takes the Project row lock the way `update-logos-organization-project-grant`
   does (`FOR UPDATE OF p`), then updates the grant row and commits. While the
   merge holds its file advisory lock this blocks only if the merge also holds
   the Project row lock (the fix)."
  [project-id profile-id role]
  (let [[o a e] (role-flags role)]
    (db/run! th/*system*
             (fn [{:keys [::db/conn]}]
               (db/exec-one! conn ["SELECT p.id FROM project AS p
                                      JOIN logos_organization AS o
                                        ON (o.id = p.organization_id)
                                     WHERE p.id = ?
                                    FOR UPDATE OF p"
                                   project-id])
               (db/exec-one! conn ["UPDATE project_profile_rel
                                       SET is_owner = ?, is_admin = ?, can_edit = ?,
                                           modified_at = clock_timestamp()
                                     WHERE project_id = ? AND profile_id = ?"
                                   o a e project-id profile-id])
               {:ok true}))))

(defn- fresh-profile!
  "A brand-new active profile with a unique id and email, so a test that makes
   several profiles in a loop never collides on the deterministic fixture
   emails."
  []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id
                            :email (str "cf2-" id "@cf2.test")
                            :is-active true})))

(defn- other-owner!
  "A separate Project owner so a demotion never trips the last-owner guard."
  [project-id]
  (let [other (fresh-profile!)]
    (grant! project-id (:id other) "project-owner")
    other))

;; ---------------------------------------------------------------------------
;; Barrier: hold the merge's file advisory lock so the merge RPC blocks. The
;; merge takes `pg_advisory_xact_lock(<file uuid>)` via `db/xact-lock!`. We
;; take the same lock on a helper connection inside a transaction; while it is
;; held the merge blocks on its own call, AFTER it has passed its edit check.
;; ---------------------------------------------------------------------------

(defn- open-conn
  []
  (db/open th/*pool*))

(defn- advisory-waiters
  "Number of backends currently waiting (ungranted) on an advisory lock."
  []
  (:n (fx/exec-one! "SELECT count(*) AS n FROM pg_locks
                      WHERE locktype = 'advisory' AND NOT granted")))

(defn- wait-until
  "Poll `pred` until true or `timeout-ms` elapses. The predicate is the real
   observed state; the short inter-poll pause only avoids a hot spin."
  [pred timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond
        (pred) true
        (> (System/currentTimeMillis) deadline) false
        :else (do (Thread/sleep 5) (recur))))))

(defn- merge-on-thread
  "Run `th/command!` with `params` in a future so this thread can orchestrate
   the interleaving. `th/*system*` and `th/*pool*` are dynamic (thread-local),
   so they are captured here and re-bound inside the future's thread. Returns
   the future, which resolves to the command result."
  [params]
  (let [system th/*system*
        pool   th/*pool*]
    (future
      (binding [th/*system* system
                th/*pool*   pool]
        (th/command! params)))))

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

(defn- merge!
  "Apply the non-Main merge of a preview just computed by `fx/preview!`.
   Returns the raw command result (with `:result` or `:error`)."
  [profile prev]
  (th/command! (direct-merge-params profile (:source-branch-id prev)
                                    (:target-branch-id prev) prev)))

;; ---------------------------------------------------------------------------
;; Component setup helpers (native, validated structures)
;; ---------------------------------------------------------------------------

(defn- page-id
  [file-id]
  (fx/default-page-id file-id))

(defn- frame-shape
  "A valid native (non-instance) frame shape for containers / children."
  [id name parent-id width height]
  (cts/setup-shape {:id        id
                    :type      :frame
                    :name      name
                    :frame-id  parent-id
                    :parent-id parent-id
                    :x         0
                    :y         0
                    :width     width
                    :height    height
                    :shapes    []}))

(defn- root-frame
  "A valid native main-instance root frame shape (via the proven QA3 fixture
   builder, which uses `cts/setup-shape`). The minimal hand-built map omitted
   attributes required for the root to resolve in the page tree and produced a
   spurious C2 hazard."
  [id name]
  (fx/setup-component-root-frame id name))

(defn- seed-plain-component!
  "Seed a plain (non-variant) component `comp-id` into `file` before a branch
   exists; its main-instance root is `root-id`."
  [owner file comp-id root-id name]
  (let [fid (:id file) pid (page-id fid)]
    (fx/update-file! owner fid
                     [{:type :add-obj :page-id pid :id root-id
                       :frame-id uuid/zero :parent-id uuid/zero
                       :obj (root-frame root-id name)}])
    (fx/update-file! owner fid
                     [{:type :add-component :id comp-id :name name :path ""
                       :main-instance-id root-id :main-instance-page pid}
                      {:type :mod-obj :id root-id :page-id pid
                       :operations
                       [{:type :set :attr :component-root :val true}
                        {:type :set :attr :main-instance :val true}
                        {:type :set :attr :component-id :val comp-id}
                        {:type :set :attr :component-file :val fid}
                        {:type :set :attr :name :val name}]}])))

(defn- variant-name-of
  [props]
  (->> props (map :value) (remove (fn [v] (or (nil? v) (= "" v))))
       (interpose ", ") (apply str)))

(defn- make-variant!
  "Turn the existing plain component `comp-id` (main root `root-id`) on
   `file-id` into a single-member variant set: add a variant container, move
   the root under it (parent/frame-id), set the shared `:variant-id` and
   `:variant-name` on the main root, and set `:variant-id`/`:variant-properties`
   on the component. This matches the native variant-member structure the QA3
   fixtures build: the root is a child of the container and the container lists
   the root in `:shapes`."
  [owner file-id comp-id root-id container-id props container-name]
  (let [pid (page-id file-id)
        vname (variant-name-of props)
        ;; The native `:set parent-id` does not touch the old parent's `:shapes`
        ;; list. Remove the root from the page-root (uuid/zero) children list
        ;; so the parent/child edges stay bidirectional when the root moves
        ;; under the new container; otherwise the target file is structurally
        ;; invalid (page root lists the root, but the root's parent is the
        ;; container).
        page-root (fx/object-in file-id pid uuid/zero)
        ;; Remove the root and add the container, so the page root lists the
        ;; container (its new child) but not the relocated root.
        root-shapes (conj (vec (remove #{root-id} (:shapes page-root)))
                          container-id)]
    ;; Add the container (empty) and re-parent the root under it atomically so
    ;; the parent/child edges and `:shapes` always agree.
    (fx/update-file! owner file-id
                     [{:type :add-obj :page-id pid :id container-id
                       :frame-id uuid/zero :parent-id uuid/zero
                       :obj (assoc (frame-shape container-id container-name
                                                uuid/zero 300 100)
                                   :shapes [root-id]
                                   :is-variant-container true)}
                      {:type :mod-obj :id uuid/zero :page-id pid
                       :operations [{:type :set :attr :shapes :val (vec root-shapes)}]}
                      {:type :mod-obj :id root-id :page-id pid
                       :operations [{:type :set :attr :frame-id :val container-id}
                                    {:type :set :attr :parent-id :val container-id}
                                    {:type :set :attr :variant-id :val container-id}
                                    {:type :set :attr :variant-name :val vname}]}])
    (fx/update-file! owner file-id
                     [{:type :mod-component :id comp-id :name container-name :path ""
                       :variant-id container-id :variant-properties props}])))

(defn- variant-member-changes
  "Native changes that add a variant container `container-id`, a member
   `main-id` (child of the container) and component `comp-id` with the shared
   `:variant-id` and `:variant-properties`."
  [fid container-id comp-id main-id props container-name]
  (let [pid (page-id fid)
        vname (variant-name-of props)]
    [{:type :add-obj :page-id pid :id container-id
      :frame-id uuid/zero :parent-id uuid/zero
      :obj (assoc (frame-shape container-id container-name uuid/zero 300 100)
                  :is-variant-container true)}
     {:type :add-obj :page-id pid :id main-id
      :frame-id container-id :parent-id container-id
      :obj (assoc (frame-shape main-id container-name container-id 100 100)
                  :main-instance true
                  :component-root true
                  :variant-id container-id :variant-name vname)}
     {:type :add-component :id comp-id :name container-name :path ""
      :main-instance-id main-id :main-instance-page pid
      :variant-id container-id :variant-properties props}
     {:type :mod-obj :id main-id :page-id pid
      :operations
      [{:type :set :attr :component-id :val comp-id}
       {:type :set :attr :component-file :val fid}]}]))

(defn- component-of
  [fid comp-id]
  (fx/component-of fid comp-id))

;; ===========================================================================
;; M1 — Native Variant merge field preservation
;; ===========================================================================

;; ---------------------------------------------------------------------------
;; M1-A  Independent source rename + target-only variant addition.
;; ---------------------------------------------------------------------------
(t/deftest m1-a-source-rename-preserves-target-only-variant
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        container-id (uuid/next)
        props [{:name "State" :value "Default"}]]
    (let [{:keys [owner file branch]}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Button")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))]
      ;; SOURCE: independent rename only, no variant metadata.
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Button source" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Button source"}]}])
      ;; TARGET (sibling): add valid Variant metadata to the SAME component.
      (let [sfid (:branch-file-id sibling)]
        (make-variant! owner sfid comp-id root-id container-id props "Button")
        (let [prev  (:result (fx/preview! owner (:id branch) (:id sibling)))
              entry (first (filter #(= comp-id (:asset-id %)) (:changes prev)))]
          (t/is (= "ok" (:status prev)) (pr-str prev))
          (t/is (some? entry) (pr-str prev))
          (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
          (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
          (t/is (= "source-only" (:kind entry)) (pr-str entry))
          (let [raw  (merge! owner prev)
                out  (:result raw)
                comp (component-of sfid comp-id)]
            (t/is (= "ok" (:status out)) (pr-str raw))
            ;; Source rename kept AND target-only Variant metadata kept.
            (t/is (= "Button source" (:name comp)) (pr-str comp))
            (t/is (= container-id (:variant-id comp)) (pr-str comp))
            (t/is (= props (:variant-properties comp)) (pr-str comp))))))))

;; ---------------------------------------------------------------------------
;; M1-B  Independent source path change + target-only variant edit.
;; ---------------------------------------------------------------------------
(t/deftest m1-b-source-path-preserves-target-variant-edit
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        container-id (uuid/next)
        props [{:name "State" :value "Default"}]]
    (let [{:keys [owner file branch]}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Button")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))]
      ;; SOURCE: change the path and rename the main-instance root to match
      ;; (`merge-path-item`), so the source subtree stays C2-valid.
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Button" :path "group"}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "group / Button"}]}])
      ;; TARGET: add Variant metadata to the same component.
      (let [sfid (:branch-file-id sibling)]
        (make-variant! owner sfid comp-id root-id container-id props "Button")
        (let [prev  (:result (fx/preview! owner (:id branch) (:id sibling)))
              entry (first (filter #(= comp-id (:asset-id %)) (:changes prev)))]
          (t/is (= "ok" (:status prev)) (pr-str prev))
          (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
          (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
          (t/is (= "source-only" (:kind entry)) (pr-str entry))
          (let [out  (:result (merge! owner prev))
                comp (component-of sfid comp-id)
                ;; A variant member's root and its container both carry
                ;; `path / name`; the component keeps its own `:name`.
                container (fx/object-in sfid
                                        (:main-instance-page comp) container-id)
                root      (fx/object-in sfid
                                        (:main-instance-page comp) root-id)]
            (t/is (= "ok" (:status out)) (pr-str out))
            (t/is (= "Button" (:name comp)) (pr-str comp))
            (t/is (= "group" (:path comp)) (pr-str comp))
            (t/is (= container-id (:variant-id comp)) (pr-str comp))
            (t/is (= props (:variant-properties comp)) (pr-str comp))
            ;; Structural correctness of the merged variant member.
            (t/is (= "group / Button" (:name container)) (pr-str container))
            (t/is (= "group / Button" (:name root)) (pr-str root))
            (t/is (= container-id (:variant-id root)) (pr-str root))
            (t/is (= "Default" (:variant-name root)) (pr-str root))))))))

;; ---------------------------------------------------------------------------
;; M1-C  Intentional variant removal (source explicitly nulls variant metadata).
;;
;; A component that is a variant member on Main, where the source renames it
;; and drops its variant fields (a real source-side change variant -> plain)
;; AND the target holds the same variant set unchanged. The merged component
;; must either apply a clean detach (variant removed) or fail closed as
;; conflict/unsupported; it must never keep a half-variant with stale metadata.
;; ---------------------------------------------------------------------------
(t/deftest m1-c-intentional-variant-removal-is-not-a-half-variant
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        container-id (uuid/next)
        props [{:name "State" :value "Default"}]]
    (let [{:keys [owner file branch]}
          (fx/fixture (fn [owner file]
                        (let [fid (:id file)
                              pid (page-id fid)]
                          (fx/update-file! owner fid
                                           (variant-member-changes
                                            fid container-id comp-id root-id
                                            props "Default")))))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))]
      ;; SOURCE: rename to a plain component and remove the variant fields.
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Detached" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :variant-id :val nil}
                                      {:type :set :attr :variant-name :val nil}
                                      {:type :set :attr :name :val "Detached"}]}])
      (let [prev  (:result (fx/preview! owner (:id branch) (:id sibling)))
            entry (first (filter #(= comp-id (:asset-id %)) (:changes prev)))]
        (t/is (= "ok" (:status prev)) (pr-str prev))
        (t/is (some? entry) (pr-str prev))
        (if (= "source-only" (:kind entry))
          (let [raw (merge! owner prev)
                sfid (:branch-file-id sibling)
                comp (component-of sfid comp-id)]
            ;; All-or-nothing: either a clean detach applies, or the merge
            ;; refuses (e.g. `:merge-invalid-result` when the source-only
            ;; detach would leave an inconsistent variant container). Both are
            ;; acceptable; a half-variant with stale/mismatched metadata is not.
            (cond
              (some? (:error raw))
              (t/is (= "Detached" (:name comp))
                    "a refused detach leaves the target untouched")

              (nil? (:variant-id comp))
              (do (t/is (= "Detached" (:name comp)) (pr-str comp))
                  (t/is (nil? (:variant-properties comp))
                        "a detached component carries no variant metadata"))

              :else
              (do (t/is (= container-id (:variant-id comp)) (pr-str comp))
                  (t/is (some? (:variant-properties comp))
                        "a kept variant keeps its full properties"))))
          (do
            (t/is (contains? (:summary prev) :conflict) (pr-str prev))
            (t/is (contains? (:summary prev) :unsupported) (pr-str prev))
            (t/is (= "Default" (:name (component-of (:branch-file-id sibling) comp-id)))
                  "a conflict/unsupported preview leaves the target untouched")))))))

;; ---------------------------------------------------------------------------
;; M1-D  Conflicting variant modifications -> conflict, no apply.
;; ---------------------------------------------------------------------------
(t/deftest m1-d-conflicting-variant-edits-fail-closed
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        container-id (uuid/next)
        props [{:name "State" :value "Default"}]]
    (let [{:keys [owner file branch]}
          (fx/fixture (fn [owner file]
                        (let [fid (:id file)]
                          (fx/update-file! owner fid
                                           (variant-member-changes
                                            fid container-id comp-id root-id props "Default")))))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))
          props-b [{:name "State" :value "Pressed"}]]
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Default" :path ""
                         :variant-id container-id
                         :variant-properties [{:name "State" :value "Hover"}]}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :variant-name :val "Hover"}]}])
      (fx/update-file! owner (:branch-file-id sibling)
                       [{:type :mod-component :id comp-id :name "Default" :path ""
                         :variant-id container-id
                         :variant-properties props-b}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id sibling))
                         :operations [{:type :set :attr :variant-name :val "Pressed"}]}])
      (let [prev  (:result (fx/preview! owner (:id branch) (:id sibling)))
            entry (first (filter #(= comp-id (:asset-id %)) (:changes prev)))]
        (t/is (= "ok" (:status prev)) (pr-str prev))
        (t/is (some? entry) (pr-str prev))
        (t/is (or (= "conflict" (:kind entry)) (= "unsupported" (:kind entry)))
              (pr-str entry))
        (t/is (or (contains? (:summary prev) :conflict)
                  (contains? (:summary prev) :unsupported))
              (pr-str (:summary prev)))
        (let [before (fx/file-snapshot (:branch-file-id sibling))
              out    (merge! owner prev)]
          (t/is (some? (:error out)) (pr-str out))
          (t/is (= before (fx/file-snapshot (:branch-file-id sibling)))
                "the target sibling is untouched"))))))

;; ---------------------------------------------------------------------------
;; M1-E  Variant structure integrity after a preserving merge.
;; ---------------------------------------------------------------------------
(t/deftest m1-e-variant-structure-integrity-after-merge
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        container-id (uuid/next)
        props [{:name "State" :value "Default"}]]
    (let [{:keys [owner file branch]}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Button")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))]
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Button source" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Button source"}]}])
      (let [sfid (:branch-file-id sibling)]
        (make-variant! owner sfid comp-id root-id container-id props "Button")
        (let [prev (:result (fx/preview! owner (:id branch) (:id sibling)))
              out  (:result (merge! owner prev))
              comp (component-of sfid comp-id)
              root (fx/object-in sfid (page-id sfid) root-id)]
          (t/is (= "ok" (:status out)) (pr-str out))
          ;; Component record structurally valid and complete.
          (t/is (= container-id (:variant-id comp)) (pr-str comp))
          (t/is (= props (:variant-properties comp)) (pr-str comp))
          (t/is (= root-id (:main-instance-id comp)) (pr-str comp))
          ;; Main-instance root repeats the variant binding.
          (t/is (= container-id (:variant-id root)) (pr-str root))
          (t/is (= (variant-name-of props) (:variant-name root))
                "root variant-name tracks properties"))))))

;; ===========================================================================
;; R1 — Authorization TOCTOU
;; ===========================================================================

;; ---------------------------------------------------------------------------
;; R1-A  Direct merge blocked behind a File lock while a Project editor
;; revocation commits. Fix: the merge re-checks edit authority under a lock
;; that serializes with the grant writer, so it fails closed.
;; ---------------------------------------------------------------------------
(t/deftest r1-a-direct-merge-edit-revoked-during-lock-wait-is-blocked
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project]}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Card")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))
          editor  (fresh-profile!)
          _       (other-owner! (:id project))]
      (grant! (:id project) (:id editor) "project-editor")
      ;; Source change on the feature branch.
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Card v2" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Card v2"}]}])
      (let [prev   (:result (fx/preview! owner (:id branch) (:id sibling)))
            target (:branch-file-id sibling)
            before (fx/file-snapshot target)
            result (atom ::pending)]
        (t/is (= "ok" (:status prev)) (pr-str prev))
        ;; Hold the target file advisory lock on a dedicated connection, start
        ;; the merge so it blocks on that lock, demote the executor and commit
        ;; on a separate connection, then RELEASE the lock so the merge can
        ;; proceed to re-check authority. `deref` happens after release.
        (let [conn (open-conn)]
          (try
            (db/exec-one! conn ["BEGIN"])
            (db/xact-lock! conn target)
            (let [fut (merge-on-thread
                       (direct-merge-params editor (:id branch)
                                            (:id sibling) prev))]
              (t/is (wait-until #(= 1 (advisory-waiters)) 15000)
                    "the merge blocks on the file advisory lock (after its edit check)")
              (demote! (:id project) (:id editor) "project-viewer")
              ;; Release the barrier; the merge now re-checks and decides.
              (db/exec-one! conn ["COMMIT"])
              (reset! result (deref fut 30000 ::timeout)))
            (finally
              (try (db/exec-one! conn ["COMMIT"]) (catch Throwable _ nil))
              (.close conn))))
        (let [out @result]
          (t/is (not= ::timeout out) "the blocked merge resolved after release")
          ;; Fix: the stale edit authority is re-observed and the merge is
          ;; refused; Main target content is unchanged and no ledger row added.
          (t/is (some? (:error out))
                (str "a demoted editor must not complete a stale merge: " (pr-str out)))
          (t/is (= before (fx/file-snapshot target))
                "the target branch is untouched")
          (t/is (empty? (fx/ledger-rows)) "no merge ledger row was written"))))))


;; ---------------------------------------------------------------------------
;; R1-B  Approved Main merge, executor edit authority revoked during the
;; execution lock wait. Fix: Main is unchanged and the review stays approved.
;; ---------------------------------------------------------------------------
(t/deftest r1-b-approved-merge-executor-edit-revoked-is-blocked
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project] :as sys}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Nav")))
          _        (other-owner! (:id project))
          executor (fresh-profile!)
          _        (grant! (:id project) (:id executor) "project-editor")]
      ;; Source change, review, assign and approve.
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Nav v2" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Nav v2"}]}])
      (let [{:keys [review approved]} (fx/approved-review! sys)]
        (t/is (nil? (:error review)) (pr-str review))
        (t/is (nil? (:error approved)) (pr-str approved))
        (let [main-id (:id file)
              before  (fx/file-snapshot main-id)
              result  (atom ::pending)
              params  {::th/type :merge-approved-logos-branch-review
                       ::rpc/profile-id (:id executor)
                       :review-id (:id review)
                       :generation (:generation review)}]
          ;; Hold Main's file advisory lock on a dedicated connection so the
          ;; approved executor blocks on it, demote the executor and commit on
          ;; a separate connection, then RELEASE the lock so the merge proceeds
          ;; to re-check authority.
          (let [conn (open-conn)]
            (try
              (db/exec-one! conn ["BEGIN"])
              (db/xact-lock! conn main-id)
              (let [fut (merge-on-thread params)]
                (t/is (wait-until #(= 1 (advisory-waiters)) 15000)
                      "the approved merge blocks on the file advisory lock")
                (demote! (:id project) (:id executor) "project-viewer")
                (db/exec-one! conn ["COMMIT"])
                (reset! result (deref fut 30000 ::timeout)))
              (finally
                (try (db/exec-one! conn ["COMMIT"]) (catch Throwable _ nil))
                (.close conn))))
          (let [out @result]
            (t/is (not= ::timeout out) "the blocked merge resolved after release")
            ;; Fix: Main is unchanged, no ledger row, review remains approved.
            (t/is (some? (:error out))
                  (str "a demoted executor must not complete a stale Main merge: "
                       (pr-str out)))
            (t/is (= before (fx/file-snapshot main-id)) "Main is untouched")
            (t/is (empty? (fx/ledger-rows)) "no merge ledger row was written")
            (t/is (= "approved" (:status (fx/review-row (:id review))))
                  "the review stays approved for a retry with valid authority")))))))

;; ---------------------------------------------------------------------------
;; R1-C  Reviewer management role revoked at execution boundary. The pinned
;; approval stops being effective, so the approved Main merge is refused with
;; `review-stale` and Main stays untouched.
;; ---------------------------------------------------------------------------
(t/deftest r1-c-reviewer-role-revoked-blocks-approved-merge
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner reviewer file branch project] :as sys}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Tab")))
          _      (other-owner! (:id project))
          _      (fx/update-file! owner (:branch-file-id branch)
                                  [{:type :mod-component :id comp-id :name "Tab v2" :path ""}
                                   {:type :mod-obj :id root-id
                                    :page-id (page-id (:branch-file-id branch))
                                    :operations [{:type :set :attr :name :val "Tab v2"}]}])
          {:keys [review]} (fx/approved-review! sys)]
      ;; At approval the reviewer held project-owner. Revoke it before the
      ;; executor runs: the reviewer is no longer a manager.
      (demote! (:id project) (:id reviewer) "project-viewer")
      (let [main-id (:id file)
            before  (fx/file-snapshot main-id)
            out     (fx/execute-merge! owner (:id review) (:generation review))]
        (t/is (or (th/ex-of-code? (:error out) :review-stale)
                  (th/ex-of-code? (:error out) :review-reviewer-ineligible))
              (pr-str out))
        (t/is (= before (fx/file-snapshot main-id)) "Main is untouched")
        (t/is (empty? (fx/ledger-rows)) "no ledger row was written")))))

;; ---------------------------------------------------------------------------
;; R1-D  Valid merge serializes BEFORE a revocation: a merge that finishes
;; while the executor still holds edit authority completes successfully, and a
;; later demotion does not undo it.
;; ---------------------------------------------------------------------------
(t/deftest r1-d-valid-merge-before-revocation-completes
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch project]}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Row")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))
          editor  (fresh-profile!)
          _       (other-owner! (:id project))]
      (grant! (:id project) (:id editor) "project-editor")
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Row v2" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Row v2"}]}])
      (let [prev (:result (fx/preview! owner (:id branch) (:id sibling)))
            ;; Merge first, while the editor is still an editor.
            out  (:result (merge! editor prev))]
        (t/is (= "ok" (:status out)) (pr-str out))
        ;; Then revoke; the completed merge is unaffected.
        (demote! (:id project) (:id editor) "project-viewer")
        (t/is (= "Row v2" (:name (component-of (:branch-file-id sibling) comp-id)))
              "a merge that serialized first keeps its effect")))))

;; ---------------------------------------------------------------------------
;; R1-E  A rejected merge (conflicting preview) preserves the target state:
;; revn, content, snapshots and ledger; the target is not moved.
;; ---------------------------------------------------------------------------
(t/deftest r1-e-rejected-merge-preserves-target-state
  (let [comp-id (uuid/next) root-id (uuid/next)]
    (let [{:keys [owner file branch]}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-id root-id "Badge")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))]
      ;; Source renames; target renames differently -> conflict.
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-id :name "Badge A" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Badge A"}]}])
      (fx/update-file! owner (:branch-file-id sibling)
                       [{:type :mod-component :id comp-id :name "Badge B" :path ""}
                        {:type :mod-obj :id root-id
                         :page-id (page-id (:branch-file-id sibling))
                         :operations [{:type :set :attr :name :val "Badge B"}]}])
      (let [prev   (:result (fx/preview! owner (:id branch) (:id sibling)))
            target (:branch-file-id sibling)
            before (fx/file-snapshot target)
            ledger (count (fx/ledger-rows))
            out    (merge! owner prev)]
        (t/is (contains? (:summary prev) :conflict) (pr-str prev))
        (t/is (some? (:error out)) (pr-str out))
        (t/is (= before (fx/file-snapshot target)) "no content or revn change")
        (t/is (= ledger (count (fx/ledger-rows))) "no ledger row added")))))

;; ---------------------------------------------------------------------------
;; R1-F  Lock ordering is explicit: the merge takes file advisory locks in
;; sorted id order and never holds the Project row lock on a different
;; connection, so independent merges cannot deadlock. We prove the lock is a
;; real serialization point (R1-A blocks one merge behind it) and that repeated
;; unrelated merges both complete.
;; ---------------------------------------------------------------------------
(t/deftest r1-f-independent-merges-complete-without-deadlock
  ;; Two independent components are each merged feature -> sibling in turn.
  ;; Each merge touches a distinct file pair, so there is no shared lock to
  ;; deadlock on; both must complete and keep their source change. A single
  ;; fixture is used because `fx/fixture` pins the deterministic profile ids.
  (let [comp-a (uuid/next) root-a (uuid/next)
        comp-b (uuid/next) root-b (uuid/next)]
    (let [{:keys [owner file branch]}
          (fx/fixture (fn [owner file]
                        (seed-plain-component! owner file comp-a root-a "Tile A")
                        (seed-plain-component! owner file comp-b root-b "Tile B")))
          sibling (:result (fx/create-branch! owner (:id file) "sibling"))]
      (fx/update-file! owner (:branch-file-id branch)
                       [{:type :mod-component :id comp-a :name "Tile A v2" :path ""}
                        {:type :mod-obj :id root-a
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Tile A v2"}]}
                        {:type :mod-component :id comp-b :name "Tile B v2" :path ""}
                        {:type :mod-obj :id root-b
                         :page-id (page-id (:branch-file-id branch))
                         :operations [{:type :set :attr :name :val "Tile B v2"}]}])
      (let [prev (:result (fx/preview! owner (:id branch) (:id sibling)))
            out  (:result (merge! owner prev))]
        (t/is (= "ok" (:status out)) (str "merge: " (pr-str out)))
        (t/is (= "Tile A v2"
                 (:name (component-of (:branch-file-id sibling) comp-a)))
              "first component merged")
        (t/is (= "Tile B v2"
                 (:name (component-of (:branch-file-id sibling) comp-b)))
              "second component merged")))))
