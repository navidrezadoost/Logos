;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-component-merge-test
  "P0-018B1-A component identity classification, and P0-018B1-B component
  apply.

  Stage A classifies `:components` per id (ignoring `:modified-at`, comparing
  the subtree by shape id) and emits `scope \"component\"` entries. Stage B
  turns source-only component entries into native `:add-objs` /
  `:add-component` / `:mod-objs` / `:mod-component` / `:del-component` ops and
  applies them to a non-Main target or to Main through an approved review.

  A preview that carries any `conflict` or `unsupported` component entry stays
  fail closed at approval, exactly as before Stage B.

  Stage C treats variant fields (`:variant-id`, `:variant-properties`) as
  content and enforces invariant C4: a variant set (members sharing one
  `:variant-id`) merges as a unit, so one blocked member turns the whole set
  into a `conflict`.

  Stage D decomposes `:tokens-lib` by identity (`set-id`, `(set-id, token-id)`,
  `theme-id`, `:tokens-status`) and emits `scope \"token-set\"`, `\"token\"`,
  `\"token-theme\"` and `\"tokens-status\"` entries.

  Stage E applies appliable token entries with native `:set-token-set` /
  `:set-token` / `:set-token-theme` / `:set-tokens-status` ops. A source-only
  token entry stays appliable only when the whole batch keeps token invariants
  D1 (a renamed/deleted token is not left referenced), D2 (a renamed/deleted set
  is not left enabled by a theme) and D3 (a deleted set/theme is not left active
  in `:tokens-status`); otherwise every source-only token entry becomes
  `:unsupported` with a `:reason` and approval/merge fails closed. `:tokens-source`
  (library linkage) and structural set ops stay opaque."
  (:require
   [app.binfile.common :as bfc]
   [app.common.features :as cfeat]
   [app.common.types.shape :as cts]
   [app.common.types.tokens-lib :as ctob]
   [app.common.types.tokens-status :as ctos]
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.logos-branches :as logos]
   [backend-tests.helpers :as th]
   [clojure.datafy :refer [datafy]]
   [clojure.test :as t]))

(t/use-fixtures :once
  (partial th/init-config [:enable-logos-branches
                           :enable-logos-organizations
                           :enable-logos-organization-projects
                           :enable-logos-branch-reviews])
  th/init-system)

