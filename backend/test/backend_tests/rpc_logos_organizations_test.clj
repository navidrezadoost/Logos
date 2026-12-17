;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-organizations-test
  "P0-010B1: Logos Organization creation and listing vertical slice.

   Every assertion inspects persisted database state, not only the RPC
   response. The flag is off in the shared fixture, so tests that need the
   feature opt in explicitly and the flag-off test relies on the default."
  (:require
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.logos-organizations :as cmd]
   [backend-tests.helpers :as th]
   [clojure.test :as t]))

(t/use-fixtures :once th/state-init)
(t/use-fixtures :each th/database-reset)

(defn- with-organizations
  "Enable the :logos-organizations flag for the duration of `f`."
  [f]
  (with-redefs [cf/flags (conj cf/flags :logos-organizations)]
    (f)))

(defn- session
  [profile params]
  (assoc params
         ::rpc/profile-id (:id profile)
         ::rpc/auth-type :session))

(defn- create-org!
  [profile name]
  (th/command! (session profile {::th/type :create-logos-organization
                                 :name name})))

(defn- count-organizations
  []
  (:count (db/exec-one! (:app.db/pool th/*system*)
                        ["select count(*) as count from logos_organization"])))

;; --- Happy path

(t/deftest create-organization-assigns-a-single-active-owner
  (let [profile (th/create-profile* 1 {:is-active true})]
    (with-organizations
      (fn []
        (let [out (th/command! (session profile {::th/type :create-logos-organization
                                                 :name "Acme Design"
                                                 :description "First organization"}))]
          (t/is (th/success? out))
          (let [res (:result out)
                id  (:id res)]
            (t/is (uuid? id))
            (t/is (= "Acme Design" (:name res)))
            (t/is (= "First organization" (:description res)))
            (t/is (= "organization-owner" (:membership-role res)))
            (t/is (= "active" (:membership-status res)))

            ;; Persisted organization.
            (let [org (th/db-get :logos-organization {:id id})]
              (t/is (= "Acme Design" (:name org)))
              (t/is (= (:id profile) (:created-by org)))
              (t/is (= "active" (:status org))))

            ;; Exactly one membership, the creator as active owner.
            (let [members (th/db-query :logos-organization-member {:organization-id id})]
              (t/is (= 1 (count members)))
              (t/is (= (:id profile) (:profile-id (first members))))
              (t/is (= "organization-owner" (:role (first members))))
              (t/is (= "active" (:membership-status (first members)))))))))))

(t/deftest list-returns-only-the-callers-organizations
  (let [alice (th/create-profile* 1 {:is-active true})
        bob   (th/create-profile* 2 {:is-active true})]
    (with-organizations
      (fn []
        (t/is (th/success? (create-org! alice "Alice Org")))
        (let [alice-list (:result (th/command! (session alice {::th/type :get-logos-organizations})))
              bob-list   (:result (th/command! (session bob {::th/type :get-logos-organizations})))]
          (t/is (= 1 (count alice-list)))
          (t/is (= "Alice Org" (:name (first alice-list))))
          (t/is (= "organization-owner" (:membership-role (first alice-list))))
          (t/is (empty? bob-list)))))))

(t/deftest reload-returns-the-same-organization
  (let [profile (th/create-profile* 1 {:is-active true})]
    (with-organizations
      (fn []
        (let [created (:result (create-org! profile "Reload Org"))
              id      (:id created)
              listed  (:result (th/command! (session profile {::th/type :get-logos-organizations})))]
          (t/is (= 1 (count listed)))
          (t/is (= id (:id (first listed))))
          (t/is (= "Reload Org" (:name (first listed))))
          (t/is (= "organization-owner" (:membership-role (first listed)))))))))

;; --- Security and validation

(t/deftest unauthenticated-create-and-list-denied
  (with-organizations
    (fn []
      (let [create-out (th/command! {::th/type :create-logos-organization :name "Anon Org"})
            list-out   (th/command! {::th/type :get-logos-organizations})]
        (t/is (= :authentication (th/ex-type (:error create-out))))
        (t/is (= :authentication-required (th/ex-code (:error create-out))))
        (t/is (= :authentication (th/ex-type (:error list-out))))
        (t/is (= :authentication-required (th/ex-code (:error list-out))))
        (t/is (= 0 (count (th/db-query :logos-organization {:name "Anon Org"}))))))))

(t/deftest denied-when-feature-flag-is-off
  ;; No with-organizations wrapper: the shared fixture leaves the flag off.
  (let [profile (th/create-profile* 1 {:is-active true})]
    (let [create-out (th/command! (session profile {::th/type :create-logos-organization
                                                    :name "Off Org"}))
          list-out   (th/command! (session profile {::th/type :get-logos-organizations}))]
      (t/is (not (th/success? create-out)))
      (t/is (= :feature-disabled (th/ex-code (:error create-out))))
      (t/is (not (th/success? list-out)))
      (t/is (= :feature-disabled (th/ex-code (:error list-out))))
      (t/is (= 0 (count (th/db-query :logos-organization {:name "Off Org"})))))))

(t/deftest forged-creator-owner-role-and-logo-fields-rejected
  (let [profile (th/create-profile* 1 {:is-active true})
        other   (th/create-profile* 2 {:is-active true})]
    (with-organizations
      (fn []
        (doseq [forged [{:creator-id (:id other)}
                        {:owner-id (:id other)}
                        {:profile-id (:id other)}
                        {:role "organization-owner"}
                        {:permissions [:all]}
                        {:is-owner true}
                        {:logo-id (uuid/next)}
                        {:storage-id (uuid/next)}
                        {:logo-url "http://example.invalid/evil.svg"}]]
          (let [out (th/command! (session profile (merge {::th/type :create-logos-organization
                                                          :name "Forged Org"}
                                                         forged)))]
            (t/is (not (th/success? out)))
            (t/is (= :params-validation (th/ex-code (:error out))))))
        (t/is (= 0 (count (th/db-query :logos-organization {:name "Forged Org"}))))))))

(t/deftest invalid-and-oversized-names-rejected
  (let [profile (th/create-profile* 1 {:is-active true})]
    (with-organizations
      (fn []
        ;; Blank inputs pass the (size-bounded) raw schema and are rejected by
        ;; the explicit post-normalization gate with a controlled code.
        (doseq [name ["" "   " "\t\n  "]]
          (let [out (th/command! (session profile {::th/type :create-logos-organization
                                                   :name name}))]
            (t/is (= :invalid-name (th/ex-code (:error out))))))
        ;; Over-long raw input is rejected by the parameter schema itself.
        (let [out (th/command! (session profile {::th/type :create-logos-organization
                                                 :name (apply str (repeat 161 "n"))}))]
          (t/is (= :params-validation (th/ex-code (:error out)))))
        (let [out (th/command! (session profile {::th/type :create-logos-organization
                                                 :name "Too long description"
                                                 :description (apply str (repeat 2001 "d"))}))]
          (t/is (= :params-validation (th/ex-code (:error out)))))
        (t/is (= 0 (count-organizations)))))))

(t/deftest blank-descriptions-are-stored-as-null
  ;; The description is nullable, so "" and whitespace-only input are
  ;; normalized to NULL instead of being rejected. This matches the frontend,
  ;; which never sends a blank description.
  (let [profile (th/create-profile* 1 {:is-active true})]
    (with-organizations
      (fn []
        (doseq [[name description] [["Blank Desc Empty" ""]
                                    ["Blank Desc Spaces" "   "]
                                    ["Blank Desc Omitted" nil]]]
          (let [out (th/command! (session profile {::th/type :create-logos-organization
                                                   :name name
                                                   :description description}))]
            (t/is (th/success? out))
            (let [id (:id (:result out))]
              (t/is (nil? (:description (:result out))))
              (t/is (nil? (:description (th/db-get :logos-organization {:id id})))))))))))

(t/deftest unknown-list-parameters-rejected
  ;; The List schema is closed: forged/unknown identity, role and permission
  ;; filters are rejected instead of being silently ignored.
  (let [profile (th/create-profile* 1 {:is-active true})]
    (with-organizations
      (fn []
        (doseq [extra [{:profile-id (uuid/next)}
                       {:creator-id (uuid/next)}
                       {:role "organization-owner"}
                       {:permissions [:all]}
                       {:include-disabled true}]]
          (let [out (th/command! (session profile
                                          (merge {::th/type :get-logos-organizations}
                                                 extra)))]
            (t/is (not (th/success? out)))
            (t/is (= :params-validation (th/ex-code (:error out))))))))))

(t/deftest unknown-creator-profile-maps-to-controlled-error
  ;; A session for a profile that no longer exists must not surface a raw
  ;; database error; the constraint failure is translated and nothing is
  ;; persisted.
  (with-organizations
    (fn []
      (let [out (th/command! (assoc {::th/type :create-logos-organization
                                     :name "Ghost Creator Org"}
                                    ::rpc/profile-id (uuid/next)
                                    ::rpc/auth-type :session))]
        (t/is (not (th/success? out)))
        (t/is (= :organization-constraint-violation (th/ex-code (:error out))))
        (t/is (= 0 (count (th/db-query :logos-organization {:name "Ghost Creator Org"}))))))))

;; --- Atomicity, uniqueness and foreign keys against real SQL

(t/deftest membership-failure-rolls-back-the-organization
  ;; Drive the transaction function directly with a nil profile: the
  ;; organization insert succeeds, the NOT NULL membership insert fails, and
  ;; the whole transaction must roll back, leaving no ownerless organization.
  (let [pool (:app.db/pool th/*system*)]
    (t/is (thrown? Exception
                   (db/tx-run! {::db/pool pool}
                               #'cmd/create-organization!
                               {:profile-id nil :name "Rollback Org" :description nil})))
    (t/is (= 0 (count (th/db-query :logos-organization {:name "Rollback Org"}))))))

(t/deftest database-rejects-a-second-active-owner
  (let [profile  (th/create-profile* 1 {:is-active true})
        profile2 (th/create-profile* 2 {:is-active true})]
    (with-organizations
      (fn []
        (let [org-id (:id (:result (create-org! profile "Owner Rule Org")))]
          (t/is (thrown? Exception
                         (th/db-insert! :logos-organization-member
                                        {:organization-id org-id
                                         :profile-id (:id profile2)
                                         :role "organization-owner"
                                         :membership-status "active"})))
          ;; The first owner is untouched and still the only one.
          (t/is (= 1 (count (th/db-query :logos-organization-member
                                         {:organization-id org-id
                                          :role "organization-owner"
                                          :membership-status "active"})))))))))

(t/deftest database-rejects-membership-of-an-unknown-organization
  (let [profile (th/create-profile* 1 {:is-active true})]
    (t/is (thrown? Exception
                   (th/db-insert! :logos-organization-member
                                  {:organization-id (uuid/next)
                                   :profile-id (:id profile)
                                   :role "organization-member"
                                   :membership-status "active"})))))

(t/deftest concurrent-creates-produce-distinct-organizations
  (let [profile (th/create-profile* 1 {:is-active true})]
    (with-organizations
      (fn []
        (let [create (fn [i]
                       (future (th/command! (session profile
                                                     {::th/type :create-logos-organization
                                                      :name (str "Concurrent Org " i)}))))
              outs   (mapv deref (mapv create (range 4)))
              ids    (mapv #(get-in % [:result :id]) outs)]
          (t/is (every? th/success? outs))
          (t/is (= 4 (count (set ids))))
          (t/is (= 4 (count-organizations)))
          ;; Each organization has exactly one owner membership.
          (t/is (every? (fn [id]
                          (= 1 (count (th/db-query :logos-organization-member
                                                   {:organization-id id}))))
                        ids)))))))

;; --- Legacy behaviour is untouched

(t/deftest legacy-team-and-project-behaviour-unaffected
  (let [profile (th/create-profile* 1 {:is-active true})
        team    (th/create-team* 1 {:profile-id (:id profile)})
        project (th/create-project* 1 {:profile-id (:id profile) :team-id (:id team)})]
    (with-organizations
      (fn []
        (t/is (th/success? (create-org! profile "Legacy Check Org")))

        (let [teams    (:result (th/command! (session profile {::th/type :get-teams})))
              projects (:result (th/command! (session profile {::th/type :get-projects
                                                               :team-id (:id team)})))]
          (t/is (some #(= (:id team) (:id %)) teams))
          (t/is (some #(= (:id project) (:id %)) projects)))))

    ;; project.team_id keeps its meaning; no Organization relation is added.
    (t/is (= (:id team) (:team-id (th/db-get :project {:id (:id project)}))))
    (t/is (= 1 (count (th/db-query :logos-organization {:name "Legacy Check Org"}))))))
