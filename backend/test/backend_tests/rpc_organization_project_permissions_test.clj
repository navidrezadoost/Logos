;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-organization-project-permissions-test
  (:require
   [app.binfile.common :as bfc]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.http.websocket :as ws]
   [app.msgbus :as mbus]
   [app.nitrate :as nitrate]
   [app.rpc.commands.files :as files]
   [app.rpc.commands.nitrate :as cmd.nitrate]
   [app.rpc.commands.projects :as projects]
   [app.rpc.commands.teams :as teams]
   [app.rpc.permissions :as perms]
   [app.util.websocket :as util-ws]
   [clojure.test :as t]
   [promesa.exec.csp :as sp]))

(t/deftest standalone-project-keeps-native-grants
  (let [profile-id (uuid/next)
        project-id (uuid/next)
        file-id    (uuid/next)
        native     {:type :membership :can-read true :can-edit true}]
    (with-redefs [db/get (fn [_ table _]
                           (when (= table :project) {:id project-id}))
                  ;; The file permission helpers first consult the branch and
                  ;; team-id lookups through `db/exec-one!`. A nil answer
                  ;; keeps the file on the native (non-branch) path and skips
                  ;; organization-owner fallbacks, so `bfc/get-file-permissions`
                  ;; below is the single source of the native grant.
                  db/exec-one! (fn [_ _] nil)
                  db/exec! (fn [_ _] [{:can-edit true}])
                  bfc/get-file-permissions (fn [& _] native)]
      (t/is (true? (boolean (projects/has-read-permissions? {} profile-id project-id))))
      (t/is (true? (boolean (projects/has-edit-permissions? {} profile-id project-id))))
      (t/is (= native (perms/get-file-read-permissions {} profile-id file-id)))
      (t/is (true? (boolean (files/has-edit-permissions? {} profile-id file-id)))))))

