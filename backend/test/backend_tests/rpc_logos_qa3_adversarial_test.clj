;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-qa3-adversarial-test
  "P0-018B1-QA3 adversarial qualification for native Component and Token
  merge.

  This suite adds only the coverage missing from the P0-018B1, P0-018B0, QA1
  and QA2 suites; it does not re-implement scenarios those suites already
  prove. It reuses `backend-tests.logos-merge-fixtures` for the native
  builders and the guarded QA database reset.

  Focus areas:
  - C-05 semantic contract: the preview represents both independent edits, the
    merge keeps both, the summary counts stay accurate, and the approval gate
    accepts the change. This shows the `source-only` label is an internal
    detail, not a public contract break.
  - C-13 / T-07 rejected-merge atomicity on the target side (existing suites
    assert the classification but not that the target branch is unmutated).
  - D4 positive: a co-added alias and base token, and an edit that points a
    token at a newly added sibling, both resolve and apply.
  - D4 negative: an alias referencing a token that exists nowhere is fail
    closed.
  - Edit/delete resurrection prevention.
  - Competing sibling branches (branch vs branch) conflict, target untouched.
  - Project permission revocation blocks an approved merge.
  - Stale review generation is refused."
  (:require
   [app.common.types.shape :as cts]
   [app.common.types.tokens-lib :as ctob]
   [app.common.uuid :as uuid]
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

;; The fixtures namespace guards its destructive reset to a QA-named database,
;; so this suite must run on `penpot_..._qaN`.
(t/use-fixtures :each (th/serial fx/reset-database th/clean-storage))

;; ---------------------------------------------------------------------------
;; Helpers not already in `logos-merge-fixtures`
;; ---------------------------------------------------------------------------

(defn- component-entries
  [preview]
  (filter #(= "component" (:scope %)) (:changes preview)))

(defn- token-entries
  [preview]
  (filter #(contains? #{"token-set" "token" "token-theme" "tokens-status"}
                      (:scope %))
          (:changes preview)))

(defn- entries-by-scope
  [preview scope]
  (filter #(= scope (:scope %)) (token-entries preview)))

(defn- merge!
  "Apply the non-Main (branch -> branch) merge described by `preview`."
  [profile preview]
  (th/command! {::th/type :merge-logos-branch
                ::rpc/profile-id (:id profile)
                :source-branch-id (:source-branch-id preview)
                :target-branch-id (:target-branch-id preview)
                :source-revn (:source-revn preview)
                :target-revn (:target-revn preview)
                :base-revn (:base-revn preview)
                :preview-digest (:digest preview)}))

(defn- token-value-of
  [file-id set-id token-id]
  (some-> (fx/file-data file-id)
          :tokens-lib
          (ctob/get-token set-id token-id)
          :value))

(defn- stable-snapshot
  "A value-comparable view of a file for `=` checks. `file-snapshot` returns
  the live `TokensLib` object, which has no value equality, so two reads of an
  unchanged file compare unequal. Replace it with its plain DTCG export (nil
  stays nil) so the snapshot reflects real content only."
  [file-id]
  (let [snap (fx/file-snapshot file-id)
        tl   (:tokens-lib snap)]
    (assoc snap :tokens-lib (when (some? tl) (ctob/export-dtcg-json tl)))))

(defn- seed-basic-component!
  [owner file comp-id root-id]
  (let [pid (fx/default-page-id (:id file))]
    (fx/update-file! owner (:id file)
                     (fx/basic-component-changes (:id file) pid comp-id root-id
                                                 "Button"))))

(defn- seed-empty-tokens-lib!
  [profile file]
  (fx/update-file! profile (:id file)
                   [{:type :set-tokens-lib :tokens-lib (ctob/make-tokens-lib)}]))

(defn- seed-two-token-lib!
  "Seed Main with one set 'core' holding color.a / color.b; returns their ids."
  [owner file]
  (let [set-id (uuid/next)
        tok-id (uuid/next)]
    (fx/update-file! owner (:id file)
                     [{:type :set-tokens-lib
                       :tokens-lib (-> (ctob/make-tokens-lib)
                                       (ctob/add-set (ctob/make-token-set
                                                      :id set-id :name "core"))
                                       (ctob/add-token set-id (ctob/make-token
                                                               :id tok-id :name "color.a"
                                                               :type :color :value "#111111")))}])
    {:set-id set-id :tok-id tok-id}))

;; Variant helpers (the shared fixtures namespace has none).
(defn- add-variant-container!
  [profile file-id container-id name]
  (let [pid (fx/default-page-id file-id)]
    (fx/update-file! profile file-id
                     [{:type :add-obj
                       :page-id pid :id container-id
                       :frame-id uuid/zero :parent-id uuid/zero
                       :obj (assoc (cts/setup-shape
                                    {:id container-id :type :frame :name name
                                     :frame-id uuid/zero :parent-id uuid/zero
                                     :x 0 :y 0 :width 300 :height 100 :shapes []})
                                   :is-variant-container true)}])))

(defn- add-variant-member!
  [profile file-id container-id comp-id main-id v-id variant-properties container-name]
  (let [pid          (fx/default-page-id file-id)
        variant-name (->> variant-properties
                          (map :value)
                          (remove #(or (nil? %) (= "" %)))
                          (interpose ", ")
                          (apply str))]
    (fx/update-file! profile file-id
                     [{:type :add-obj
                       :page-id pid :id main-id
                       :frame-id container-id :parent-id container-id
                       :obj (assoc (cts/setup-shape
                                    {:id main-id :type :frame :name container-name
                                     :frame-id container-id :parent-id container-id
                                     :x 0 :y 0 :width 100 :height 100 :shapes []})
                                   :main-instance true :component-root true
                                   :variant-id v-id :variant-name variant-name)}
                      {:type :add-component
                       :id comp-id :name container-name :path ""
                       :main-instance-id main-id :main-instance-page pid
                       :variant-id v-id :variant-properties variant-properties}
                      {:type :mod-obj :id main-id :page-id pid
                       :operations
                       [{:type :set :attr :component-id :val comp-id}
                        {:type :set :attr :component-file :val file-id}]}])))

(defn- seed-variant-set!
  [profile file container-name members]
  (let [file-id      (:id file)
        container-id (uuid/next)]
    (add-variant-container! profile file-id container-id container-name)
    (doseq [[comp-id main-id props] members]
      (add-variant-member! profile file-id container-id comp-id main-id
                           container-id props container-name))
    container-id))

;; ---------------------------------------------------------------------------
;; Stage 3 — C-05 semantic contract audit
;; ---------------------------------------------------------------------------

(t/deftest c-05-independent-edits-preview-and-merge-keep-both
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch]}
        (fx/fixture (fn [owner file] (seed-basic-component! owner file comp-id root-id)))
        sibling (:result (fx/create-branch! owner (:id file) "sibling"))
        sib-id  (:branch-file-id sibling)]
    ;; Source edits the component name (and its root, keeping it valid).
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :mod-component :id comp-id :name "Button source" :path ""}
                      {:type :mod-obj :id root-id
                       :page-id (fx/default-page-id (:branch-file-id branch))
                       :operations [{:type :set :attr :name :val "Button source"}]}])
    ;; Target edits only the component path (a different field).
    (fx/update-file! owner sib-id
                     [{:type :mod-component :id comp-id :name "Button" :path "group"}])
    (let [prev  (:result (fx/preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (some? entry) (pr-str prev))
      ;; (1) Preview represents the source change; nothing conflicts.
      (t/is (= "source-only" (:kind entry)) (pr-str entry))
      (t/is (some #{:name} (:changed-keys entry)) (pr-str entry))
      ;; (4) Counts stay accurate.
      (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (t/is (pos? (get-in prev [:summary :source-only] 0)) (pr-str prev))
      ;; (2) Merge keeps both edits.
      (let [out  (merge! owner prev)
            comp (fx/component-of sib-id comp-id)]
        (t/is (nil? (:error out)) (pr-str out))
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (= "Button source" (:name comp)) (pr-str comp))
        (t/is (= "group" (:path comp)) (pr-str comp))))))

(t/deftest c-05-approval-gate-accepts-appliable-preview
  ;; The approval gate refuses only on conflict/unsupported counts. An
  ;; appliable source-only change (the shape C-05 produces when target is Main)
  ;; is approved and applied, proving the label never gates approval.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file branch] :as env}
        (fx/fixture (fn [owner file] (seed-basic-component! owner file comp-id root-id)))]
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :mod-component :id comp-id :name "Button source" :path ""}
                      {:type :mod-obj :id root-id
                       :page-id (fx/default-page-id (:branch-file-id branch))
                       :operations [{:type :set :attr :name :val "Button source"}]}])
    (let [prev (:result (fx/preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (let [{:keys [approved]} (fx/approved-review! env)
            out                (fx/execute-merge! owner (:id approved) (:generation approved))]
        (t/is (nil? (:error out)) (pr-str out))
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (= "Button source" (:name (fx/component-of (:id file) comp-id))))))))

