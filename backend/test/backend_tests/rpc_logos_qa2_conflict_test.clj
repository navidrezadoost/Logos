;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-qa2-conflict-test
  "P0-018B1-QA2 focused regression tests for native Component merge conflict
  handling and approved-merge idempotency.

  Reuses QA1's guarded database fixture, native builders, and structural
  integrity oracle (`fx/component-subtree-intact?`)."
  (:require
   [app.common.types.shape :as cts]
   [app.common.uuid :as uuid]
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
;; 1. Competing component edits from a shared base conflict on Main approval
;; ---------------------------------------------------------------------------

(t/deftest competing-component-edits-from-shared-base-conflict-on-main-approval
  (let [comp-id (uuid/next)
        root-id (uuid/next)
        {:keys [owner reviewer file branch] :as env}
        (fx/fixture
         (fn [owner main-file]
           (let [main-id (:id main-file)
                 page-id (fx/default-page-id main-id)
                 upd     (fx/update-file!
                          owner main-id
                          (fx/basic-component-changes
                           main-id page-id comp-id root-id "Button"))]
             (t/is (nil? (:error upd)) (pr-str upd)))))
        sibling (:result (fx/create-branch! owner (:id file) "sibling"))
        b-id    (:branch-file-id branch)
        s-id    (:branch-file-id sibling)
        b-page  (fx/default-page-id b-id)
        s-page  (fx/default-page-id s-id)
        upd-a   (fx/update-file!
                 owner b-id
                 [{:type :mod-component :id comp-id :name "Button A"}
                  {:type       :mod-obj
                   :id         root-id
                   :page-id    b-page
                   :operations [{:type :set :attr :name :val "Button A"}]}])
        upd-b   (fx/update-file!
                 owner s-id
                 [{:type :mod-component :id comp-id :name "Button B"}
                  {:type       :mod-obj
                   :id         root-id
                   :page-id    s-page
                   :operations [{:type :set :attr :name :val "Button B"}]}])]

    (t/is (nil? (:error upd-a)) (pr-str upd-a))
    (t/is (nil? (:error upd-b)) (pr-str upd-b))

    ;; Branch A merges cleanly into Main first.
    (let [{:keys [approved]} (fx/approved-review! env)
          merge-a            (fx/execute-merge! owner (:id approved) (:generation approved))]
      (t/is (nil? (:error merge-a)) (pr-str merge-a))
      (t/is (= "ok" (get-in merge-a [:result :status])) (pr-str merge-a)))

    ;; Sibling B (forked from the same base) now conflicts with Main.
    (let [before     (fx/file-snapshot (:id file))
          prev       (:result (fx/preview! owner (:id sibling) (:id file)))
          comp-entry (first (filter #(= "component" (:scope %)) (:changes prev)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (pos? (get-in prev [:summary :conflict] 0)) (pr-str prev))
      (t/is (= "conflict" (:kind comp-entry)) (pr-str comp-entry))

      (let [review (:result (fx/create-review! owner (:id sibling) (:id file)))]
        (fx/assign-reviewer! owner (:id review) (:email reviewer))
        (let [out (fx/approve! reviewer (:id review) (:generation review))]
          (t/is (th/ex-of-code? (:error out) :review-preview-conflict) (pr-str out))))

      (t/is (= 1 (count (fx/ledger-rows))))
      (t/is (= "Button A" (:name (fx/component-of (:id file) comp-id))))
      (t/is (= before (fx/file-snapshot (:id file)))))))

;; ---------------------------------------------------------------------------
;; 2. Edit vs delete conflict on Main approval rejects without mutation
;; ---------------------------------------------------------------------------

(t/deftest component-edit-vs-main-delete-conflict-rejects-approval-without-mutation
  (let [comp-id        (uuid/next)
        root-id        (uuid/next)
        child-frame-id (uuid/next)
        grandchild-id  (uuid/next)
        extra-child-id (uuid/next)
        {:keys [owner reviewer file branch] :as env}
        (fx/fixture
         (fn [owner main-file]
           (let [main-id (:id main-file)
                 page-id (fx/default-page-id main-id)
                 upd     (fx/update-file!
                          owner main-id
                          (fx/nested-component-changes
                           main-id page-id comp-id root-id
                           child-frame-id grandchild-id "Card"))]
             (t/is (nil? (:error upd)) (pr-str upd)))))
        sibling (:result (fx/create-branch! owner (:id file) "sibling"))
        b-id    (:branch-file-id branch)
        s-id    (:branch-file-id sibling)
        s-page  (fx/default-page-id s-id)
        upd-del (fx/update-file! owner b-id [{:type :del-component :id comp-id}])
        upd-edt (fx/update-file!
                 owner s-id
                 [{:type      :add-obj
                   :page-id   s-page
                   :id        extra-child-id
                   :frame-id  root-id
                   :parent-id root-id
                   :obj       (cts/setup-shape {:id        extra-child-id
                                                :type      :rect
                                                :name      "ExtraBadge"
                                                :x         12
                                                :y         12
                                                :width     16
                                                :height    16
                                                :frame-id  root-id
                                                :parent-id root-id})}])]

    (t/is (nil? (:error upd-del)) (pr-str upd-del))
    (t/is (nil? (:error upd-edt)) (pr-str upd-edt))

    ;; Branch merges soft-delete into Main first.
    (let [{:keys [approved]} (fx/approved-review! env)
          merge-del          (fx/execute-merge! owner (:id approved) (:generation approved))]
      (t/is (nil? (:error merge-del)) (pr-str merge-del))
      (t/is (true? (:deleted (fx/component-of (:id file) comp-id)))))

    ;; Sibling's subtree edit now conflicts with Main's soft-delete.
    (let [before     (fx/file-snapshot (:id file))
          prev       (:result (fx/preview! owner (:id sibling) (:id file)))
          comp-entry (first (filter #(= "component" (:scope %)) (:changes prev)))]
      (t/is (= "ok" (:status prev)) (pr-str prev))
      (t/is (pos? (get-in prev [:summary :conflict] 0)) (pr-str prev))
      (t/is (= "conflict" (:kind comp-entry)) (pr-str comp-entry))

      (let [review (:result (fx/create-review! owner (:id sibling) (:id file)))]
        (fx/assign-reviewer! owner (:id review) (:email reviewer))
        (let [out (fx/approve! reviewer (:id review) (:generation review))]
          (t/is (th/ex-of-code? (:error out) :review-preview-conflict) (pr-str out))))

      (t/is (= 1 (count (fx/ledger-rows))))
      (t/is (true? (:deleted (fx/component-of (:id file) comp-id))))
      (t/is (= before (fx/file-snapshot (:id file)))))))

;; ---------------------------------------------------------------------------
;; 3. Approved Component merge replay is idempotent
;; ---------------------------------------------------------------------------

(t/deftest replayed-component-merge-is-idempotent-across-revision-content-and-ledger
  (let [{:keys [owner file branch] :as env} (fx/fixture)
        b-id           (:branch-file-id branch)
        page-id        (fx/default-page-id b-id)
        comp-id        (uuid/next)
        root-id        (uuid/next)
        child-frame-id (uuid/next)
        grandchild-id  (uuid/next)
        upd            (fx/update-file!
                        owner b-id
                        (fx/nested-component-changes
                         b-id page-id comp-id root-id
                         child-frame-id grandchild-id "IdempotentCard"))
        _              (t/is (nil? (:error upd)) (pr-str upd))
        {:keys [approved]} (fx/approved-review! env)
        revn-before    (fx/file-revn (:id file))
        first-out      (fx/execute-merge! owner (:id approved) (:generation approved))
        after-first    (fx/file-snapshot (:id file))
        second-out     (fx/execute-merge! owner (:id approved) (:generation approved))]

    (t/is (nil? (:error first-out)) (pr-str first-out))
    (t/is (= "ok" (get-in first-out [:result :status])) (pr-str first-out))
    (t/is (= (inc revn-before) (:revn after-first)))

    (t/is (nil? (:error second-out)) (pr-str second-out))
    (t/is (= "already-merged" (get-in second-out [:result :status])) (pr-str second-out))
    (t/is (= (:merged-merge-id (fx/review-row (:id approved)))
             (get-in second-out [:result :merge-id])))
    (t/is (= 1 (count (fx/ledger-rows))))
    (t/is (= after-first (fx/file-snapshot (:id file))))
    (t/is (fx/component-subtree-intact?
           (:id file) comp-id root-id
           {root-id        [child-frame-id]
            child-frame-id [grandchild-id]}))))
