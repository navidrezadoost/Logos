;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-native-library-merge-test
  "P0-018A native library-aware approved merge.

  Extends the approved Main merge (P0-013C) to native library content.
  Colors and typographies merge per asset through the same preview, approval
  and execution path; components stay fail-closed as unsupported, and a token
  change this merge cannot decompose (library linkage) stays fail-closed too.
  Every test exercises the only authorized Main write path:
  `merge-approved-logos-branch-review` against isolated PostgreSQL."
  (:require
   [app.binfile.common :as bfc]
   [app.common.features :as cfeat]
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.logos-branches :as logos]
   [backend-tests.helpers :as th]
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

(defn- exec! [sql & params]
  (db/exec! th/*pool* (into [sql] params)))

(defn- exec-one! [sql & params]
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
                                       :name (str "Lib Org " (uuid/next))}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name (str "Lib Project " (uuid/next))}))]
    {:org org :project project :team-id team-id}))

(defn- file-data
  [file-id]
  (:data (bfc/get-file th/*system* file-id :migrate? false :realize? true)))

(defn- main-colors
  [file-id]
  (:colors (file-data file-id)))

(defn- main-typographies
  [file-id]
  (:typographies (file-data file-id)))

(defn- main-typography
  [file-id typography-id]
  (get (main-typographies file-id) typography-id))

(defn- main-color
  [file-id color-id]
  (get (main-colors file-id) color-id))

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

(defn- make-color
  [id name hex]
  {:id id :name name :color hex})

(defn- make-typography
  [id name]
  {:id id
   :name name
   :font-id "sourcesanspro"
   :font-family "sourcesanspro"
   :font-variant-id "regular"
   :font-size "14"
   :font-weight "480"
   :font-style "normal"
   :line-height "1.2"
   :letter-spacing "0"
   :text-transform "none"})

(defn- add-color!
  [profile file-id color]
  (update-file! profile file-id [{:type :add-color :color color}]))

(defn- mod-color!
  [profile file-id color]
  (update-file! profile file-id [{:type :mod-color :color color}]))

(defn- del-color!
  [profile file-id color-id]
  (update-file! profile file-id [{:type :del-color :id color-id}]))

(defn- add-typography!
  [profile file-id typography]
  (update-file! profile file-id [{:type :add-typography :typography typography}]))

(defn- mod-typography!
  [profile file-id typography]
  (update-file! profile file-id [{:type :mod-typography :typography typography}]))

(defn- del-typography!
  [profile file-id typography-id]
  (update-file! profile file-id [{:type :del-typography :id typography-id}]))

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

(defn- execute-merge!
  [profile review-id generation]
  (th/command! {::th/type :merge-approved-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn- preview!
  [profile source-branch-id target-branch-id]
  (th/command! {::th/type :get-logos-branch-merge-preview
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(defn- review-row
  [review-id]
  (exec-one! "SELECT * FROM logos_branch_review WHERE id = ?" review-id))

(defn- ledger-rows
  []
  (exec! "SELECT * FROM logos_branch_merge"))

(defn- main-revn
  [file-id]
  (:revn (exec-one! "SELECT revn FROM file WHERE id = ?" file-id)))

(defn- fixture
  "An Organization Project with a protected Main, one branch, the requester
  (Project owner) and an independent reviewer with a direct owner grant.

  `prepare`, when given, runs against the Main File before the lineage
  exists, so a test can seed native Main library content that direct edits
  can no longer produce once Main is protected."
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

(defn- approved-review!
  [{:keys [owner reviewer file branch]}]
  (let [review (:result (create-review! owner (:id branch) (:id file)))]
    (t/is (nil? (:error review)) (pr-str review))
    (t/is (= "open" (:status review)))
    (assign-reviewer! owner (:id review) (:email reviewer))
    (let [approved (:result (approve! reviewer (:id review) (:generation review)))]
      (t/is (nil? (:error approved)) (pr-str approved))
      (t/is (= "approved" (:status approved)))
      approved)))

;; ---------------------------------------------------------------------------
;; Colours merge into Main
;; ---------------------------------------------------------------------------

(t/deftest added-color-merges-into-main
  (let [{:keys [owner file branch] :as fx} (fixture)
        color-id (uuid/next)
        color    (make-color color-id "brand" "#ff8800")
        _        (add-color! owner (:branch-file-id branch) color)
        review   (approved-review! fx)
        before   {:revn (main-revn (:id file))
                  :colors (main-colors (:id file))}
        out      (execute-merge! owner (:id review) (:generation review))]

    (t/is (nil? (:error out)) (pr-str out))
    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    (t/is (= (inc (:revn before)) (main-revn (:id file))))

    ;; Main now carries the reviewed colour and keeps its prior colours.
    (t/is (= color (select-keys (main-color (:id file) color-id)
                                [:id :name :color])))
    (t/is (nil? (get (:colors before) color-id)) "colour was absent from Main")
    (t/is (= (inc (count (:colors before))) (count (main-colors (:id file)))))))

(t/deftest added-typography-merges-into-main
  (let [{:keys [owner file branch] :as fx} (fixture)
        typo-id (uuid/next)
        typo    (make-typography typo-id "heading")
        _       (add-typography! owner (:branch-file-id branch) typo)
        review  (approved-review! fx)
        out     (execute-merge! owner (:id review) (:generation review))]

    (t/is (nil? (:error out)) (pr-str out))
    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    (t/is (= "heading" (:name (main-typography (:id file) typo-id))))
    (t/is (= (:font-family typo) (:font-family (main-typography (:id file) typo-id))))))

(t/deftest modified-color-merges-into-main
  (let [color-id (uuid/next)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (add-color! owner (:id file) (make-color color-id "accent" "#111111"))))
        _      (mod-color! owner (:branch-file-id branch)
                           (make-color color-id "accent" "#222222"))
        review (approved-review! fx)
        out    (execute-merge! owner (:id review) (:generation review))]

    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    (t/is (= "#222222" (:color (main-color (:id file) color-id))))))

(t/deftest deleted-color-merges-into-main
  (let [color-id (uuid/next)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (add-color! owner (:id file) (make-color color-id "obsolete" "#333333"))))
        _      (del-color! owner (:branch-file-id branch) color-id)
        review (approved-review! fx)
        out    (execute-merge! owner (:id review) (:generation review))]

    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    (t/is (nil? (main-color (:id file) color-id)))))

(t/deftest unrelated-library-assets-survive-the-merge
  (let [keep-id (uuid/next)
        drop-id (uuid/next)
        add-id  (uuid/next)
        {:keys [owner file branch] :as fx}
        (fixture (fn [owner file]
                   (add-color! owner (:id file) (make-color keep-id "keep" "#abcdef"))
                   (add-color! owner (:id file) (make-color drop-id "drop" "#012345"))))
        _      (del-color! owner (:branch-file-id branch) drop-id)
        _      (add-color! owner (:branch-file-id branch) (make-color add-id "add" "#fedcba"))
        review (approved-review! fx)
        out    (execute-merge! owner (:id review) (:generation review))]

    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    ;; The untouched colour is preserved, the deletion applied, the addition applied.
    (t/is (some? (main-color (:id file) keep-id)))
    (t/is (nil? (main-color (:id file) drop-id)))
    (t/is (= "add" (:name (main-color (:id file) add-id))))))

(t/deftest mixed-page-and-color-change-merges-together
  (let [color-id (uuid/next)
        {:keys [owner file branch] :as fx} (fixture)
        page-id  (-> (file-data (:branch-file-id branch)) :pages first)
        _        (add-color! owner (:branch-file-id branch) (make-color color-id "mix" "#0f0f0f"))
        _        (update-file! owner (:branch-file-id branch)
                               [{:type :mod-page :id page-id :name "renamed with color"}])
        review   (approved-review! fx)
        out      (execute-merge! owner (:id review) (:generation review))]

    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    (t/is (= "mix" (:name (main-color (:id file) color-id))))
    (t/is (= "renamed with color"
             (-> (file-data (:id file)) :pages-index (get page-id) :name)))))

;; ---------------------------------------------------------------------------
;; Conflicts and fail-closed boundaries
;; ---------------------------------------------------------------------------

(t/deftest competing-color-edit-is-a-conflict
  ;; A library asset only counts as a conflict when both sides diverge from
  ;; the shared base. Main is immutable outside merges, so the genuine
  ;; two-sided case is two sibling branches. The preview classification this
  ;; asserts is exactly what `check-preview-approvable!` turns into
  ;; `:review-preview-conflict`, so the approval path rejects it.
  (let [color-id (uuid/next)
        {:keys [owner reviewer file branch]}
        (fixture (fn [owner file]
                   (add-color! owner (:id file) (make-color color-id "shared" "#000000"))))
        sibling (:result (create-branch! owner (:id file) "sibling"))
        _       (mod-color! owner (:branch-file-id branch)
                            (make-color color-id "shared" "#aaaaaa"))
        _       (mod-color! owner (:branch-file-id sibling)
                            (make-color color-id "shared" "#bbbbbb"))
        prev    (:result (preview! owner (:id branch) (:id sibling)))]

    (t/is (= "ok" (:status prev)) (pr-str prev))
    (t/is (pos? (get-in prev [:summary :conflict] 0)) (pr-str prev))
    (t/is (some #(and (= "color" (:scope %))
                      (= color-id (:asset-id %))
                      (= "conflict" (:kind %)))
                (:changes prev)) (pr-str (:changes prev)))))

(t/deftest tokens-library-change-fails-closed
  ;; P0-018B1 stage E decomposes `:tokens-lib` and applies the changes it can
  ;; prove safe, so a plain set add is no longer fail closed. The guarantee
  ;; that survives is: a token change this merge cannot decompose still fails
  ;; closed. `:tokens-source` (library linkage) is such a change: it is not a
  ;; per-set/token/theme edit, so it stays an opaque, `:unsupported` file entry
  ;; and approval is refused.
  (let [{:keys [owner reviewer file project branch] :as fx} (fixture)
        ;; A real, distinct file id, so `set-tokens-source` records a linkage
        ;; instead of clearing its own source.
        library-id (uuid/next)
        _          (th/create-file* 1 {:id library-id
                                       :profile-id (:id owner)
                                       :project-id (:id project)
                                       :name "library"})
        bfid       (:branch-file-id branch)
        _          (update-file! owner bfid
                                 [{:type :set-tokens-source :file-id bfid
                                   :library-id library-id}])
        before     (main-revn (:id file))]

    ;; The branch edit landed and the preview reports the tokens change as an
    ;; opaque, unsupported file entry.
    (t/is (pos? (main-revn bfid)))
    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
      (t/is (some #(and (= "file" (:scope %)) (= :tokens-source (:key %)))
                  (:changes prev)) (pr-str (:changes prev))))

    ;; A review cannot be approved while the preview carries the change.
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (approve! reviewer (:id review) (:generation review))]
        (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out))))
    (t/is (= before (main-revn (:id file))))))

(t/deftest component-change-fails-closed
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (-> (file-data (:branch-file-id branch)) :pages first)
        objects (-> (file-data (:branch-file-id branch)) :pages-index (get page-id) :objects)
        frame-id (some (fn [[id obj]] (when (= :frame (:type obj)) id)) objects)
        root-id  (-> (file-data (:branch-file-id branch)) :pages-index (get page-id) :objects first first)
        shape-id (uuid/next)
        shape    {:id shape-id :type :rect :name "box"
                  :frame-id frame-id :parent-id frame-id
                  :x 0 :y 0 :width 10 :height 10
                  :selrect {:x 0 :y 0 :width 10 :height 10
                            :x1 0 :y1 0 :x2 10 :y2 10}
                  :points [{:x 0 :y 0} {:x 10 :y 0} {:x 10 :y 10} {:x 0 :y 10}]
                  :transform {:a 1 :b 0 :c 0 :d 1 :e 0 :f 0}}
        _        (update-file! owner (:branch-file-id branch)
                               [{:type :add-obj :id shape-id :page-id page-id
                                 :frame-id frame-id :parent-id frame-id :obj shape}])
        comp-id  (uuid/next)
        _        (update-file! owner (:branch-file-id branch)
                               [{:type :add-component
                                 :id comp-id
                                 :name "Component 1"
                                 :path ""
                                 :main-instance-id shape-id
                                 :main-instance-page page-id}])
        before   (main-revn (:id file))]

    (let [prev (:result (preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
      ;; P0-018B1 now classifies the malformed component by id (scope
      ;; "component") as unsupported with the C2 hazard, so the opaque
      ;; `file/:components` entry is superseded. Assert the itemized entry.
      (t/is (some #(and (= "component" (:scope %))
                        (= "unsupported" (:kind %))
                        (some #{:C2} (:unsupported-keys %)))
                  (:changes prev))
            (pr-str (:changes prev))))

    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (approve! reviewer (:id review) (:generation review))]
        (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out))))
    (t/is (= before (main-revn (:id file))))))

;; ---------------------------------------------------------------------------
;; Negative control
;; ---------------------------------------------------------------------------

(t/deftest suite-detects-a-missing-library-merge
  ;; Negative control: without the native library merge, the reviewed colour
  ;; never reaches Main. This proves the positive assertions above depend on
  ;; the merge actually applying library changes and are not vacuous.
  (let [{:keys [owner file branch] :as fx} (fixture)
        color-id (uuid/next)
        _        (add-color! owner (:branch-file-id branch)
                             (make-color color-id "control" "#123456"))
        review   (approved-review! fx)
        original logos/execute-merge!]
    ;; Simulate a merge path blind to library changes by stripping library
    ;; ops before they are applied. Capture the real function first so the
    ;; wrapper does not recurse into itself.
    (with-redefs [logos/execute-merge!
                  (fn [cfg conn profile-id {:keys [preview] :as ctx}]
                    (original cfg conn profile-id
                              (assoc ctx :preview
                                     (update preview :changes
                                             (fn [cs]
                                               (remove #(contains? #{"color" "typography"}
                                                                   (:scope %))
                                                       cs))))))]
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (nil? (:error out)) (pr-str out))))
    ;; The colour did not reach Main, confirming the suite would fail without
    ;; the library merge path.
    (t/is (nil? (main-color (:id file) color-id)))))

;; ---------------------------------------------------------------------------
;; Atomicity
;; ---------------------------------------------------------------------------

(t/deftest failed-library-merge-leaves-main-unchanged
  (let [{:keys [owner file branch] :as fx} (fixture)
        color-id (uuid/next)
        _        (add-color! owner (:branch-file-id branch)
                             (make-color color-id "atomic" "#654321"))
        review   (approved-review! fx)
        before   {:revn (main-revn (:id file))
                  :colors (count (main-colors (:id file)))}
        original logos/execute-merge!]

    (with-redefs [logos/execute-merge!
                  (fn [& args]
                    (apply original args)
                    (throw (ex-info "injected failure after native persistence" {})))]
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (some? (:error out)) (pr-str out))))

    (t/is (= before {:revn (main-revn (:id file))
                     :colors (count (main-colors (:id file)))}))
    (t/is (nil? (main-color (:id file) color-id)))
    (t/is (empty? (ledger-rows)))
    (t/is (= "approved" (:status (review-row (:id review)))))))