;; ---------------------------------------------------------------------------
;; Stage 2 — D4 positive: aliases and references that resolve
;; ---------------------------------------------------------------------------

(t/deftest d4-co-added-alias-and-base-token-resolve-and-apply
  (let [{:keys [owner file branch] :as env}
        (fx/fixture (fn [owner file] (seed-empty-tokens-lib! owner file)))
        set-id   (uuid/next)
        base-id  (uuid/next)
        alias-id (uuid/next)]
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :set-token-set
                       :id set-id
                       :attrs {:id set-id :name "semantic" :description ""}}
                      {:type :set-token :set-id set-id :token-id base-id
                       :attrs {:id base-id :name "color.primary.base"
                               :type :color :value "#112233"}}
                      {:type :set-token :set-id set-id :token-id alias-id
                       :attrs {:id alias-id :name "color.primary.alias"
                               :type :color :value "{color.primary.base}"}}])
    (let [prev (:result (fx/preview! owner (:id branch) (:id file)))
          toks (entries-by-scope prev "token")]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :conflict)) (pr-str prev))
      (t/is (every? #(= "source-only" (:kind %)) toks) (pr-str toks))
      (let [{:keys [approved]} (fx/approved-review! env)
            out                (fx/execute-merge! owner (:id approved) (:generation approved))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (= "#112233" (token-value-of (:id file) set-id base-id)))
        (t/is (= "{color.primary.base}" (token-value-of (:id file) set-id alias-id)))))))

