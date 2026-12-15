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
                  ;; and the direct-role probe returns the current grant.
                  db/exec-one! (fn [_ [sql & _]]
                                 (cond
                                   (re-find #"FROM project_profile_rel" sql) @grant
                                   (re-find #"FROM logos_branch" sql) nil
                                   (re-find #"JOIN file" sql) project
                                   :else nil))
                  db/exec! (fn [& _] (throw (ex-info "native team grant used" {})))
                  bfc/get-file-permissions
                  (fn [& _] (throw (ex-info "native file/share grant used" {})))]
      (t/testing "governance and membership grant no content"
        (t/is (not (projects/has-read-permissions? {} owner-id project-id)))
        (t/is (not (projects/has-read-permissions? {} member-id project-id)))
        (t/is (not (files/has-read-permissions? {} owner-id file-id)))
        (t/is (not (files/has-edit-permissions? {} member-id file-id)))
        (t/is (= :object-not-found
                 (:code (ex-data (try
                                   (projects/check-read-permissions! {} owner-id project-id)
                                   (catch clojure.lang.ExceptionInfo e e))))))
        (t/is (= :object-not-found
                 (:code (ex-data (try
                                   (files/check-edition-permissions! {} member-id file-id)
                                   (catch clojure.lang.ExceptionInfo e e)))))))
      (t/testing "a direct grant works without organization membership"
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
      (t/is (nil? (::ws/file-subscription @state))))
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
                  nitrate/call (fn [& _] nil)
                  files/has-read-permissions? (fn [& _] @allowed)
                  mbus/sub! (fn [& _] nil)]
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