(defn- reset-database
  [next]
  (th/verify-test-database-authorization! th/*pool*)
  (db/transact! th/*pool*
                (fn [conn]
                  (db/exec-one! conn ["SET LOCAL rules.deletion_protection TO off"])
                  (db/exec! conn ["DO $$ DECLARE t text; BEGIN
                                     FOR t IN SELECT table_name
                                                FROM information_schema.tables
                                               WHERE table_schema = 'public'
                                                 AND table_name <> 'migrations'
                                     LOOP EXECUTE format('TRUNCATE TABLE %I CASCADE', t);
                                     END LOOP; END $$;"])))
  (next))

(t/use-fixtures :each (th/serial reset-database th/clean-storage))

;; ---------------------------------------------------------------------------
;; Helpers
;; ---------------------------------------------------------------------------

(defn- exec!
  [sql & params]
  (db/exec! th/*pool* (into [sql] params)))

(defn- exec-one!
  [sql & params]
  (db/exec-one! th/*pool* (into [sql] params)))

(defn- create-file!
  [profile project-id name]
  (th/create-file* 1 {:id (uuid/next)
                      :profile-id (:id profile)
                      :project-id project-id
                      :name name}))

(defn- create-branch!
  [profile file-id name]
  (th/command! {::th/type :create-logos-branch
                ::rpc/profile-id (:id profile)
                :file-id file-id
                :name name}))

(defn- grant-project!
  [project-id profile-id role]
  (let [flags (case role
                "project-owner"  [true true true]
                "project-admin"  [false true true]
                "project-editor" [false false true])]
    (exec-one! "INSERT INTO project_profile_rel
                   (profile_id, project_id, is_owner, is_admin, can_edit)
                VALUES (?, ?, ?, ?, ?)"
               profile-id project-id (nth flags 0) (nth flags 1) (nth flags 2))))

(defn- create-org-project!
  [owner]
  (let [team-id (:default-team-id owner)
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name (str "Comp Org " (uuid/next))}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name (str "Comp Project " (uuid/next))}))]
    {:org org :project project :team-id team-id}))

(defn- file-data
  [file-id]
  (:data (bfc/get-file th/*system* file-id :migrate? false :realize? true)))

(defn- page-ID
  [file-id]
  (-> (file-data file-id) :pages first))

(defn- main-revn
  [file-id]
  (:revn (exec-one! "SELECT revn FROM file WHERE id = ?" file-id)))

(defn- update-file!
  [profile file-id changes]
  (let [{:keys [revn vern]} (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                                       file-id)]
    (th/command! {::th/type :update-file
                  ::rpc/profile-id (:id profile)
                  :id file-id
                  :session-id (uuid/next)
                  :revn revn
                  :vern vern
                  :features cfeat/supported-features
                  :changes changes})))

(defn- create-review!
  [profile source-branch-id target-branch-id]
  (th/command! {::th/type :create-logos-branch-review
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(defn- assign-reviewer!
  [profile review-id email]
  (th/command! {::th/type :assign-logos-branch-review-reviewer
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :email email}))

(defn- approve!
  [profile review-id generation]
  (th/command! {::th/type :approve-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn- preview!
  [profile source-branch-id target-branch-id]
  (th/command! {::th/type :get-logos-branch-merge-preview
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(defn- merge!
  "Apply the non-Main merge of the exact preview just computed."
  [profile preview]
  (th/command! {::th/type :merge-logos-branch
                ::rpc/profile-id (:id profile)
                :source-branch-id (:source-branch-id preview)
                :target-branch-id (:target-branch-id preview)
                :source-revn (:source-revn preview)
                :target-revn (:target-revn preview)
                :base-revn (:base-revn preview)
                :preview-digest (:digest preview)}))

(defn- approved-review!
  "Create, staff and approve a branch -> Main review; returns the approval."
  [{:keys [owner reviewer branch file]}]
  (let [review (:result (create-review! owner (:id branch) (:id file)))]
    (t/is (nil? (:error review)) (pr-str review))
    (assign-reviewer! owner (:id review) (:email reviewer))
    (let [approved (:result (approve! reviewer (:id review) (:generation review)))]
      (t/is (nil? (:error approved)) (pr-str approved))
      approved)))

(defn- execute-merge!
  [profile review-id generation]
  (th/command! {::th/type :merge-approved-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn- review-row
  [review-id]
  (exec-one! "SELECT * FROM logos_branch_review WHERE id = ?" review-id))

(defn- ledger-rows
  []
  (exec! "SELECT * FROM logos_branch_merge"))

(defn- component-of
  [file-id comp-id]
  (get-in (file-data file-id) [:components comp-id]))

;; A component main-instance is a frame on the component's page. The default
;; page already holds the root frame at uuid/zero, so a fresh main-instance
;; frame is parented to that root.

(defn- setup-frame
  [id name]
  (assoc (cts/setup-shape {:id id
                           :type :frame
                           :name name
                           :frame-id uuid/zero
                           :parent-id uuid/zero
                           :x 0 :y 0 :width 100 :height 100
                           :shapes []})
         :main-instance true
         :component-root true))

(defn- add-frame-change!
  "Add a component main-instance frame to the given file's default page."
  [profile file-id frame-id name]
  (let [pid (page-ID file-id)]
    (update-file! profile file-id
                  [{:type :add-obj
                    :page-id pid
                    :id frame-id
                    :frame-id uuid/zero
                    :parent-id uuid/zero
                    :obj (setup-frame frame-id name)}])))

(defn- add-component-change!
  "Register a component whose main instance is `frame-id` on `file-id`'s
   default page. The main-instance root also receives the component identity
   attributes, exactly as the editor's `builder/add-component` sets them, so
   the file is valid under the strict merge validation. Without them the root
   frame is a bare main and the merge would be rejected."
  [profile file-id comp-id frame-id name]
  (update-file! profile file-id
                [{:type :add-component
                  :id comp-id
                  :name name
                  :path ""
                  :main-instance-id frame-id
                  :main-instance-page (page-ID file-id)}
                 {:type :mod-obj
                  :id frame-id
                  :page-id (page-ID file-id)
                  :operations
                  [{:type :set :attr :component-root :val true}
                   {:type :set :attr :main-instance :val true}
                   {:type :set :attr :component-id :val comp-id}
                   {:type :set :attr :component-file :val file-id}
                   {:type :set :attr :name :val name}]}]))

(defn- add-child-change!
  "Add a rectangle as a child of the component main-instance frame, so the
   component subtree changes by a real shape edit. Editing the main-instance
   frame directly is not a reliable fixture: the frame is a component-sync
   target and its content keys are regenerated from the component."
  [profile file-id root-id child-id name]
  (let [pid (page-ID file-id)]
    (update-file! profile file-id
                  [{:type :add-obj
                    :page-id pid
                    :id child-id
                    :frame-id root-id
                    :parent-id root-id
                    :obj (cts/setup-shape {:id child-id
                                           :type :rect
                                           :name name
                                           :x 0 :y 0 :width 40 :height 40
                                           :frame-id root-id
                                           :parent-id root-id})}])))

(defn- seed-component!
  "Seed a component into Main before the branch is created. `deleted?` stores
   the subtree in `:objects` by deleting without undelete support."
  ([profile file comp-id root-id] (seed-component! profile file comp-id root-id false))
  ([profile file comp-id root-id deleted?]
   (add-frame-change! profile (:id file) root-id "Button")
   (add-component-change! profile (:id file) comp-id root-id "Button")
   (when deleted?
     (update-file! profile (:id file)
                   [{:type :del-component :id comp-id :skip-undelete? true}]))))

;; ---------------------------------------------------------------------------
;; Variant sets (invariant C4)
;;
;; A valid Penpot variant set is a *variant container* frame whose children
;; are the members' main-instance variant shapes. Each member is a normal
;; component with `:variant-id` (= the container shape id) and
;; `:variant-properties`; its main-instance shape repeats those fields as
;; `:variant-id` and `:variant-name` (= the values joined by ", "). The
;; container name, every member shape name and `(merge-path-item path name)`
;; must all match, otherwise `validate-file` rejects the file.
;; ---------------------------------------------------------------------------

(defn- add-variant-container!
  "Add a variant-container frame that will parent the members' mains."
  [profile file-id container-id name]
  (let [pid (page-ID file-id)]
    (update-file! profile file-id
                  [{:type :add-obj
                    :page-id pid
                    :id container-id
                    :frame-id uuid/zero
                    :parent-id uuid/zero
                    :obj (assoc (cts/setup-shape {:id container-id
                                                  :type :frame
                                                  :name name
                                                  :frame-id uuid/zero
                                                  :parent-id uuid/zero
                                                  :x 0 :y 0 :width 300 :height 100
                                                  :shapes []})
                                :is-variant-container true)}])))

(defn- add-variant-member!
  "Add one variant member: a main-instance variant shape (child of the
   container) plus a component carrying the same `:variant-id` and
   `:variant-properties`. `container-name` is the shared set name (also the
   component name, so `merge-path-item` equals it)."
  [profile file-id container-id comp-id main-id v-id variant-properties container-name]
  (let [pid         (page-ID file-id)
        variant-name (->> variant-properties
                          (map :value)
                          (remove #(or (nil? %) (= "" %)))
                          (interpose ", ")
                          (apply str))]
    (update-file! profile file-id
                  [{:type :add-obj
                    :page-id pid
                    :id main-id
                    :frame-id container-id
                    :parent-id container-id
                    :obj (assoc (cts/setup-shape {:id main-id
                                                  :type :frame
                                                  :name container-name
                                                  :frame-id container-id
                                                  :parent-id container-id
                                                  :x 0 :y 0 :width 100 :height 100
                                                  :shapes []})
                                :main-instance true
                                :component-root true
                                :variant-id v-id
                                :variant-name variant-name)}
                   {:type :add-component
                    :id comp-id
                    :name container-name
                    :path ""
                    :main-instance-id main-id
                    :main-instance-page pid
                    :variant-id v-id
                    :variant-properties variant-properties}
                   {:type :mod-obj
                    :id main-id
                    :page-id pid
                    :operations
                    [{:type :set :attr :component-id :val comp-id}
                     {:type :set :attr :component-file :val file-id}]}])))

(defn- seed-variant-set!
  "Seed a valid variant set (a container plus members, each a component) into
   Main before the branch exists. `members` is a vector of
   `[comp-id main-id variant-properties]`. Returns the container id, which is
   also the shared `:variant-id`."
  [profile file container-name members]
  (let [file-id      (:id file)
        container-id (uuid/next)]
    (add-variant-container! profile file-id container-id container-name)
    (doseq [[comp-id main-id props] members]
      (add-variant-member! profile file-id container-id comp-id main-id
                           container-id props container-name))
    container-id))

;; ---------------------------------------------------------------------------
;; Fixture: an Organization Project with protected Main, one branch, a
;; requester (Project owner) and an independent reviewer.
;; ---------------------------------------------------------------------------

(defn- fixture
  "An Organization Project with a protected Main and one branch. `prepare`,
   when given, runs against the Main File before the lineage exists, so a test
   can seed a component that direct edits can no longer produce once Main is
   protected."
  ([] (fixture nil))
  ([prepare]
   (let [owner    (th/create-profile* 1 {:is-active true})
         reviewer (th/create-profile* 2 {:is-active true})
         {:keys [org project team-id]} (create-org-project! owner)
         file     (create-file! owner (:id project) "main")
         _        (when prepare (prepare owner file))
         branch   (:result (create-branch! owner (:id file) "feature"))]
     (grant-project! (:id project) (:id reviewer) "project-owner")
     {:owner owner :reviewer reviewer :org org :project project
      :team-id team-id :file file :branch branch})))

(defn- component-entries
  [prev]
  (filter #(= "component" (:scope %)) (:changes prev)))

;; ---------------------------------------------------------------------------
;; Component added on the branch
;; ---------------------------------------------------------------------------

(t/deftest component-added-previews-as-source-only
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]} (fixture)]
    (add-frame-change! owner (:branch-file-id branch) root-id "Card")
    (add-component-change! owner (:branch-file-id branch) comp-id root-id "Card")
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      ;; Stage B: a source-only component add no longer keeps the opaque
      ;; `:components` entry, so approval and merge can proceed.
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
      (t/is (not (some #(= :components (:key %)) (:changes prev)))
            (pr-str (:changes prev)))

      ;; The per-component entry is present and classifies the add.
      (t/is (some? entry) (pr-str (:changes prev)))
      (t/is (= comp-id (:asset-id entry)))
      (t/is (= "source-only" (:kind entry)))
      (t/is (= "added" (:op entry)))
      (t/is (= [:C1 :C2 :C3 :C4 :C5] (:invariants entry)))
      (t/is (vector? (:object-changes entry))))))

(t/deftest conflicting-component-add-keeps-merge-fail-closed
  ;; A source add whose target already holds a live component with the same
  ;; id is a conflict, so the preview keeps the merge unappliable. The
  ;; per-component `conflict` entry is the authoritative classification and the
  ;; opaque `:components` entry is superseded (a conflict must not be hidden
  ;; behind the opaque file entry).
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        root2-id (uuid/next)
        {:keys [owner file branch]} (fixture)
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    (add-frame-change! owner (:branch-file-id branch) root-id "Card")
    (add-component-change! owner (:branch-file-id branch) comp-id root-id "Card")
    (add-frame-change! owner (:branch-file-id sibling) root2-id "Card B")
    (add-component-change! owner (:branch-file-id sibling) comp-id root2-id "Card B")
    (let [prev  (:result (preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (pos? (get-in prev [:summary :conflict] 0)) (pr-str prev))
      (t/is (not (some #(= :components (:key %)) (:changes prev)))
            (pr-str (:changes prev)))
      (t/is (some? entry) (pr-str (:changes prev)))
      (t/is (= "conflict" (:kind entry))))))

;; ---------------------------------------------------------------------------
;; Component edited on the branch
;; ---------------------------------------------------------------------------

(t/deftest component-edited-previews-as-source-only
  (let [comp-id  (uuid/next)
        root-id  (uuid/next)
        child-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))]
    ;; A real content edit: a new child inside the main-instance frame.
    (add-child-change! owner (:branch-file-id branch) root-id child-id "Label")
    ;; Rename the component and its root together, keeping the source valid.
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-id :name "Button primary"}
                   {:type :mod-obj
                    :id root-id
                    :page-id (page-ID (:branch-file-id branch))
                    :operations [{:type :set :attr :name :val "Button primary"}]}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (t/is (some? entry) (pr-str (:changes prev)))
      (t/is (= comp-id (:asset-id entry)))
      (t/is (= "source-only" (:kind entry)))
      (t/is (= "modified" (:op entry)))
      (t/is (some #{:name} (:changed-keys entry)))
      ;; The subtree edit surfaces as a nested object change for the child.
      (t/is (some #(= child-id (:object-id %)) (:object-changes entry))
            (pr-str (:object-changes entry))))))

;; ---------------------------------------------------------------------------
;; Component deleted on the branch
;; ---------------------------------------------------------------------------

(t/deftest component-deleted-previews-as-source-only
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :del-component :id comp-id}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (t/is (some? entry) (pr-str (:changes prev)))
      (t/is (= comp-id (:asset-id entry)))
      (t/is (= "source-only" (:kind entry)))
      (t/is (= "deleted" (:op entry))))))

;; ---------------------------------------------------------------------------
;; `:modified-at` is bookkeeping, not content
;; ---------------------------------------------------------------------------

(t/deftest modified-at-alone-is-not-a-component-change
  ;; A component whose `:modified-at` differs between the branches but whose
  ;; content is identical must not be reported as a component change.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))
        base    (-> (file-data (:branch-file-id branch)) :components (get comp-id))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-id :name (:name base)}])
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      ;; No per-component entry, because `:modified-at` is ignored.
      (t/is (empty? (component-entries prev)) (pr-str (:changes prev))))))

(t/deftest modified-at-ignored-on-subtree-edit
  ;; When the component is renamed (a real content change), `:modified-at`
  ;; also moves. The entry must report the content keys, not `:modified-at`.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-id :name "Renamed"}])
    (let [entry (first (component-entries (:result (preview! owner (:id branch) (:id file)))))]
      (t/is (some? entry))
      (t/is (some #{:name} (:changed-keys entry)))
      (t/is (not (some #{:modified-at} (:changed-keys entry)))
            (pr-str (:changed-keys entry))))))

;; ---------------------------------------------------------------------------
;; Negative controls: no component change means no component entry
;; ---------------------------------------------------------------------------

(t/deftest no-component-change-yields-no-component-entry
  (let [{:keys [owner file branch]} (fixture)
        prev (:result (preview! owner (:id branch) (:id file)))]
    (t/is (= "ok" (:status prev)) (pr-str prev))
    (t/is (empty? (component-entries prev)) (pr-str (:changes prev)))
    (t/is (not (some #(= :components (:key %)) (:changes prev)))
          (pr-str (:changes prev)))))

(t/deftest color-change-alone-keeps-components-closed
  ;; A non-component change must not accidentally open the component path.
  (let [{:keys [owner file branch]} (fixture)]
    (update-file! owner (:branch-file-id branch)
                  [{:type :add-color
                    :color {:id (uuid/next) :name "accent" :color "#123123"}}])
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (empty? (component-entries prev)) (pr-str (:changes prev)))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev)))))

;; ---------------------------------------------------------------------------
;; Fail closed: an unsupported component still rejects approval
;; ---------------------------------------------------------------------------

(t/deftest unsupported-component-change-fails-closed-at-approval
  ;; A component whose main-instance root no longer resolves (C2) is
  ;; `unsupported`, so the preview keeps the merge closed and approval must
  ;; reject without advancing Main.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner reviewer file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))
        pid (page-ID (:branch-file-id branch))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :del-obj :page-id pid :id root-id :ignore-touched true}])
    (let [before (main-revn (:id file))
          review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (approve! reviewer (:id review) (:generation review))]
        (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out)))
      (t/is (= before (main-revn (:id file)))))))

;; ---------------------------------------------------------------------------
;; Invariant hazards force unsupported
;; ---------------------------------------------------------------------------

(t/deftest unresolvable-component-root-is-unsupported
  ;; A live component whose `:main-instance-id` no longer resolves on its page
  ;; breaks C2. The preview must still classify it as unsupported and keep
  ;; the merge closed.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))
        pid (page-ID (:branch-file-id branch))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :del-obj :page-id pid :id root-id :ignore-touched true}])
    (let [entry (first (component-entries (:result (preview! owner (:id branch) (:id file)))))]
      (t/is (some? entry))
      (t/is (= "unsupported" (:kind entry)))
      (t/is (some #{:C2} (:unsupported-keys entry)) (pr-str entry)))))

;; ---------------------------------------------------------------------------
;; Stage B: component apply
;; ---------------------------------------------------------------------------

(defn- object-in
  [file-id page-id object-id]
  (get-in (file-data file-id) [:pages-index page-id :objects object-id]))

(t/deftest added-component-previews-source-only-and-merges-into-sibling
  ;; The added component is the only change and it is independent of the
  ;; target, so the preview is appliable and a sibling merge applies it.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]} (fixture)
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    (add-frame-change! owner (:branch-file-id branch) root-id "Card")
    (add-component-change! owner (:branch-file-id branch) comp-id root-id "Card")
    (let [prev  (:result (preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      ;; Appliable: no unsupported/conflict and no opaque components entry.
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
      (t/is (not (some #(= :components (:key %)) (:changes prev)))
            (pr-str (:changes prev)))
      (t/is (some? entry) (pr-str (:changes prev)))
      (t/is (= "source-only" (:kind entry)))
      (t/is (= "added" (:op entry)))

      (let [out (:result (merge! owner prev))]
        (t/is (= "ok" (:status out)) (pr-str out))
        ;; The sibling now holds the component and its main-instance frame.
        (t/is (some? (component-of (:branch-file-id sibling) comp-id))
              (pr-str (component-of (:branch-file-id sibling) comp-id)))
        (t/is (= root-id (:main-instance-id (component-of (:branch-file-id sibling) comp-id))))
        (t/is (some? (object-in (:branch-file-id sibling) (page-ID (:branch-file-id sibling)) root-id)))))))

(t/deftest added-component-merges-into-main-via-approved-review
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch] :as fx} (fixture)]
    (add-frame-change! owner (:branch-file-id branch) root-id "Card")
    (add-component-change! owner (:branch-file-id branch) comp-id root-id "Card")
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (nil? (:error out)) (pr-str out))
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (some? (component-of (:id file) comp-id)))
      (t/is (= root-id (:main-instance-id (component-of (:id file) comp-id))))
      (t/is (some? (get-in (file-data (:id file))
                           [:pages-index (page-ID (:id file)) :objects root-id]))
            "the main-instance frame landed on Main"))))

(t/deftest edited-component-subtree-merges-into-main
  ;; A new child inside the main-instance frame is the only component change.
  (let [comp-id  (uuid/next)
        root-id  (uuid/next)
        child-id (uuid/next)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))]
    (add-child-change! owner (:branch-file-id branch) root-id child-id "Label")
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          entry (first (component-entries prev))]
      (t/is (= "source-only" (:kind entry)) (pr-str entry))
      (t/is (= "modified" (:op entry)) (pr-str entry))
      (t/is (some #(= child-id (:object-id %)) (:object-changes entry))
            (pr-str (:object-changes entry)))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))

      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        ;; Main's component now carries the new child subtree on its page.
        (t/is (some? (get-in (file-data (:id file))
                             [:pages-index (page-ID (:id file)) :objects child-id]))
              "the added child landed on Main's component page")))))

(t/deftest renamed-component-merges-and-keeps-main-instance-name
  ;; A source rename must also rename the main-instance root so C2 holds.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))]
    ;; Rename the component and its main instance together, the way the
    ;; editor does, so the source stays valid.
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-id :name "Button primary"}
                   {:type :mod-obj
                    :id root-id
                    :page-id (page-ID (:branch-file-id branch))
                    :operations [{:type :set :attr :name :val "Button primary"}]}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          entry (first (component-entries prev))]
      (t/is (= "source-only" (:kind entry)) (pr-str entry))
      (t/is (:main-name-changed? entry) (pr-str entry))
      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (= "Button primary" (:name (component-of (:id file) comp-id))))
        (t/is (= "Button primary"
                 (get-in (file-data (:id file))
                         [:pages-index (page-ID (:id file)) :objects root-id :name]))
              "the main-instance root name tracks path / name")))))

(t/deftest deleted-component-merges-as-soft-delete
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :del-component :id comp-id}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          entry (first (component-entries prev))]
      (t/is (= "source-only" (:kind entry)) (pr-str entry))
      (t/is (= "deleted" (:op entry)) (pr-str entry))
      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (true? (:deleted (component-of (:id file) comp-id)))
              "Main keeps the component row, soft deleted")
        ;; The subtree is stored on the component for a later restore (C1).
        (t/is (some? (get-in (component-of (:id file) comp-id) [:objects root-id])))
        ;; The main-instance frame leaves the page.
        (t/is (nil? (get-in (file-data (:id file))
                            [:pages-index (page-ID (:id file)) :objects root-id])))))))

(t/deftest delete-of-untouched-component-into-branch-when-target-edited-is-conflict
  ;; A source delete of a component the target changed is a conflict, so the
  ;; preview stays fail closed and nothing is applied.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        child-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    ;; Target edits the component subtree.
    (add-child-change! owner (:branch-file-id sibling) root-id child-id "X")
    ;; Source deletes the component.
    (update-file! owner (:branch-file-id branch)
                  [{:type :del-component :id comp-id}])
    (let [prev  (:result (preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (= "conflict" (:kind entry)) (pr-str entry))
      (t/is (contains? (:summary prev) :conflict) (pr-str prev))
      ;; Merge refuses a conflicted preview; the sibling is unchanged.
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out))
        (t/is (not (true? (:deleted (component-of (:branch-file-id sibling) comp-id)))))))))

(t/deftest concurrent-add-of-same-component-is-conflict
  ;; Both siblings add a component with the same id but different names.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        root2-id (uuid/next)
        {:keys [owner file branch]} (fixture)
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    (add-frame-change! owner (:branch-file-id branch) root-id "Card")
    (add-component-change! owner (:branch-file-id branch) comp-id root-id "Card")
    (add-frame-change! owner (:branch-file-id sibling) root2-id "Card B")
    (add-component-change! owner (:branch-file-id sibling) comp-id root2-id "Card B")
    (let [prev  (:result (preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (= "conflict" (:kind entry)) (pr-str entry))
      (t/is (contains? (:summary prev) :conflict) (pr-str prev)))))

;; ---------------------------------------------------------------------------
;; Stage C: variant components (invariant C4)
;;
;; These use `seed-variant-set!` / the variant helpers to build a *valid*
;; Penpot variant set, so the source branch itself passes validation and the
;; merge can apply the variant-carrying ops end to end.
;; ---------------------------------------------------------------------------

(t/deftest variant-member-property-edit-merges-into-main
  ;; A valid variant set is seeded in Main; the branch changes one member's
  ;; `:variant-properties` (and its main shape's `:variant-name`/name so the
  ;; source stays valid). The preview is source-only and the merge applies the
  ;; new properties through `:mod-component`.
  (let [comp-a (uuid/next) main-a (uuid/next)
        comp-b (uuid/next) main-b (uuid/next)
        props-a         [{:name "property-1" :value "Small"}]
        props-a-changed [{:name "property-1" :value "Tiny"}]
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (seed-variant-set! owner file "Button"
                                      [[comp-a main-a props-a]
                                       [comp-b main-b [{:name "property-1" :value "Large"}]]])))
        vid (get-in (file-data (:branch-file-id branch)) [:components comp-a :variant-id])]
    ;; Change member A's variant properties and keep its main valid:
    ;; `:variant-name` becomes "Tiny" (the joined values). A `:mod-component`
    ;; carries the whole variant metadata, because the native op clears any
    ;; component field the change omits (an absent `:variant-id` would wipe
    ;; it), exactly as the editor sends it.
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-a
                    :name "Button" :path "" :variant-id vid
                    :variant-properties props-a-changed}
                   {:type :mod-obj
                    :id main-a
                    :page-id (page-ID (:branch-file-id branch))
                    :operations [{:type :set :attr :variant-name :val "Tiny"}]}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          entry (first (filter #(= comp-a (:asset-id %)) (component-entries prev)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some? entry) (pr-str prev))
      (t/is (= "source-only" (:kind entry)) (pr-str entry))
      (t/is (some #{:variant-properties} (:changed-keys entry)) (pr-str entry))
      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (nil? (:error out)) (pr-str out))
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (= props-a-changed (:variant-properties (component-of (:id file) comp-a)))
              (pr-str (component-of (:id file) comp-a)))))))

(t/deftest two-variant-members-add-and-merge-as-a-unit
  ;; A whole valid variant set (container + two members) is added on the
  ;; branch and both members apply into a sibling, so the target holds a
  ;; consistent set sharing one `:variant-id` (C4).
  (let [container (uuid/next)
        comp-a (uuid/next) main-a (uuid/next)
        comp-b (uuid/next) main-b (uuid/next)
        props-a [{:name "property-1" :value "Small"}]
        props-b [{:name "property-1" :value "Large"}]
        {:keys [owner file branch]} (fixture)
        sibling (:result (create-branch! owner (:id file) "sibling"))
        bfid    (:branch-file-id branch)]
    (add-variant-container! owner bfid container "Button")
    (add-variant-member! owner bfid container comp-a main-a container props-a "Button")
    (add-variant-member! owner bfid container comp-b main-b container props-b "Button")
    (let [prev    (:result (preview! owner (:id branch) (:id sibling)))
          entries (component-entries prev)]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 2 (count entries)) (pr-str entries))
      (t/is (every? #(= "source-only" (:kind %)) entries) (pr-str entries))
      (let [out (:result (merge! owner prev))]
        (t/is (= "ok" (:status out)) (pr-str out))
        (let [sfid (:branch-file-id sibling)
              a    (component-of sfid comp-a)
              b    (component-of sfid comp-b)]
          (t/is (= container (:variant-id a)) (pr-str a))
          (t/is (= container (:variant-id b)) (pr-str b))
          (t/is (= props-a (:variant-properties a)) (pr-str a))
          (t/is (= props-b (:variant-properties b)) (pr-str b)))))))

(t/deftest conflicting-variant-member-blocks-whole-set
  ;; The target edits one variant member; the source edits the *other* member
  ;; and deletes the first (a conflict). C4: the whole set is `conflict`, so
  ;; the otherwise-clean member is promoted to conflict and nothing applies.
  (let [comp-a (uuid/next) main-a (uuid/next)
        comp-b (uuid/next) main-b (uuid/next)
        child-a (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (seed-variant-set! owner file "Button"
                                      [[comp-a main-a [{:name "property-1" :value "Small"}]]
                                       [comp-b main-b [{:name "property-1" :value "Large"}]]])))
        sibling (:result (create-branch! owner (:id file) "sibling"))
        vid     (get-in (file-data (:branch-file-id branch)) [:components comp-b :variant-id])]
    ;; Target edits member A's subtree.
    (add-child-change! owner (:branch-file-id sibling) main-a child-a "X")
    ;; Source edits member B (valid: its main name is unchanged). The
    ;; `:mod-component` carries the full variant metadata so `:variant-id`
    ;; is not cleared.
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-b
                    :name "Button" :path "" :variant-id vid
                    :variant-properties [{:name "property-1" :value "Huge"}]}
                   {:type :mod-obj
                    :id main-b
                    :page-id (page-ID (:branch-file-id branch))
                    :operations [{:type :set :attr :variant-name :val "Huge"}]}])
    ;; ...and deletes member A (source deletes what the target edited).
    (update-file! owner (:branch-file-id branch)
                  [{:type :del-component :id comp-a}])
    (let [prev    (:result (preview! owner (:id branch) (:id sibling)))
          by-id   (into {} (map (juxt :asset-id identity)) (component-entries prev))]
      (t/is (= "conflict" (:kind (by-id comp-a))) (pr-str by-id))
      ;; The otherwise-clean member B is promoted to conflict by C4.
      (t/is (= "conflict" (:kind (by-id comp-b))) (pr-str by-id))
      (t/is (contains? (:summary prev) :conflict) (pr-str prev))
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out))))))

;; ---------------------------------------------------------------------------
;; ---------------------------------------------------------------------------
;; Stages D-E: token identity classification and apply
;;
;; The preview decomposes `:tokens-lib` and `:tokens-status` by identity
;; (`set-id`, `(set-id, token-id)`, `theme-id`) and emits `scope "token-set"`,
;; `"token"`, `"token-theme"` and `"tokens-status"` entries. A source-only entry
;; is applyable (keeps `:source-only`) when the whole set of source-only token
;; changes keeps invariants D1-D3; otherwise every source-only entry becomes
;; `:unsupported` with a `:reason`, and approval/merge fails closed.
;; `:tokens-source` (library linkage) and structural set ops stay opaque.
;; ---------------------------------------------------------------------------

(defn- token-entries
  [prev]
  (filter #(contains? #{"token-set" "token" "token-theme" "tokens-status"}
                      (:scope %))
          (:changes prev)))

(defn- entries-by-scope
  [prev scope]
  (filter #(= scope (:scope %)) (token-entries prev)))

(defn- no-opaque-token-entries?
  [prev]
  (not-any? #(and (= "file" (:scope %))
                  (contains? #{:tokens-lib :tokens-status} (:key %)))
            (:changes prev)))

(defn- seed-tokens-lib!
  "Seed a tokens library with one set holding two tokens and one source theme
   into Main before the branch exists."
  [profile file]
  (let [set-id   (uuid/next)
        token-a  (uuid/next)
        token-b  (uuid/next)
        theme-id (uuid/next)
        lib      (-> (ctob/make-tokens-lib)
                     (ctob/add-set (ctob/make-token-set :id set-id :name "core"))
                     (ctob/add-token set-id (ctob/make-token
                                             :id token-a :name "color.a"
                                             :type :color :value "#111111"))
                     (ctob/add-token set-id (ctob/make-token
                                             :id token-b :name "color.b"
                                             :type :color :value "#222222"))
                     (ctob/add-theme (ctob/make-token-theme
                                      :id theme-id :name "dark" :group "themes"
                                      :sets #{"core"})))]
    (update-file! profile (:id file)
                  [{:type :set-tokens-lib :tokens-lib lib}])
    {:set-id set-id :token-a token-a :token-b token-b :theme-id theme-id}))

(defn- tokens-lib-of
  [file-id]
  (:tokens-lib (file-data file-id)))

(defn- token-value-of
  [file-id set-id token-id]
  (some-> (tokens-lib-of file-id)
          (ctob/get-token set-id token-id)
          :value))

;; ---------------------------------------------------------------------------
;; Preview classification (Stage D): a safe source-only change stays appliable
;; ---------------------------------------------------------------------------

(t/deftest token-edit-previews-as-source-only-and-no-opaque-library
  ;; The source edits one token's value. The preview itemizes it as a
  ;; `scope "token"` entry for that `(set-id, token-id)`, keeps it applyable and
  ;; drops the opaque `:tokens-lib` / `:tokens-status` file entries.
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-a]} @ids]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-a
                    :attrs {:id token-a :name "color.a" :type :color
                            :value "#999999"}}])
    (let [prev     (:result (preview! owner (:id branch) (:id file)))
          toks     (entries-by-scope prev "token")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 1 (count toks)) (pr-str toks))
      (t/is (= set-id (:set-id (first toks))) (pr-str toks))
      (t/is (= token-a (:token-id (first toks))) (pr-str toks))
      (t/is (= "source-only" (:kind (first toks))) (pr-str toks))
      (t/is (= "modified" (:op (first toks))) (pr-str toks))
      (t/is (no-opaque-token-entries? prev) (pr-str (:changes prev)))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev)))))

(t/deftest token-set-rename-previews-as-source-only
  ;; A source rename of a set (same id, new name) is an applyable set modify.
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id]} @ids
        lib (tokens-lib-of (:branch-file-id branch))
        existing (ctob/get-set lib set-id)]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token-set :id set-id
                    :attrs {:id set-id :name "core-renamed"
                            :tokens (:tokens (datafy existing))}}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          sets  (entries-by-scope prev "token-set")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 1 (count sets)) (pr-str sets))
      (t/is (= set-id (:set-id (first sets))) (pr-str sets))
      (t/is (= "source-only" (:kind (first sets))) (pr-str sets)))))

(t/deftest token-delete-previews-as-source-only
  ;; Deleting a token nothing references is an applyable token delete.
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-b]} @ids]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-b :attrs nil}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          toks  (entries-by-scope prev "token")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 1 (count toks)) (pr-str toks))
      (t/is (= token-b (:token-id (first toks))) (pr-str toks))
      (t/is (= "source-only" (:kind (first toks))) (pr-str toks))
      (t/is (= "deleted" (:op (first toks))) (pr-str toks)))))

(t/deftest token-set-add-previews-as-source-only
  ;; Adding a whole new set and a token in it itemizes both; both are applyable.
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        new-set (uuid/next)
        new-tok (uuid/next)]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token-set :id new-set
                    :attrs {:id new-set :name "extra"}}
                   {:type :set-token :set-id new-set :token-id new-tok
                    :attrs {:id new-tok :name "color.c" :type :color
                            :value "#333333"}}])
    (let [prev  (:result (preview! owner (:id branch) (:id file)))
          sets  (entries-by-scope prev "token-set")
          toks  (entries-by-scope prev "token")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some #(= new-set (:set-id %)) sets) (pr-str sets))
      (t/is (some #(= new-tok (:token-id %)) toks) (pr-str toks))
      (t/is (every? #(= "source-only" (:kind %)) (concat sets toks))
            (pr-str (concat sets toks))))))

(t/deftest token-theme-edit-previews-as-source-only
  ;; A source change to a theme's enabled sets is an applyable theme modify. The
  ;; hidden theme is structural and never appears as content.
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [theme-id]} @ids]
    ;; The seeded theme enables #{"core"}. Add a real second set, then enable
    ;; it on the theme so the theme change references a set that exists (an
    ;; edit that enables a missing set is, by design, fail closed).
    (let [extra-set (uuid/next)]
      (update-file! owner (:branch-file-id branch)
                    [{:type :set-token-set :id extra-set
                      :attrs {:id extra-set :name "extra"}}
                     {:type :set-token-theme :id theme-id
                      :attrs {:id theme-id :name "dark" :group "themes"
                              :sets #{"core" "extra"}}}]))
    (let [prev   (:result (preview! owner (:id branch) (:id file)))
          themes (entries-by-scope prev "token-theme")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 1 (count themes)) (pr-str themes))
      (t/is (= theme-id (:theme-id (first themes))) (pr-str themes))
      (t/is (= "source-only" (:kind (first themes))) (pr-str themes)))))

(t/deftest tokens-status-change-previews-as-source-only
  ;; A status activation change is a single applyable tokens-status entry.
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id theme-id]} @ids]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-tokens-status
                    :theme-ids #{theme-id} :set-ids #{set-id}}])
    (let [prev   (:result (preview! owner (:id branch) (:id file)))
          status (entries-by-scope prev "tokens-status")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 1 (count status)) (pr-str status))
      (t/is (= "source-only" (:kind (first status))) (pr-str status))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev)))))

(t/deftest tokens-source-change-stays-fail-closed
  ;; A change to `:tokens-source` (library linkage) is not decomposed; the
  ;; opaque file entry stays and approval fails closed.
  (let [{:keys [owner reviewer file project branch]} (fixture)
        ;; A real, distinct file id, so `set-tokens-source` records a linkage
        ;; instead of clearing its own source.
        library-id (uuid/next)
        library    (th/create-file* 1 {:id library-id
                                       :profile-id (:id owner)
                                       :project-id (:id project)
                                       :name "library"})
        bfid       (:branch-file-id branch)]
    (t/is (= library-id (:id library)))
    (let [out (update-file! owner bfid
                            [{:type :set-tokens-source :file-id bfid
                              :library-id library-id}])]
      (t/is (nil? (:error out)) (pr-str out)))
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some #(and (= "file" (:scope %)) (= :tokens-source (:key %)))
                  (:changes prev))
            (pr-str (:changes prev)))
      (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
      (let [review (:result (create-review! owner (:id branch) (:id file)))]
        (assign-reviewer! owner (:id review) (:email reviewer))
        (let [out (approve! reviewer (:id review) (:generation review))]
          (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out)))))))

;; ---------------------------------------------------------------------------
;; Apply (Stage E): appliable token changes land on the target
;; ---------------------------------------------------------------------------

(t/deftest token-value-edit-merges-into-sibling
  ;; A token value edit is the only change, so a sibling merge applies it.
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-a]} @ids
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-a
                    :attrs {:id token-a :name "color.a" :type :color
                            :value "#abcdef"}}])
    (let [prev (:result (preview! owner (:id branch) (:id sibling)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (let [out (:result (merge! owner prev))]
        (t/is (= "ok" (:status out)) (pr-str out))
        (t/is (= "#abcdef" (token-value-of (:branch-file-id sibling) set-id token-a))
              "the edited value landed on the sibling")))))

(t/deftest token-value-edit-merges-into-main-via-approved-review
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-a]} @ids]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-a
                    :attrs {:id token-a :name "color.a" :type :color
                            :value "#00ff00"}}])
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (nil? (:error out)) (pr-str out))
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (= "#00ff00" (token-value-of (:id file) set-id token-a))
            "the edited value landed on Main"))))

(t/deftest token-added-and-deleted-merge
  ;; Adding a token and deleting another apply in the same batch.
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-b]} @ids
        token-c (uuid/next)]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-c
                    :attrs {:id token-c :name "color.c" :type :color
                            :value "#333333"}}
                   {:type :set-token :set-id set-id :token-id token-b :attrs nil}])
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (= "#333333" (token-value-of (:id file) set-id token-c))
            "the added token landed")
      (t/is (nil? (token-value-of (:id file) set-id token-b))
            "the deleted token is gone"))))

(t/deftest token-set-add-merges-with-its-token
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        new-set (uuid/next)
        new-tok (uuid/next)]
    (t/is @ids)
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token-set :id new-set
                    :attrs {:id new-set :name "brand"}}
                   {:type :set-token :set-id new-set :token-id new-tok
                    :attrs {:id new-tok :name "brand.primary" :type :color
                            :value "#123456"}}])
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (= "#123456" (token-value-of (:id file) new-set new-tok))
            "the new set and its token landed on Main"))))

(t/deftest token-set-rename-merges
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id]} @ids
        lib (tokens-lib-of (:branch-file-id branch))
        existing (ctob/get-set lib set-id)]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token-set :id set-id
                    :attrs {:id set-id :name "core-renamed"
                            :tokens (:tokens (datafy existing))}}])
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      ;; `TokenSet` is a deftype without `ILookup`, so read the name through
      ;; `datafy` rather than a keyword lookup.
      (t/is (= "core-renamed"
               (some-> (tokens-lib-of (:id file))
                       (ctob/get-set set-id)
                       datafy
                       :name))
            "the set name landed on Main"))))

(t/deftest token-theme-edit-merges
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [theme-id]} @ids]
    ;; Add a real set, then enable it on the theme (see the preview test above).
    (let [extra-set (uuid/next)]
      (update-file! owner (:branch-file-id branch)
                    [{:type :set-token-set :id extra-set
                      :attrs {:id extra-set :name "extra"}}
                     {:type :set-token-theme :id theme-id
                      :attrs {:id theme-id :name "dark" :group "themes"
                              :sets #{"core" "extra"}}}]))
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (= #{"core" "extra"}
               (some-> (tokens-lib-of (:id file)) (ctob/get-theme theme-id) :sets))
            "the theme's enabled sets landed on Main"))))

(t/deftest tokens-status-change-merges
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id theme-id]} @ids]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-tokens-status
                    :theme-ids #{theme-id} :set-ids #{set-id}}])
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (let [status (:tokens-status (file-data (:id file)))]
        (t/is (= #{theme-id} (ctos/get-active-theme-ids status)))
        (t/is (= #{set-id} (ctos/get-active-set-ids status)))))))

;; ---------------------------------------------------------------------------
;; Invariant violations fail closed (D1-D3)
;;
;; Each case builds a *target* branch that carries the conflicting state, then
;; previews a source branch that edits only the item that would dangle.
;; ---------------------------------------------------------------------------

(defn- make-target-reference!
  "Land color.b -> {color.a} on Main by adding it on a throwaway branch and
   merging that branch into Main through an approved review. Main becomes the
   fetch/push target, so a later Main-target preview sees the reference."
  [{:keys [branch] :as fx} set-id token-b]
  (let [{:keys [owner]} fx]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-b
                    :attrs {:id token-b :name "color.b" :type :color
                            :value "{color.a}"}}])
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out)))))

(t/deftest token-rename-breaking-main-reference-is-closed
  ;; D1: Main holds color.b -> {color.a}. The source renames color.a while
  ;; leaving color.b untouched, so the merge would leave color.b dangling.
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-a token-b]} @ids]
    ;; Seed the reference on Main, then have the source rename color.a only.
    (make-target-reference! fx set-id token-b)
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-a
                    :attrs {:id token-a :name "color.alpha" :type :color
                            :value "#111111"}}])
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (contains? (:summary prev) :unsupported) (pr-str prev))
      (let [tok (first (entries-by-scope prev "token"))]
        (t/is (= "unsupported" (:kind tok)) (pr-str tok))
        (t/is (= :d1-token-reference (:reason tok)) (pr-str tok)))
      ;; A merge carrying the unsupported entry is rejected.
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out))))))

(defn- make-target-theme!
  "Add a second source theme to Main (enabling `target-set-name`) by editing it
   on a separate throwaway branch and merging that branch into Main through an
   approved review. The feature branch is never touched, so the extra theme
   lives only on Main and a later Main-target preview treats it as untouched
   target state."
  [{:keys [owner reviewer file] :as fx} theme-id target-set-name]
  (let [extra  (:result (create-branch! owner (:id file) "extra-theme"))
        _      (t/is (nil? (:error extra)) (pr-str extra))
        _      (update-file! owner (:branch-file-id extra)
                             [{:type :set-token-theme
                               :id theme-id
                               :attrs {:id theme-id :name "extra"
                                       :group "themes"
                                       :sets #{target-set-name}}}])
        review (:result (create-review! owner (:id extra) (:id file)))
        _      (t/is (nil? (:error review)) (pr-str review))
        _      (assign-reviewer! owner (:id review) (:email reviewer))
        _      (t/is (nil? (:error (:result
                                    (approve! reviewer (:id review)
                                              (:generation review))))))
        out    (execute-merge! owner (:id review) (:generation review))]
    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))))

(t/deftest token-delete-enabling-theme-is-closed
  ;; D2: Main holds a theme (only on Main) that enables set 'core'. The source
  ;; deletes the set without touching that theme, so the merge would leave the
  ;; theme referencing a missing set. Deleting a set disables it only in the
  ;; *source* library's themes, so Main's target-only theme stays untouched and
  ;; D2 fires.
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id]} @ids
        extra-theme (uuid/next)]
    ;; Land a second theme on Main that enables "core", then rewind the branch
    ;; so the source does not carry it.
    (make-target-theme! fx extra-theme "core")
    ;; The source deletes the set; Main's extra theme is untouched.
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token-set :id set-id :attrs nil}])
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (contains? (:summary prev) :unsupported) (pr-str prev))
      (let [set-entry (first (entries-by-scope prev "token-set"))]
        (t/is (= "unsupported" (:kind set-entry)) (pr-str set-entry))
        (t/is (= :d2-set-reference (:reason set-entry)) (pr-str set-entry))))))

(t/deftest token-delete-active-theme-is-closed
  ;; D3: Main marks the theme active in tokens-status. The source deletes the
  ;; theme without changing the status, so the status would reference a missing
  ;; theme id. Deleting a theme does not trip D2, so D3 is the failing check.
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [theme-id]} @ids]
    ;; Activate the theme on Main via an approved review, then delete it on the
    ;; source branch without a status edit.
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-tokens-status
                    :theme-ids #{theme-id} :set-ids #{}}])
    (let [review (approved-review! fx)
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out)))
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token-theme :id theme-id :attrs nil}])
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (contains? (:summary prev) :unsupported) (pr-str prev))
      (let [theme-entries (entries-by-scope prev "token-theme")
            theme-entry   (first theme-entries)]
        (t/is (= 1 (count theme-entries)) (pr-str theme-entries))
        (t/is (= "unsupported" (:kind theme-entry)) (pr-str theme-entry))
        (t/is (= :d3-theme-status (:reason theme-entry)) (pr-str theme-entry))))))

(t/deftest token-rename-touching-referencing-token-is-allowed
  ;; When the merge also edits the referencing token, the rename is allowed: both
  ;; tokens are source-only, so D1 excludes the touched referencer.
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-a token-b]} @ids]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-b
                    :attrs {:id token-b :name "color.ref" :type :color
                            :value "{color.a}"}}
                   {:type :set-token :set-id set-id :token-id token-a
                    :attrs {:id token-a :name "color.a" :type :color
                            :value "#111111"}}])
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (t/is (every? #(= "source-only" (:kind %)) (entries-by-scope prev "token"))
            (pr-str (entries-by-scope prev "token")))
      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))))))

;; ---------------------------------------------------------------------------
;; Stage F: the remaining conflict-matrix rows as executable tests
;;
;; Each test pins one row of the P0-018B0 conflict matrix (companion doc
;; `P0-018B0-FIXTURES-AND-CONFLICT-MATRIX.md`) to the classification the
;; implementation actually produces. Rows already exercised by an earlier test
;; are not repeated here; the handover note maps every row to its test.
;; ---------------------------------------------------------------------------

;; C-05: the source edits field `:name` while the target edits a different
;; field (`:path`). The two edits are independent, so both must survive the
;; merge: the effective component is `:name "Button source"` (source) with
;; `:path "group"` (target). The preview is appliable (no conflict/unsupported),
;; and the merge folds the target-only `:path` into the effective root name.
(t/deftest component-field-a-and-field-b-both-kept
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    ;; Source renames the component (and its root, keeping it valid).
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-id :name "Button source"
                    :path ""}
                   {:type :mod-obj
                    :id root-id
                    :page-id (page-ID (:branch-file-id branch))
                    :operations [{:type :set :attr :name :val "Button source"}]}])
    ;; Target changes only the component path (a different field).
    (update-file! owner (:branch-file-id sibling)
                  [{:type :mod-component :id comp-id :name "Button"
                    :path "group"}])
    (let [prev  (:result (preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some? entry) (pr-str prev))
      (t/is (= "source-only" (:kind entry)) (pr-str entry))
      (t/is (some #{:name} (:changed-keys entry)) (pr-str entry))
      (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      ;; Merge into the sibling: both independent edits survive.
      (let [out  (:result (merge! owner prev))
            sfid (:branch-file-id sibling)
            comp (component-of sfid comp-id)
            root (object-in sfid (page-ID sfid) root-id)]
        (t/is (= "ok" (:status out)) (pr-str out))
        ;; Source-side rename kept AND target-side path kept.
        (t/is (= "Button source" (:name comp)) (pr-str comp))
        (t/is (= "group" (:path comp)) (pr-str comp))
        ;; C2: the main-instance root tracks the effective path and name.
        (t/is (= "group / Button source" (:name root)) (pr-str root))))))

;; C-06: both sides edit the same field (`:name`) to different values. This is
;; an incompatible edit to the same data, so the component is a `conflict` (not
;; an opaque `unsupported`). The preview stays fail closed: a merge refuses.
(t/deftest component-same-field-both-sides-is-conflict
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]}
        (fixture (fn [owner file] (seed-component! owner file comp-id root-id)))
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :mod-component :id comp-id :name "Button A" :path ""}
                   {:type :mod-obj
                    :id root-id
                    :page-id (page-ID (:branch-file-id branch))
                    :operations [{:type :set :attr :name :val "Button A"}]}])
    (update-file! owner (:branch-file-id sibling)
                  [{:type :mod-component :id comp-id :name "Button B" :path ""}
                   {:type :mod-obj
                    :id root-id
                    :page-id (page-ID (:branch-file-id sibling))
                    :operations [{:type :set :attr :name :val "Button B"}]}])
    (let [prev  (:result (preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some? entry) (pr-str prev))
      (t/is (= "conflict" (:kind entry)) (pr-str entry))
      (t/is (contains? (:summary prev) :conflict) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out))))))

;; C-08: an added subtree whose `:shape-ref` points outside the component
;; breaks invariant C5, so the change is `unsupported` and approval fails.
(t/deftest component-add-with-dangling-shape-ref-is-unsupported
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        child-id (uuid/next)
        {:keys [owner reviewer file branch]} (fixture)]
    (add-frame-change! owner (:branch-file-id branch) root-id "Card")
    (add-component-change! owner (:branch-file-id branch) comp-id root-id "Card")
    ;; A child whose shape-ref names a shape that is not in the component.
    (update-file! owner (:branch-file-id branch)
                  [{:type :add-obj
                    :page-id (page-ID (:branch-file-id branch))
                    :id child-id
                    :frame-id root-id
                    :parent-id root-id
                    :obj (assoc (cts/setup-shape {:id child-id :type :rect
                                                  :name "Label"
                                                  :x 0 :y 0 :width 10 :height 10
                                                  :frame-id root-id :parent-id root-id})
                                :shape-ref (uuid/next))}])
    (let [entry (first (component-entries
                        (:result (preview! owner (:id branch) (:id file)))))]
      (t/is (some? entry) "the added component is itemized")
      (t/is (= "unsupported" (:kind entry)) (pr-str entry))
      (t/is (some #{:C5} (:unsupported-keys entry)) (pr-str entry))
      (let [review (:result (create-review! owner (:id branch) (:id file)))]
        (assign-reviewer! owner (:id review) (:email reviewer))
        (let [out (approve! reviewer (:id review) (:generation review))]
          (t/is (th/ex-of-code? (:error out) :review-preview-unsupported)
                (pr-str out)))))))

;; C-14: deleting one variant member while the other members' instances stay.
;; C4 keeps a variant set whole, so a delete of one member by the source is a
;; source-only soft delete; the sibling members are untouched. (The pre-merge
;; matrix speculated `unsupported`; the implementation applies the soft delete
;; because a soft delete only stows the member's own subtree and leaves its
;; siblings and their existing instances intact.)
(t/deftest delete-variant-member-is-source-only-soft-delete
  (let [comp-a (uuid/next) main-a (uuid/next)
        comp-b (uuid/next) main-b (uuid/next)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (seed-variant-set! owner file "Button"
                                      [[comp-a main-a [{:name "property-1" :value "Small"}]]
                                       [comp-b main-b [{:name "property-1" :value "Large"}]]])))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :del-component :id comp-a}])
    (let [prev    (:result (preview! owner (:id branch) (:id file)))
          entries (component-entries prev)
          entry   (first (filter #(= comp-a (:asset-id %)) entries))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some? entry) (pr-str prev))
      (t/is (= "source-only" (:kind entry)) (pr-str entry))
      (t/is (= "deleted" (:op entry)) (pr-str entry))
      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (true? (:deleted (component-of (:id file) comp-a)))
              "the deleted member is soft deleted on Main")
        (t/is (not (true? (:deleted (component-of (:id file) comp-b))))
              "the sibling member is untouched")))))

;; T-02: adding a token to an existing set is a `source-only` token add.
(t/deftest token-add-to-existing-set-merges
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id]} @ids
        new-tok (uuid/next)]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id new-tok
                    :attrs {:id new-tok :name "color.c" :type :color
                            :value "#334455"}}])
    (let [prev (:result (preview! owner (:id branch) (:id file)))
          toks (entries-by-scope prev "token")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 1 (count toks)) (pr-str toks))
      (t/is (= "source-only" (:kind (first toks))) (pr-str toks))
      (t/is (= "added" (:op (first toks))) (pr-str toks))
      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (= "#334455" (token-value-of (:id file) set-id new-tok))
              "the token landed on Main's existing set")))))

;; T-07: both sides edit the same token to different values. That is a
;; `conflict`; the preview stays fail closed.
(t/deftest token-same-token-edited-both-sides-is-conflict
  (let [ids (atom nil)
        {:keys [owner file branch]}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-a]} @ids
        sibling (:result (create-branch! owner (:id file) "sibling"))]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token :set-id set-id :token-id token-a
                    :attrs {:id token-a :name "color.a" :type :color
                            :value "#aaaaaa"}}])
    (update-file! owner (:branch-file-id sibling)
                  [{:type :set-token :set-id set-id :token-id token-a
                    :attrs {:id token-a :name "color.a" :type :color
                            :value "#bbbbbb"}}])
    (let [prev (:result (preview! owner (:id branch) (:id sibling)))
          toks (entries-by-scope prev "token")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= 1 (count toks)) (pr-str toks))
      (t/is (= "conflict" (:kind (first toks))) (pr-str toks))
      (t/is (contains? (:summary prev) :conflict) (pr-str prev))
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out))))))

;; T-08: the source adds a set and a theme that enables it. The theme names a
;; set the target does not have yet, but the merge also adds that set, so both
;; are `source-only` and apply together.
(t/deftest token-add-theme-naming-source-only-set-merges
  (let [{:keys [owner file branch] :as fx} (fixture)
        new-set   (uuid/next)
        new-theme (uuid/next)]
    (update-file! owner (:branch-file-id branch)
                  [{:type :set-token-set :id new-set
                    :attrs {:id new-set :name "brand"}}
                   {:type :set-token-theme :id new-theme
                    :attrs {:id new-theme :name "brand-theme" :group "themes"
                            :sets #{"brand"}}}])
    (let [prev   (:result (preview! owner (:id branch) (:id file)))
          sets   (entries-by-scope prev "token-set")
          themes (entries-by-scope prev "token-theme")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some #(= new-set (:set-id %)) sets) (pr-str sets))
      (t/is (some #(= new-theme (:theme-id %)) themes) (pr-str themes))
      (t/is (every? #(= "source-only" (:kind %)) (concat sets themes))
            (pr-str (concat sets themes)))
      (let [review (approved-review! fx)
            out    (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (some? (ctob/get-set (tokens-lib-of (:id file)) new-set))
              "the new set landed on Main")
        (t/is (= #{"brand"}
                 (some-> (tokens-lib-of (:id file)) (ctob/get-theme new-theme) :sets))
              "the new theme landed on Main")))))

;; ---------------------------------------------------------------------------
;; Atomicity (A5): no partial record on failure
;;
;; A failure anywhere after the persistence point rolls the whole merge back:
;; no ledger row, no Main revision bump, no merged content, and the review
;; stays approved so a retry can run. The injection mirrors the 018A
;; `failed-library-merge-leaves-main-unchanged` control: the real
;; `execute-merge!` runs first (writing through the transaction), then throws,
;; so only a correct transaction boundary keeps Main untouched.
;; ---------------------------------------------------------------------------

(defn- inject-late-failure
  "Run the merge, then throw after the native persistence point."
  [original]
  (fn [& args]
    (apply original args)
    (throw (ex-info "injected failure after native persistence" {}))))

(t/deftest failed-component-merge-leaves-main-unchanged
  (let [{:keys [owner file branch] :as fx} (fixture)
        comp-id (uuid/next)
        root-id (uuid/next)
        _       (add-frame-change! owner (:branch-file-id branch) root-id "Card")
        _       (add-component-change! owner (:branch-file-id branch)
                                       comp-id root-id "Card")
        review  (approved-review! fx)
        before  {:revn (main-revn (:id file))
                 :components (count (:components (file-data (:id file))))}
        original logos/execute-merge!]

    (t/is (nil? (component-of (:id file) comp-id))
          "the component is not on Main before the merge")

    (with-redefs [logos/execute-merge! (inject-late-failure original)]
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (some? (:error out)) (pr-str out))))

    (t/is (= before {:revn (main-revn (:id file))
                     :components (count (:components (file-data (:id file))))})
          "no revision bump and no component landed on Main")
    (t/is (nil? (component-of (:id file) comp-id)))
    (t/is (empty? (ledger-rows)) "no ledger row was persisted")
    (t/is (= "approved" (:status (review-row (:id review))))
          "the review stays approved for a retry")))

(t/deftest failed-token-merge-leaves-main-unchanged
  (let [ids (atom nil)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (reset! ids (seed-tokens-lib! owner file))))
        {:keys [set-id token-a]} @ids
        _       (update-file! owner (:branch-file-id branch)
                              [{:type :set-token :set-id set-id :token-id token-a
                                :attrs {:id token-a :name "color.a" :type :color
                                        :value "#a0b0c0"}}])
        review  (approved-review! fx)
        before  {:revn (main-revn (:id file))
                 :value (token-value-of (:id file) set-id token-a)
                 :sets (count (ctob/get-sets (tokens-lib-of (:id file))))}
        original logos/execute-merge!]

    (t/is (= "#111111" (token-value-of (:id file) set-id token-a))
          "the seeded Main value is in place before the merge")

    (with-redefs [logos/execute-merge! (inject-late-failure original)]
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (some? (:error out)) (pr-str out))))

    (t/is (= before {:revn (main-revn (:id file))
                     :value (token-value-of (:id file) set-id token-a)
                     :sets (count (ctob/get-sets (tokens-lib-of (:id file))))})
          "no revision bump and the token value is unchanged on Main")
    (t/is (= "#111111" (token-value-of (:id file) set-id token-a))
          "the edited value did not partially land on Main")
    (t/is (empty? (ledger-rows)) "no ledger row was persisted")
    (t/is (= "approved" (:status (review-row (:id review))))
          "the review stays approved for a retry")))