(t/deftest d4-edit-pointing-at-newly-added-sibling-resolves
  (let [{:keys [owner file branch] :as env}
        (fx/fixture (fn [owner file] (seed-empty-tokens-lib! owner file)))
        set-id  (uuid/next)
        base-id (uuid/next)
        user-id (uuid/next)]
    ;; Land set + base + user on Main through an approved review first.
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :set-token-set :id set-id
                       :attrs {:id set-id :name "semantic" :description ""}}
                      {:type :set-token :set-id set-id :token-id base-id
                       :attrs {:id base-id :name "color.base" :type :color
                               :value "#000000"}}
                      {:type :set-token :set-id set-id :token-id user-id
                       :attrs {:id user-id :name "color.user" :type :color
                               :value "#ffffff"}}])
    (let [{:keys [approved]} (fx/approved-review! env)
          out                (fx/execute-merge! owner (:id approved) (:generation approved))]
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out)))
    ;; Now edit the user token to alias the base token.
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :set-token :set-id set-id :token-id user-id
                       :attrs {:id user-id :name "color.user" :type :color
                               :value "{color.base}"}}])
    (let [prev (:result (fx/preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))
      (let [{:keys [approved]} (fx/approved-review! env)
            out                (fx/execute-merge! owner (:id approved) (:generation approved))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
        (t/is (= "{color.base}" (token-value-of (:id file) set-id user-id)))))))

;; ---------------------------------------------------------------------------
;; Stage 2 — D4 negative: an unresolvable reference is fail closed
;; ---------------------------------------------------------------------------

(t/deftest d4-alias-to-nonexistent-token-is-fail-closed
  (let [{:keys [owner reviewer file branch]}
        (fx/fixture (fn [owner file] (seed-empty-tokens-lib! owner file)))
        set-id   (uuid/next)
        alias-id (uuid/next)
        before   (stable-snapshot (:id file))]
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :set-token-set :id set-id
                       :attrs {:id set-id :name "broken" :description ""}}
                      {:type :set-token :set-id set-id :token-id alias-id
                       :attrs {:id alias-id :name "color.ghost"
                               :type :color :value "{nowhere.token}"}}])
    (let [prev (:result (fx/preview! owner (:id branch) (:id file)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
      (t/is (some #(and (= "token" (:scope %))
                        (= "unsupported" (:kind %))
                        (= :d4-token-reference (:reason %)))
                  (:changes prev))
            (pr-str (:changes prev)))
      (let [review (:result (fx/create-review! owner (:id branch) (:id file)))]
        (fx/assign-reviewer! owner (:id review) (:email reviewer))
        (let [out (fx/approve! reviewer (:id review) (:generation review))]
          (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out))))
      (t/is (= before (stable-snapshot (:id file))))
      (t/is (empty? (fx/ledger-rows))))))

;; ---------------------------------------------------------------------------
;; Stage 2 — C-13 / T-07 rejected-merge atomicity (target unchanged)
;; ---------------------------------------------------------------------------