(t/deftest organization-content-needs-direct-project-grant
  (let [owner-id   (uuid/next)
        member-id  (uuid/next)
        outsider-id (uuid/next)
        project-id (uuid/next)
        file-id    (uuid/next)
        org-id     (uuid/next)
        status     (atom "active")
        governance-role (atom "organization-owner")
        grant      (atom nil)
        project    {:id project-id :organization-id org-id}]
    (with-redefs [;; Organization content access requires both flags; the
                  ;; helpers fall through to native grants without them.
                  cf/flags (conj cf/flags
                                 :logos-organizations
                                 :logos-organization-projects)
                  db/get (fn [_ table _]
                           (case table
                             :project project
                             :logos-organization {:id org-id :status @status}))
                  ;; Each query shape gets the row it should see: the branch
                  ;; probe answers nil (no branch, plain file), the
                  ;; project-for-file probe returns the organization project,
                  ;; the active-project probe confirms it is live, and the
                  ;; direct-role probe returns the current grant.
                  db/exec-one! (fn [_ [sql & _]]
                                 (cond
                                   (re-find #"FROM project AS p" sql) project
                                   (re-find #"logos_organization_member" sql)
                                   (when (= owner-id (last _))
                                     (when @governance-role
                                       {:role @governance-role}))
                                   (re-find #"FROM project_profile_rel" sql) @grant
                                   (re-find #"FROM logos_branch" sql) nil
                                   (re-find #"JOIN file" sql) project
                                   :else nil))
                  db/exec! (fn [& _] (throw (ex-info "native team grant used" {})))
                  bfc/get-file-permissions
                  (fn [& _] (throw (ex-info "native file/share grant used" {})))]
      (t/testing "Organization governance grants content access"
        (t/is (projects/has-read-permissions? {} owner-id project-id))
        (t/is (projects/has-edit-permissions? {} owner-id project-id))
        (t/is (files/has-read-permissions? {} owner-id file-id))
        (t/is (files/has-edit-permissions? {} owner-id file-id))
        (reset! governance-role "organization-admin")
        (t/is (projects/has-read-permissions? {} owner-id project-id))
        (t/is (projects/has-edit-permissions? {} owner-id project-id)))
      (t/testing "ordinary Organization membership grants no content"
        (t/is (not (projects/has-read-permissions? {} member-id project-id)))
        (t/is (not (files/has-edit-permissions? {} member-id file-id)))
        (t/is (= :object-not-found
                 (:code (ex-data (try
                                   (projects/check-read-permissions! {} member-id project-id)
                                   (catch clojure.lang.ExceptionInfo e e))))))
        (t/is (= :object-not-found
                 (:code (ex-data (try
                                   (files/check-edition-permissions! {} member-id file-id)
                                   (catch clojure.lang.ExceptionInfo e e)))))))
      (t/testing "a direct grant works without organization membership"
        (reset! governance-role nil)
        (reset! grant {:is-owner false :is-admin false :can-edit true})
        (t/is (projects/has-read-permissions? {} outsider-id project-id))
        (t/is (projects/has-edit-permissions? {} outsider-id project-id))
        (t/is (files/has-read-permissions? {} outsider-id file-id))
        (t/is (files/has-edit-permissions? {} outsider-id file-id)))
      (t/testing "inactive organizations revoke the same grant"
        (doseq [state ["disabled" "archived"]]
          (reset! status state)
          (t/is (not (projects/has-read-permissions? {} outsider-id project-id)))
          (t/is (not (files/has-read-permissions? {} outsider-id file-id)))
          (t/is (not (files/has-edit-permissions? {} outsider-id file-id))))))))

(t/deftest deleted-organization-project-denies-direct-grants
  (let [profile-id (uuid/next)
        project-id (uuid/next)
        organization-id (uuid/next)]
    (with-redefs [cf/flags (conj cf/flags
                                 :logos-organizations
                                 :logos-organization-projects)
                  db/get (fn [_ table _]
                           (when (= table :logos-organization)
                             {:id organization-id :status "active"}))
                  db/exec-one! (fn [_ [sql & _]]
                                 (cond
                                   (re-find #"FROM project AS p" sql) nil
                                   (re-find #"FROM project_profile_rel" sql)
                                   {:is-owner true :is-admin true :can-edit true}
                                   :else nil))]
      (t/is (nil? (perms/get-organization-project-permissions
                   {} profile-id {:id project-id
                                  :organization-id organization-id}))
            "a stale direct grant cannot authorize a soft-deleted Project"))))

(t/deftest mismatched-organization-scope-denies-direct-grants
  (let [profile-id (uuid/next)
        project-id (uuid/next)
        organization-id (uuid/next)
        other-organization-id (uuid/next)]
    (with-redefs [cf/flags (conj cf/flags :logos-organizations
                                 :logos-organization-projects)
                  db/get (fn [_ table _]
                           (when (= table :logos-organization)
                             {:id organization-id :status "active"}))
                  db/exec-one! (fn [_ [sql & params]]
                                 (cond
                                   (re-find #"FROM project AS p" sql)
                                   (when (= [project-id organization-id] params)
                                     {:id project-id})

                                   (re-find #"FROM project_profile_rel" sql)
                                   {:is-owner true :is-admin true :can-edit true}))]
      (t/is (nil? (perms/get-organization-project-permissions
                   {} profile-id {:id project-id
                                  :organization-id other-organization-id}))
            "a direct grant cannot cross the trusted Project Organization scope"))))

(t/deftest runtime-flag-cannot-enable-team-derived-project-access
  (let [profile-id (uuid/next)
        project-id (uuid/next)
        organization-id (uuid/next)]
    (with-redefs [cf/flags (conj cf/flags
                                 :logos-organizations
                                 :logos-organization-projects
                                 :logos-project-team-grants)
                  db/get (fn [_ table _]
                           (when (= table :logos-organization)
                             {:id organization-id :status "active"}))
                  db/exec-one! (fn [_ [sql & _]]
                                 (when (re-find #"FROM project AS p" sql)
                                   {:id project-id}))
                  db/exec! (fn [& _]
                             (throw (ex-info "runtime Team grant path enabled" {})))]
      (t/is (nil? (perms/get-organization-project-permissions
                   {} profile-id {:id project-id
                                  :organization-id organization-id}))
            "the undocumented runtime flag is insufficient without test opt-in"))))

(t/deftest team-project-role-requires-opt-in-active-grant-and-matching-nitrate-scope
  (let [profile-id (uuid/next)
        project-id (uuid/next)
        organization-id (uuid/next)
        other-organization-id (uuid/next)
        team-id (uuid/next)
        grant (atom {:id (uuid/next)
                     :team-id team-id
                     :role "ux-ui-designer"
                     :status "active"})
        team-organization (atom organization-id)
        member-active? (atom true)
        enabled-flags (conj cf/flags
                            :logos-organizations
                            :logos-organization-projects
                            :logos-project-team-grants)]
    (with-redefs [cf/flags enabled-flags
                  perms/*enable-team-project-grants-for-tests* true
                  db/get (fn [_ table _]
                           (when (= table :logos-organization)
                             {:id organization-id :status "active"}))
                  db/exec-one! (fn [_ [sql & _]]
                                 (cond
                                   (re-find #"FROM project AS p" sql)
                                   {:id project-id
                                    :organization-id organization-id}

                                   (re-find #"FROM project_profile_rel" sql)
                                   nil))
                  db/exec! (fn [_ [sql & _]]
                             (when (re-find #"logos_project_team_grant" sql)
                               (when @grant [@grant])))
                  nitrate/call (fn [_ method _]
                                 (case method
                                   :get-teams-organizations
                                   [{:id team-id
                                     :organization {:id @team-organization}}]

                                   :get-organization-membership
                                   {:is-member @member-active?}

                                   nil))]
      (t/testing "a same-Organization Team grant yields only its fixed role"
        (let [permissions (perms/get-organization-project-permissions
                           {} profile-id {:id project-id
                                          :organization-id organization-id})]
          (t/is (:can-read permissions))
          (t/is (:can-edit permissions))
          (t/is (not (:is-admin permissions)))
          (t/is (not (:is-owner permissions)))))
      (t/testing "cross-Organization Teams fail closed"
        (reset! team-organization other-organization-id)
        (t/is (nil? (perms/get-organization-project-permissions
                     {} profile-id {:id project-id
                                    :organization-id organization-id}))))
      (t/testing "unavailable Team scope data fails closed"
        (reset! team-organization nil)
        (t/is (nil? (perms/get-organization-project-permissions
                     {} profile-id {:id project-id
                                    :organization-id organization-id}))))
      (t/testing "inactive Organization membership fails closed"
        (reset! team-organization organization-id)
        (reset! member-active? false)
        (t/is (nil? (perms/get-organization-project-permissions
                     {} profile-id {:id project-id
                                    :organization-id organization-id})))
        (reset! member-active? true))
      (t/testing "revoked and unsupported grants fail closed"
        (reset! team-organization organization-id)
        (swap! grant assoc :status "revoked")
        (t/is (nil? (perms/get-organization-project-permissions
                     {} profile-id {:id project-id
                                    :organization-id organization-id})))
        (swap! grant assoc :status "active" :role "product-designer")
        (t/is (nil? (perms/get-organization-project-permissions
                     {} profile-id {:id project-id
                                    :organization-id organization-id}))))
      (t/testing "UX Researcher has read access only"
        (swap! grant assoc :role "ux-researcher")
        (let [permissions (perms/get-organization-project-permissions
                           {} profile-id {:id project-id
                                          :organization-id organization-id})]
          (t/is (:can-read permissions))
          (t/is (not (:can-edit permissions)))))
      (t/testing "a direct grant takes precedence without calling Nitrate"
        (with-redefs [db/exec-one! (fn [_ [sql & _]]
                                     (if (re-find #"FROM project AS p" sql)
                                       {:id project-id
                                        :organization-id organization-id}
                                       {:is-owner false
                                        :is-admin false
                                        :can-edit false}))
                      db/exec! (fn [& _]
                                 (throw (ex-info "Team grant fallback used" {})))
                      nitrate/call (fn [& _]
                                     (throw (ex-info "Nitrate lookup used" {})))]
          (let [permissions (perms/get-organization-project-permissions
                             {} profile-id {:id project-id
                                            :organization-id organization-id})]
            (t/is (:can-read permissions))
            (t/is (not (:can-edit permissions)))))))))

(t/deftest nitrate-scope-or-membership-failure-denies-team-project-access
  (let [profile-id (uuid/next)
        project-id (uuid/next)
        organization-id (uuid/next)
        team-id (uuid/next)
        failure (atom :scope)
        project {:id project-id :organization-id organization-id}
        grant {:id (uuid/next)
               :team-id team-id
               :role "developer"
               :status "active"}]
    (with-redefs [cf/flags (conj cf/flags
                                 :logos-organizations
                                 :logos-organization-projects
                                 :logos-project-team-grants)
                  perms/*enable-team-project-grants-for-tests* true
                  db/get (fn [_ table _]
                           (when (= table :logos-organization)
                             {:id organization-id :status "active"}))
                  db/exec-one! (fn [_ [sql & _]]
                                 (cond
                                   (re-find #"FROM project AS p" sql) project
                                   (re-find #"FROM project_profile_rel" sql) nil))
                  db/exec! (fn [_ _] [grant])
                  nitrate/call (fn [_ method _]
                                 (case method
                                   :get-teams-organizations
                                   (if (= :scope @failure)
                                     (throw (ex-info "Nitrate unavailable" {}))
                                     [{:id team-id
                                       :organization {:id organization-id}}])

                                   :get-organization-membership
                                   (throw (ex-info "Nitrate unavailable" {}))))]
      (t/testing "unavailable Team scope denies access"
        (t/is (nil? (perms/get-organization-project-permissions
                     {} profile-id project))))
      (t/testing "unavailable Organization membership denies access"
        (reset! failure :membership)
        (t/is (nil? (perms/get-organization-project-permissions
                     {} profile-id project)))))))

(t/deftest nitrate-team-scope-changes-lock-and-reject-active-project-grants
  (let [guard (deref (ns-resolve 'app.rpc.commands.nitrate
                                 'check-team-project-grant-scope-change!))
        team-id (uuid/next)
        organization-id (uuid/next)
        locked (atom nil)]
    (with-redefs [db/create-array (fn [_ _ values] values)
                  db/exec! (fn [_ [sql team-ids]]
                             (reset! locked {:sql sql :team-ids team-ids})
                             [{:id (uuid/next)}])]
      (t/is (nil? (guard ::db/conn [team-id]
                         organization-id organization-id))
            "a same-Organization operation keeps its grants")
      (t/is (= [team-id] (:team-ids @locked)))
      (t/is (re-find #"logos_project_team_grant" (:sql @locked)))
      (t/is (re-find #"FOR NO KEY UPDATE OF p" (:sql @locked)))
      (t/is (= :team-has-active-project-grants
               (:code (ex-data
                       (try
                         (guard ::db/conn [team-id] organization-id nil)
                         (catch clojure.lang.ExceptionInfo cause cause)))))
            "moving or detaching a granted Team is blocked until revocation"))))

(t/deftest revoked-file-subscription-stops-delivery
  (let [profile-id (uuid/next)
        file-id    (uuid/next)
        state      (atom {})
        output-ch  (sp/chan :buf (sp/dropping-buffer 8))
        removed    (promise)
        allowed    (atom true)
        wsp        {::util-ws/id (uuid/next)
                    ::util-ws/state state
                    ::util-ws/output-ch output-ch
                    ::ws/profile-id profile-id
                    ::ws/session-id (uuid/next)}]
    (with-redefs [bfc/check-file-exists (fn [& _] {:id file-id})
                  files/check-read-permissions! (fn [& _] nil)
                  files/has-read-permissions? (fn [& _] @allowed)
                  mbus/sub! (fn [& _] nil)
                  mbus/pub! (fn [& _] nil)
                  mbus/purge! (fn [& _] (deliver removed true))]
      ((get-method ws/handle-message :subscribe-file)
       {::mbus/msgbus :test-bus} wsp {:file-id file-id})
      (reset! allowed false)
      (sp/put! (get-in @state [::ws/file-subscription :channel])
               {:type :file-change :file-id file-id})
      (t/is (= true (deref removed 2000 false)))
      (let [cleared? (loop [attempt 0]
                       (cond
                         (nil? (::ws/file-subscription @state)) true
                         (= attempt 100) false
                         :else (do
                                 (Thread/sleep 5)
                                 (recur (inc attempt)))))]
        (t/is cleared?)))
    (sp/close! output-ch)))

(t/deftest team-subscription-rechecks-file-bearing-messages
  (let [profile-id (uuid/next)
        team-id    (uuid/next)
        file-id    (uuid/next)
        state      (atom {})
        output-ch  (sp/chan :buf (sp/dropping-buffer 8))
        allowed    (atom true)
        wsp        {::util-ws/id (uuid/next)
                    ::util-ws/state state
                    ::util-ws/output-ch output-ch
                    ::ws/profile-id profile-id
                    ::ws/session-id (uuid/next)}]
    (with-redefs [teams/check-read-permissions! (fn [& _] nil)
                  teams/has-read-permissions? (fn [& _] true)
                  nitrate/call (fn [& _] nil)
                  files/has-read-permissions? (fn [& _] @allowed)
                  mbus/sub! (fn [& _] nil)
                  mbus/purge! (fn [& _] nil)]
      ((get-method ws/handle-message :subscribe-team)
       {::mbus/msgbus :test-bus} wsp {:team-id team-id})
      (let [channel (get-in @state [::ws/team-subscription :channel])
            message {:type :library-change :file-id file-id}]
        (sp/put! channel message)
        (t/is (= message (sp/take! output-ch 2000 ::timeout)))
        (reset! allowed false)
        (sp/put! channel message)
        (t/is (= ::timeout (sp/take! output-ch 100 ::timeout)))))
    (when-let [channel (get-in @state [::ws/team-subscription :channel])]
      (sp/close! channel))
    (sp/close! output-ch)))
