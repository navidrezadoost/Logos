;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-qa1-regression-test
  "P0-018B1-QA1 focused regression safety tests for native Component and Token
  merge invariants.

  Tests only behavior supported by the current committed source (7ca33312a8):
  - Direct Protected Main writes with component/token ops remain denied.
  - Valid nested component subtrees merge atomically into Main.
  - Malformed components (missing root C2, dangling :shape-ref C5) fail closed
    without partial Main mutation.
  - Malformed/unsupported token changes (missing target ref, invalid theme
    membership) fail closed without partial Main mutation, even when paired with
    a valid component change.
  - Existing Color and Typography merge behavior remains unaffected.
  - Source revision advancement after approval cannot bypass the pinned-review
    contract.
  - Negative controls prove assertions detect missing/rolled-back merges."
  (:require
   [app.common.types.tokens-lib :as ctob]
   [app.common.uuid :as uuid]
   [app.rpc.commands.logos-branches :as logos]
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
;; 1. Direct Protected Main writes remain denied
;; ---------------------------------------------------------------------------

(t/deftest direct-protected-main-writes-with-components-or-tokens-remain-denied
  (let [{:keys [owner file]} (fx/fixture)
        main-id   (:id file)
        page-id   (fx/default-page-id main-id)
        before    (fx/file-snapshot main-id)
        comp-out  (fx/update-file! owner main-id
                                   (fx/basic-component-changes
                                    main-id page-id (uuid/next) (uuid/next) "BlockedComp"))
        tok-out   (fx/update-file! owner main-id
                                   (fx/valid-token-changes (uuid/next) (uuid/next)))
        lib-out   (fx/update-file! owner main-id
                                   [{:type :set-tokens-lib
                                     :tokens-lib (ctob/make-tokens-lib)}])]
    (t/is (th/ex-of-code? (:error comp-out) :main-protected) (pr-str comp-out))
    (t/is (th/ex-of-code? (:error tok-out) :main-protected) (pr-str tok-out))
    (t/is (th/ex-of-code? (:error lib-out) :main-protected) (pr-str lib-out))
    (t/is (= before (fx/file-snapshot main-id)))))

;; ---------------------------------------------------------------------------
;; 2. Valid nested component merge & malformed component fail-closed safety
;; ---------------------------------------------------------------------------

(t/deftest nested-component-merges-into-main-with-full-subtree
  (let [{:keys [owner file branch] :as env} (fx/fixture)
        b-id           (:branch-file-id branch)
        page-id        (fx/default-page-id b-id)
        comp-id        (uuid/next)
        root-id        (uuid/next)
        child-frame-id (uuid/next)
        grandchild-id  (uuid/next)
        _              (fx/update-file! owner b-id
                                        (fx/nested-component-changes
                                         b-id page-id comp-id root-id
                                         child-frame-id grandchild-id "NestedCard"))
        prev           (:result (fx/preview! owner (:id branch) (:id file)))
        comp-entry     (first (filter #(= "component" (:scope %)) (:changes prev)))]

    (t/is (= "ok" (:status prev)) (pr-str prev))
    (t/is (= "source-only" (:kind comp-entry)) (pr-str comp-entry))
    (t/is (= "added" (:op comp-entry)) (pr-str comp-entry))
    (t/is (not (contains? (:summary prev) :unsupported)) (pr-str prev))

    (let [{:keys [approved]} (fx/approved-review! env)
          out                (fx/execute-merge! owner (:id approved) (:generation approved))
          main-id            (:id file)
          main-page-id       (fx/default-page-id main-id)
          main-root          (fx/object-in main-id main-page-id root-id)
          main-child         (fx/object-in main-id main-page-id child-frame-id)
          main-grandchild    (fx/object-in main-id main-page-id grandchild-id)]

      (t/is (nil? (:error out)) (pr-str out))
      (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
      (t/is (fx/component-subtree-intact?
             main-id comp-id root-id
             {root-id        [child-frame-id]
              child-frame-id [grandchild-id]}))
      (t/is (some? (fx/component-of main-id comp-id)))
      (t/is (= main-id (:component-file main-root)))
      (t/is (= root-id (:parent-id main-child)))
      (t/is (= child-frame-id (:parent-id main-grandchild)))
      (t/is (= [child-frame-id] (:shapes main-root)))
      (t/is (= [grandchild-id] (:shapes main-child))))))

(t/deftest malformed-component-missing-root-cannot-mutate-main
  (let [{:keys [owner reviewer file branch]} (fx/fixture)
        b-id    (:branch-file-id branch)
        page-id (fx/default-page-id b-id)
        comp-id (uuid/next)
        root-id (uuid/next)
        _       (fx/update-file! owner b-id
                                 (fx/missing-root-component-changes
                                  b-id page-id comp-id root-id "MissingRoot"))
        before  (fx/file-snapshot (:id file))
        prev    (:result (fx/preview! owner (:id branch) (:id file)))
        entry   (first (filter #(= "component" (:scope %)) (:changes prev)))]

    (t/is (= "ok" (:status prev)) (pr-str prev))
    (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
    (t/is (= "unsupported" (:kind entry)) (pr-str entry))
    (t/is (some #{:C2} (:unsupported-keys entry)) (pr-str entry))

    (let [review (:result (fx/create-review! owner (:id branch) (:id file)))]
      (fx/assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (fx/approve! reviewer (:id review) (:generation review))]
        (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out))))

    (t/is (empty? (fx/ledger-rows)))
    (t/is (= before (fx/file-snapshot (:id file))))))

(t/deftest malformed-component-invalid-shape-ref-cannot-mutate-main
  (let [{:keys [owner reviewer file branch]} (fx/fixture)
        b-id            (:branch-file-id branch)
        page-id         (fx/default-page-id b-id)
        comp-id         (uuid/next)
        root-id         (uuid/next)
        child-id        (uuid/next)
        dangling-ref-id (uuid/next)
        _               (fx/update-file! owner b-id
                                         (fx/invalid-ref-component-changes
                                          b-id page-id comp-id root-id
                                          child-id dangling-ref-id "DanglingRef"))
        before          (fx/file-snapshot (:id file))
        prev            (:result (fx/preview! owner (:id branch) (:id file)))
        entry           (first (filter #(= "component" (:scope %)) (:changes prev)))]

    (t/is (= "ok" (:status prev)) (pr-str prev))
    (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
    (t/is (= "unsupported" (:kind entry)) (pr-str entry))
    (t/is (some #{:C5} (:unsupported-keys entry)) (pr-str entry))

    (let [review (:result (fx/create-review! owner (:id branch) (:id file)))]
      (fx/assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (fx/approve! reviewer (:id review) (:generation review))]
        (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out))))

    (t/is (empty? (fx/ledger-rows)))
    (t/is (= before (fx/file-snapshot (:id file))))))

;; ---------------------------------------------------------------------------
;; 3. Malformed / unsupported Token changes cannot produce partial Main mutation
;; ---------------------------------------------------------------------------
;; At the QA1 base (7ca33312a8) `:tokens-lib` was still opaque and these tests
;; asserted the generic `file/:tokens-lib` unsupported entry. P0-018B1-D/E now
;; classify tokens by set/token/theme identity (D1/D2/D3) and add D4 reference
;; validation, so `:tokens-lib` is no longer opaque and the itemized entries
;; carry the precise reason. Per P0-018B1-CF1-R1 these tests now verify the
;; stronger actual invariant: an itemized token entry (not the opaque bucket)
;; is classified `unsupported` for the malformed change, and the
;; `:review-preview-unsupported` fail-closed boundary still holds. The negative
;; controls (no ledger rows, unchanged Main snapshot) are retained unchanged.

(t/deftest malformed-token-missing-target-fails-closed-without-main-mutation
  (let [{:keys [owner reviewer file branch]} (fx/fixture)
        b-id   (:branch-file-id branch)
        upd    (fx/update-file! owner b-id
                                (fx/missing-target-token-changes (uuid/next) (uuid/next)))
        before (fx/file-snapshot (:id file))
        prev   (:result (fx/preview! owner (:id branch) (:id file)))]
    (t/is (nil? (:error upd)) (pr-str upd))
    (t/is (= "ok" (:status prev)) (pr-str prev))
    (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
    ;; The malformed token (dangling `{ref}`) is now itemized by identity and
    ;; classified `unsupported` with the D4 token-reference reason, instead of
    ;; the old opaque `file/:tokens-lib` bucket.
    (t/is (some #(and (= "token" (:scope %))
                      (= "unsupported" (:kind %))
                      (= :d4-token-reference (:reason %)))
                (:changes prev))
          (pr-str (:changes prev)))
    (let [review (:result (fx/create-review! owner (:id branch) (:id file)))]
      (fx/assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (fx/approve! reviewer (:id review) (:generation review))]
        (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out))))
    (t/is (empty? (fx/ledger-rows)))
    (t/is (= before (fx/file-snapshot (:id file))))))

(t/deftest malformed-token-invalid-theme-membership-fails-closed-without-main-mutation
  (let [{:keys [owner reviewer file branch]} (fx/fixture)
        b-id   (:branch-file-id branch)
        upd    (fx/update-file! owner b-id
                                (fx/invalid-theme-membership-changes (uuid/next)))
        before (fx/file-snapshot (:id file))
        prev   (:result (fx/preview! owner (:id branch) (:id file)))]
    (t/is (nil? (:error upd)) (pr-str upd))
    (t/is (= "ok" (:status prev)) (pr-str prev))
    (t/is (pos? (get-in prev [:summary :unsupported] 0)) (pr-str prev))
    ;; The theme enabling a missing set is now itemized by identity and
    ;; classified `unsupported` with the D4 theme-membership reason, instead of
    ;; the old opaque `file/:tokens-lib` bucket.
    (t/is (some #(and (= "token-theme" (:scope %))
                      (= "unsupported" (:kind %))
                      (= :d4-theme-membership (:reason %)))
                (:changes prev))
          (pr-str (:changes prev)))
    (let [review (:result (fx/create-review! owner (:id branch) (:id file)))]
      (fx/assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (fx/approve! reviewer (:id review) (:generation review))]
        (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out))))
    (t/is (empty? (fx/ledger-rows)))
    (t/is (= before (fx/file-snapshot (:id file))))))

(t/deftest mixed-valid-component-and-malformed-token-cannot-partially-mutate-main
  ;; Even when a branch carries a valid mergeable Component, an accompanying
  ;; malformed Token change must block approval so Main receives neither.
  (let [{:keys [owner reviewer file branch]} (fx/fixture)
        b-id    (:branch-file-id branch)
        page-id (fx/default-page-id b-id)
        comp-id (uuid/next)
        root-id (uuid/next)
        upd-c   (fx/update-file! owner b-id
                                 (fx/basic-component-changes
                                  b-id page-id comp-id root-id "ValidComp"))
        upd-t   (fx/update-file! owner b-id
                                 (fx/missing-target-token-changes (uuid/next) (uuid/next)))
        before  (fx/file-snapshot (:id file))
        review  (:result (fx/create-review! owner (:id branch) (:id file)))]
    (t/is (nil? (:error upd-c)) (pr-str upd-c))
    (t/is (nil? (:error upd-t)) (pr-str upd-t))
    (fx/assign-reviewer! owner (:id review) (:email reviewer))
    (let [out (fx/approve! reviewer (:id review) (:generation review))]
      (t/is (th/ex-of-code? (:error out) :review-preview-unsupported) (pr-str out)))
    (t/is (nil? (fx/component-of (:id file) comp-id)))
    (t/is (empty? (fx/ledger-rows)))
    (t/is (= before (fx/file-snapshot (:id file))))))

;; ---------------------------------------------------------------------------
;; 4. Existing approved Color & Typography behavior remains unaffected
;; ---------------------------------------------------------------------------

(t/deftest approved-color-and-typography-merge-unaffected-alongside-components
  (let [keep-color-id (uuid/next)
        add-color-id  (uuid/next)
        typo-id       (uuid/next)
        comp-id       (uuid/next)
        root-id       (uuid/next)
        {:keys [owner file branch] :as env}
        (fx/fixture
         (fn [owner main-file]
           (fx/update-file! owner (:id main-file)
                            [{:type :add-color
                              :color (fx/make-color keep-color-id "base" "#000000")}
                             {:type :add-typography
                              :typography (fx/make-typography typo-id "body")}])))
        b-id    (:branch-file-id branch)
        page-id (fx/default-page-id b-id)
        _       (fx/update-file! owner b-id
                                 (into [{:type :add-color
                                         :color (fx/make-color add-color-id "accent" "#ff0055")}
                                        {:type :mod-typography
                                         :typography (assoc (fx/make-typography typo-id "body")
                                                            :font-size "16")}]
                                       (fx/basic-component-changes
                                        b-id page-id comp-id root-id "Button")))
        {:keys [approved]} (fx/approved-review! env)
        out                (fx/execute-merge! owner (:id approved) (:generation approved))
        main-data          (fx/file-data (:id file))]

    (t/is (nil? (:error out)) (pr-str out))
    (t/is (= "ok" (get-in out [:result :status])) (pr-str out))
    (t/is (= "#000000" (get-in main-data [:colors keep-color-id :color])))
    (t/is (= "#ff0055" (get-in main-data [:colors add-color-id :color])))
    (t/is (= "16" (get-in main-data [:typographies typo-id :font-size])))
    (t/is (some? (get-in main-data [:components comp-id])))))

;; ---------------------------------------------------------------------------
;; 5. Source revision advancement cannot bypass the pinned-review contract
;; ---------------------------------------------------------------------------

(t/deftest source-revision-advancement-after-approval-cannot-bypass-pinned-review
  (let [{:keys [owner file branch] :as env} (fx/fixture)
        b-id    (:branch-file-id branch)
        page-id (fx/default-page-id b-id)
        comp-id (uuid/next)
        root-id (uuid/next)
        _       (fx/update-file! owner b-id
                                 (fx/basic-component-changes
                                  b-id page-id comp-id root-id "ApprovedComp"))
        {:keys [approved]} (fx/approved-review! env)
        before  (fx/file-snapshot (:id file))
        ;; Advance source branch after approval with an unreviewed token edit.
        upd-adv (fx/update-file! owner b-id
                                 (fx/valid-token-changes (uuid/next) (uuid/next)))
        out     (fx/execute-merge! owner (:id approved) (:generation approved))]

    (t/is (nil? (:error upd-adv)) (pr-str upd-adv))
    (t/is (some? (:error out)) (pr-str out))
    (t/is (nil? (fx/component-of (:id file) comp-id)))
    (t/is (empty? (fx/ledger-rows)))
    (t/is (= before (fx/file-snapshot (:id file))))))

;; ---------------------------------------------------------------------------
;; 6. Negative controls (prove assertions detect violated invariants)
;; ---------------------------------------------------------------------------

(t/deftest negative-control-detects-bypassed-component-merge
  ;; Oracle mutation-detection control (NOT a test of production enforcement):
  ;; strips component and component-object entries from `:preview :changes`
  ;; before `logos/execute-merge!` runs, then verifies the shared positive
  ;; acceptance oracle `fx/component-subtree-intact?` rejects the incomplete
  ;; result instead of passing vacuously.
  (let [{:keys [owner file branch] :as env} (fx/fixture)
        b-id           (:branch-file-id branch)
        page-id        (fx/default-page-id b-id)
        comp-id        (uuid/next)
        root-id        (uuid/next)
        child-frame-id (uuid/next)
        grandchild-id  (uuid/next)
        _              (fx/update-file! owner b-id
                                        (fx/nested-component-changes
                                         b-id page-id comp-id root-id
                                         child-frame-id grandchild-id "ControlCard"))
        {:keys [approved]} (fx/approved-review! env)
        original           logos/execute-merge!]

    (with-redefs [logos/execute-merge!
                  (fn [cfg conn profile-id {:keys [preview] :as ctx}]
                    (let [comp-obj-ids #{root-id child-frame-id grandchild-id}]
                      (original cfg conn profile-id
                                (assoc ctx :preview
                                       (update preview :changes
                                               (fn [cs]
                                                 (remove #(or (= "component" (:scope %))
                                                              (contains? comp-obj-ids (:object-id %)))
                                                         cs)))))))]
      (let [out (fx/execute-merge! owner (:id approved) (:generation approved))]
        (t/is (nil? (:error out)) (pr-str out))))

    (t/is (false? (fx/component-subtree-intact?
                   (:id file) comp-id root-id
                   {root-id        [child-frame-id]
                    child-frame-id [grandchild-id]})))
    (t/is (nil? (fx/component-of (:id file) comp-id)))
    (t/is (nil? (fx/object-in (:id file) (fx/default-page-id (:id file)) grandchild-id)))))

(t/deftest negative-control-post-persist-failure-rolls-back-component-merge
  ;; Production transaction-atomicity check (A5): injects a failure after
  ;; `logos/execute-merge!` persists changes and verifies PostgreSQL rolls back
  ;; the component, shapes, revision, ledger, and review status.
  (let [{:keys [owner file branch] :as env} (fx/fixture)
        b-id           (:branch-file-id branch)
        page-id        (fx/default-page-id b-id)
        comp-id        (uuid/next)
        root-id        (uuid/next)
        child-frame-id (uuid/next)
        grandchild-id  (uuid/next)
        _              (fx/update-file! owner b-id
                                        (fx/nested-component-changes
                                         b-id page-id comp-id root-id
                                         child-frame-id grandchild-id "AtomicCard"))
        {:keys [approved]} (fx/approved-review! env)
        before             (fx/file-snapshot (:id file))
        original           logos/execute-merge!]

    (with-redefs [logos/execute-merge!
                  (fn [& args]
                    (apply original args)
                    (throw (ex-info "injected failure after component persistence" {})))]
      (let [out (fx/execute-merge! owner (:id approved) (:generation approved))]
        (t/is (some? (:error out)) (pr-str out))))

    (t/is (false? (fx/component-subtree-intact?
                   (:id file) comp-id root-id
                   {root-id        [child-frame-id]
                    child-frame-id [grandchild-id]})))
    (t/is (= before (fx/file-snapshot (:id file))))
    (t/is (empty? (fx/ledger-rows)))
    (t/is (= "approved" (:status (fx/review-row (:id approved)))))))

(t/deftest negative-control-reset-database-refuses-unsafe-or-unauthorized-targets
  ;; Non-destructive negative control for the QA database cleanup guard.
  (t/is (th/ex-of-code?
         (try
           (fx/assert-safe-qa-reset!
            {:current-db     "penpot_p018b1_qa1"
             :configured-uri "postgresql://127.0.0.1:5544/penpot_p018b1_qa1"
             :authorized?    false})
           nil
           (catch clojure.lang.ExceptionInfo e e))
         :qa-reset-unauthorized))

  (t/is (th/ex-of-code?
         (try
           (fx/assert-safe-qa-reset!
            {:current-db     "penpot_p018b1_qa1"
             :configured-uri nil
             :authorized?    true})
           nil
           (catch clojure.lang.ExceptionInfo e e))
         :qa-reset-missing-db-uri))

  (doseq [unsafe-db ["penpot" "penpot_test" "penpot_p018b1" "postgres" nil ""]]
    (t/is (th/ex-of-code?
           (try
             (fx/assert-safe-qa-reset!
              {:current-db     unsafe-db
               :configured-uri (str "postgresql://127.0.0.1:5544/"
                                    (if (seq unsafe-db) unsafe-db "penpot"))
               :authorized?    true})
             nil
             (catch clojure.lang.ExceptionInfo e e))
           :qa-reset-unsafe-database)))

  (t/is (th/ex-of-code?
         (try
           (fx/assert-safe-qa-reset!
            {:current-db     "penpot_p018b1_qa1"
             :configured-uri "postgresql://127.0.0.1:5544/penpot_p018b1_qa2"
             :authorized?    true})
           nil
           (catch clojure.lang.ExceptionInfo e e))
         :qa-reset-db-mismatch))

  ;; Verify `reset-database` itself refuses before issuing any TRUNCATE or calling `next`.
  (let [truncated? (atom false)
        next-called? (atom false)]
    (with-redefs [fx/current-database-name (fn [_] "penpot_test")
                  fx/env-var               (fn [k]
                                             (case k
                                               "PENPOT_TEST_DATABASE_URI" "postgresql://127.0.0.1:5544/penpot_p018b1_qa1"
                                               "PENPOT_TEST_DATABASE_DISPOSABLE" "true"
                                               "PENPOT_QA_ALLOW_DESTRUCTIVE_RESET" "true"
                                               nil))
                  app.db/exec!             (fn [& _] (reset! truncated? true))
                  app.db/exec-one!         (fn [& _] (reset! truncated? true))]
      (t/is (th/ex-of-code?
             (try
               (fx/reset-database #(reset! next-called? true))
               nil
               (catch clojure.lang.ExceptionInfo e e))
             :qa-reset-unsafe-database))
      (t/is (false? @truncated?))
      (t/is (false? @next-called?)))))

;; ---------------------------------------------------------------------------
;; Pending Acceptance Specifications (NOT executable tests yet — awaiting
;; Deepseek's P0-018B1-C / D / E / F implementation slices)
;; ---------------------------------------------------------------------------

(comment
  ;; PENDING (P0-018B1-C — Component Variants):
  ;; - C-11: Add two variant members sharing `:variant-id` -> merges together.
  ;; - C-12: Edit `:variant-properties` on source -> merges via `:mod-component`.
  ;; - C-13: One variant member conflicts -> whole variant set is `:conflict`.
  ;; - C-14: Delete one variant member while instances remain -> `:unsupported`.

  ;; PENDING (P0-018B1-D/E — Design Tokens):
  ;; - T-01/T-02: `fx/valid-token-changes` merges via `:set-token-set` / `:set-token`.
  ;; - T-05: `fx/alias-token-changes` merges base + alias token together; renaming
  ;;         base token updates `{ref}` in alias token.
  ;; - T-06: Deleting a token still referenced by an untouched target token ->
  ;;         `:unsupported` (D1).
  ;; - T-09: Theme referencing a set deleted on target -> `:unsupported` (D2).
  ;; - T-10: `:tokens-status` referencing a deleted theme/set -> `:unsupported` (D3).
  )