(t/deftest t-07-same-token-conflict-leaves-target-unchanged
  (let [{:keys [owner file branch]}
        (fx/fixture (fn [owner file] (seed-two-token-lib! owner file)))
        sibling  (:result (fx/create-branch! owner (:id file) "sibling"))
        sib-id   (:branch-file-id sibling)
        lib      (:tokens-lib (fx/file-data (:id file)))
        set-id   (-> lib ctob/get-sets first ctob/get-id)
        tok-id   (-> lib (ctob/get-tokens set-id) vals first ctob/get-id)]
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :set-token :set-id set-id :token-id tok-id
                       :attrs {:id tok-id :name "color.a" :type :color :value "#aaaaaa"}}])
    (fx/update-file! owner sib-id
                     [{:type :set-token :set-id set-id :token-id tok-id
                       :attrs {:id tok-id :name "color.a" :type :color :value "#bbbbbb"}}])
    (let [sib-snap (stable-snapshot sib-id)
          prev  (:result (fx/preview! owner (:id branch) (:id sibling)))
          entry (first (entries-by-scope prev "token"))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= "conflict" (:kind entry)) (pr-str entry))
      (t/is (contains? (:summary prev) :conflict) (pr-str prev))
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out)))
      (t/is (= sib-snap (stable-snapshot sib-id)))
      (t/is (empty? (fx/ledger-rows))))))

(t/deftest c-13-variant-member-conflict-leaves-target-unchanged
  (let [comp-a (uuid/next) main-a (uuid/next)
        comp-b (uuid/next) main-b (uuid/next)
        child-a (uuid/next)
        {:keys [owner file branch]}
        (fx/fixture
         (fn [owner file]
           (seed-variant-set! owner file "Button"
                              [[comp-a main-a [{:name "property-1" :value "Small"}]]
                               [comp-b main-b [{:name "property-1" :value "Large"}]]])))
        sibling (:result (fx/create-branch! owner (:id file) "sibling"))
        sib-id  (:branch-file-id sibling)
        sib-pid (fx/default-page-id sib-id)
        vid     (get-in (fx/file-data (:branch-file-id branch))
                        [:components comp-b :variant-id])]
    ;; Target edits member A's subtree.
    (fx/update-file! owner sib-id
                     [{:type :add-obj :page-id sib-pid :id child-a
                       :frame-id main-a :parent-id main-a
                       :obj (cts/setup-shape {:id child-a :type :rect :name "X"
                                              :x 0 :y 0 :width 10 :height 10
                                              :frame-id main-a :parent-id main-a})}])
    ;; Source edits member B and deletes member A (a conflict on A, C4 promotes
    ;; the whole set).
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :mod-component :id comp-b
                       :name "Button" :path "" :variant-id vid
                       :variant-properties [{:name "property-1" :value "Huge"}]}
                      {:type :mod-obj :id main-b
                       :page-id (fx/default-page-id (:branch-file-id branch))
                       :operations [{:type :set :attr :variant-name :val "Huge"}]}])
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :del-component :id comp-a}])
    (let [prev    (:result (fx/preview! owner (:id branch) (:id sibling)))
          by-id   (into {} (map (juxt :asset-id identity)) (component-entries prev))
          sib-snap (stable-snapshot sib-id)]
      (t/is (= "conflict" (:kind (by-id comp-a))) (pr-str by-id))
      (t/is (= "conflict" (:kind (by-id comp-b))) (pr-str by-id))
      (t/is (contains? (:summary prev) :conflict) (pr-str prev))
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out)))
      (t/is (= sib-snap (stable-snapshot sib-id)))
      (t/is (empty? (fx/ledger-rows))))))

;; ---------------------------------------------------------------------------
;; Stage 4 — edit/delete resurrection prevention
;; ---------------------------------------------------------------------------

(t/deftest source-delete-vs-target-edit-is-conflict-no-resurrection
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        child-id (uuid/next)
        {:keys [owner file branch]}
        (fx/fixture
         (fn [owner file]
           (let [pid (fx/default-page-id (:id file))]
             (fx/update-file! owner (:id file)
                              (fx/basic-component-changes (:id file) pid comp-id root-id "Card")))))
        sibling (:result (fx/create-branch! owner (:id file) "sibling"))
        sib-id  (:branch-file-id sibling)
        sib-pid (fx/default-page-id sib-id)]
    (fx/update-file! owner sib-id
                     [{:type :add-obj :page-id sib-pid :id child-id
                       :frame-id root-id :parent-id root-id
                       :obj (cts/setup-shape {:id child-id :type :rect :name "X"
                                              :x 0 :y 0 :width 10 :height 10
                                              :frame-id root-id :parent-id root-id})}])
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :del-component :id comp-id}])
    (let [prev  (:result (fx/preview! owner (:id branch) (:id sibling)))
          entry (first (component-entries prev))]
      (t/is (some? entry) (pr-str prev))
      (t/is (contains? #{"conflict" "unsupported"} (:kind entry)) (pr-str entry))
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out)))
      (t/is (not (true? (:deleted (fx/component-of sib-id comp-id))))
            "target component is not deleted"))))

