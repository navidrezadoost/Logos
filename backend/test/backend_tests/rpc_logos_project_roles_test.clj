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

(t/deftest revoked-inactive-and-malformed-grants-are-ignored
  (let [invalid [{:role :developer :status "revoked" :team-id "team-a"}
                 {:role :developer :status "suspended" :team-id "team-b"}
                 {:role :product-designer :status "active" :team-id "team-c"}
                 {:role :ux-researcher :status "active" :team-id nil}
                 {:role :project-owner :status "active" :team-id "team-d"}]]
    (t/is (nil? (roles/select-team-grant invalid)))
    (t/is (nil? (roles/resolve-role
                 {:direct-grant {:role :project-owner :status "revoked"}
                  :team-grants invalid})))))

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
