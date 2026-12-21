;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-project-roles-test
  (:require
   [app.rpc.logos-project-roles :as roles]
   [clojure.test :as t]))

(t/deftest direct-grant-takes-precedence-without-capability-union
  (let [direct {:role :ux-researcher :status "active" :grant-id :direct}
        team   {:role :project-owner :status "active" :team-id "team-a"}]
    (t/is (= (assoc direct :source :direct)
             (roles/resolve-role {:direct-grant direct
                                  :team-grants [team]})))
    (t/is (= #{:content-read}
             (roles/capabilities (:role (roles/resolve-role
                                         {:direct-grant direct
                                          :team-grants [team]})))))))

(t/deftest team-role-selection-is-deterministic
  (let [first-team {:role :ux-ui-designer :status "active" :team-id "team-a"}
        same-role  {:role :ux-ui-designer :status "active" :team-id "team-b"}
        higher     {:role :head-of-design :status "active" :team-id "team-z"}]
    (t/is (= higher (roles/select-team-grant [same-role first-team higher])))
    (t/is (= #{:content-read}
             (roles/capabilities
              (:role (roles/resolve-role {:team-grants [first-team higher]}))))
          "Head of Design wins over UX/UI Designer without unioning edit rights")
    (t/is (= first-team
             (roles/select-team-grant [same-role first-team])))))

(t/deftest direct-grant-removal-falls-back-to-an-active-team-grant
  (let [team-grant {:role :developer :status "active" :team-id "team-a"}]
    (t/is (= (assoc team-grant :source :team-grant)
             (roles/resolve-role {:direct-grant nil
                                  :team-grants [team-grant]})))))

(t/deftest approved-contract-role-decision-matrix
  (let [grant (fn [role team-id]
                {:role role :status "active" :team-id team-id})
        role-of (fn [grants]
                  (:role (roles/resolve-role {:team-grants grants})))]
    (t/is (= :head-of-design
             (role-of [(grant :ux-ui-designer "team-a")
                       (grant :head-of-design "team-z")])))
    (t/is (= :ux-ui-designer
             (role-of [(grant :developer "team-a")
                       (grant :ux-ui-designer "team-b")])))
    (t/is (= :developer
             (role-of [(grant :ux-researcher "team-a")
                       (grant :developer "team-b")])))
    (t/is (= :ux-ui-designer
             (role-of [(grant :project-viewer "team-a")
                       (grant :ux-ui-designer "team-b")])))))

(t/deftest lower-direct-role-wins-and-team-revocation-reselects
  (let [grant  (fn [role team-id]
                 {:role role :status "active" :team-id team-id})
        viewer (grant :project-viewer "team-direct")
        design (grant :ux-ui-designer "team-design")
        head   (grant :head-of-design "team-head")]
    (t/is (= :project-viewer
             (:role (roles/resolve-role {:direct-grant
                                         (assoc viewer :team-id nil)
                                         :team-grants [head]}))))
    (t/is (= :head-of-design
             (:role (roles/resolve-role {:team-grants [design head]}))))
    (t/is (= :ux-ui-designer
             (:role (roles/resolve-role {:team-grants [design]}))))))

(t/deftest revoked-inactive-and-malformed-grants-are-ignored
  (let [invalid [{:role :developer :status "revoked" :team-id "team-a"}
                 {:role :developer :status "suspended" :team-id "team-b"}
                 {:role :product-designer :status "active" :team-id "team-c"}
                 {:role 42 :status "active" :team-id "team-d"}
                 {:role :ux-researcher :status "active" :team-id nil}
                 {:role :project-owner :status "active" :team-id "team-e"}]]
    (t/is (nil? (roles/select-team-grant invalid)))
    (t/is (nil? (roles/resolve-role
                 {:direct-grant {:role :project-owner :status "revoked"}
                  :team-grants invalid})))))

(t/deftest role-values-are-normalized-without-admitting-invalid-codes
  (let [designer {:role "ux-ui-designer" :status "active" :team-id "team-a"}
        malformed {:role {} :status "active" :team-id "team-b"}]
    (t/is (= :ux-ui-designer
             (:role (roles/select-team-grant [designer]))))
    (t/is (nil? (roles/select-team-grant [malformed])))
    (t/is (= :ux-ui-designer
             (:role (roles/resolve-role {:direct-grant designer}))))
    (t/is (nil? (roles/resolve-role {:direct-grant malformed})))))

(t/deftest unsupported-role-and-membership-alone-do-not-grant-access
  (t/is (not (roles/valid-role? :product-designer)))
  (t/is (not (roles/valid-role? :organization-admin)))
  (t/is (nil? (roles/resolve-role {:direct-grant {:role :product-designer
                                                  :status "active"}
                                   :team-grants []})))
  (t/is (nil? (roles/resolve-role {:direct-grant nil :team-grants []}))))

(t/deftest ux-researcher-has-no-edit-merge-or-main-capabilities
  (t/is (= #{:content-read} (roles/capabilities :ux-researcher)))
  (t/is (not (contains? (roles/capabilities :ux-researcher) :merge)))
  (t/is (not (contains? (roles/capabilities :ux-researcher) :main-edit))))

(t/deftest team-roles-have-only-their-fixed-content-and-review-capabilities
  (t/is (= #{:content-read}
           (roles/capabilities :head-of-design)))
  (t/is (= #{:content-read :content-edit :review-request}
           (roles/capabilities :ux-ui-designer)))
  (t/is (= #{:content-read :content-edit}
           (roles/capabilities :developer)))
  (t/is (= #{:content-read}
           (roles/capabilities :project-viewer)))
  (doseq [role [:head-of-design :ux-ui-designer :developer
                :ux-researcher :project-viewer]]
    (t/is (not (contains? (roles/capabilities role) :merge))
          (str role " does not grant Merge"))
    (t/is (not (contains? (roles/capabilities role) :main-edit))
          (str role " does not grant Main editing"))))