;; ---------------------------------------------------------------------------
;; Stage 4 — competing sibling branches (branch vs branch)
;; ---------------------------------------------------------------------------

(t/deftest competing-sibling-branches-on-same-component-conflict
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner file]}
        (fx/fixture (fn [owner file] (seed-basic-component! owner file comp-id root-id)))
        s1 (:result (fx/create-branch! owner (:id file) "s1"))
        s2 (:result (fx/create-branch! owner (:id file) "s2"))
        s2-id (:branch-file-id s2)]
    ;; Both siblings rename the same component differently.
    (fx/update-file! owner (:branch-file-id s1)
                     [{:type :mod-component :id comp-id :name "Card A" :path ""}
                      {:type :mod-obj :id root-id
                       :page-id (fx/default-page-id (:branch-file-id s1))
                       :operations [{:type :set :attr :name :val "Card A"}]}])
    (fx/update-file! owner s2-id
                     [{:type :mod-component :id comp-id :name "Card B" :path ""}
                      {:type :mod-obj :id root-id
                       :page-id (fx/default-page-id s2-id)
                       :operations [{:type :set :attr :name :val "Card B"}]}])
    (let [prev  (:result (fx/preview! owner (:id s1) (:id s2)))
          entry (first (component-entries prev))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (= "conflict" (:kind entry)) (pr-str entry))
      (let [out (merge! owner prev)]
        (t/is (some? (:error out)) (pr-str out))))))

;; ---------------------------------------------------------------------------
;; Stage 4 — security: permission revocation and stale generation
;; ---------------------------------------------------------------------------

(t/deftest revoked-project-permission-blocks-approved-merge
  ;; Approve a branch -> Main review, then revoke the approver's project role.
  ;; The merge must refuse and Main must be unchanged.
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner reviewer file branch]}
        (fx/fixture (fn [owner file] (seed-basic-component! owner file comp-id root-id)))]
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :mod-component :id comp-id :name "Card" :path ""}
                      {:type :mod-obj :id root-id
                       :page-id (fx/default-page-id (:branch-file-id branch))
                       :operations [{:type :set :attr :name :val "Card"}]}])
    (let [review (:result (fx/create-review! owner (:id branch) (:id file)))
          _      (fx/assign-reviewer! owner (:id review) (:email reviewer))
          approved (:result (fx/approve! reviewer (:id review) (:generation review)))
          before   (stable-snapshot (:id file))]
      (t/is (nil? (:error approved)) (pr-str approved))
      ;; Revoke the reviewer's project role by zeroing their grants.
      (fx/exec! "UPDATE project_profile_rel SET is_owner = false, is_admin = false,
                    can_edit = false WHERE profile_id = ?" (:id reviewer))
      (let [out (fx/execute-merge! owner (:id (:result approved))
                                   (:generation (:result approved)))]
        (t/is (some? (:error out)) (pr-str out)))
      (t/is (= before (stable-snapshot (:id file))) "Main is unchanged")
      (t/is (empty? (fx/ledger-rows))))))

(t/deftest stale-review-generation-is-refused
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner reviewer file branch]}
        (fx/fixture (fn [owner file] (seed-basic-component! owner file comp-id root-id)))]
    (fx/update-file! owner (:branch-file-id branch)
                     [{:type :mod-component :id comp-id :name "Card" :path ""}
                      {:type :mod-obj :id root-id
                       :page-id (fx/default-page-id (:branch-file-id branch))
                       :operations [{:type :set :attr :name :val "Card"}]}])
    (let [review   (:result (fx/create-review! owner (:id branch) (:id file)))
          _        (fx/assign-reviewer! owner (:id review) (:email reviewer))
          approved (:result (fx/approve! reviewer (:id review) (:generation review)))
          gen      (:generation review)
          before   (stable-snapshot (:id file))]
      (t/is (nil? (:error approved)) (pr-str approved))
      (t/is (int? gen) (pr-str gen))
      ;; Merge with a deliberately stale generation (one past the current one).
      (let [out (fx/execute-merge! owner (:id review) (inc gen))]
        (t/is (some? (:error out)) (pr-str out))
        (t/is (th/ex-of-code? (:error out) :review-generation-stale) (pr-str out)))
      (t/is (= before (stable-snapshot (:id file))) "Main is unchanged")
      (t/is (empty? (fx/ledger-rows))))))
