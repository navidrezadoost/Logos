;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7f2-content-authorization-test
  "P0-018B1-CF7-F2 slice B. Independent security checks for the File
  content RPCs (`update-file`, `create-logos-branch`).

  Each RPC takes the File advisory lock (`db/xact-lock!`) and then re-checks
  edit authority under the shared Project row lock. The race tests below hold
  the advisory lock from a separate connection so the RPC parks there, let a
  Team role demotion commit while it waits, then release. The RPC proceeds,
  re-reads authority under the Project lock, sees the demotion, and fails
  closed with nothing written. The GapGPT reference harness on the vulnerable
  baseline (c347ef038e) shows the opposite: the write commits after the
  revocation."
  (:require
   [app.common.features :as cfeat]
   [app.common.uuid :as uuid]
   [app.db :as db]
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

(t/use-fixtures :each (th/serial fx/reset-database th/clean-storage))

(defn- open-conn
  "Open a separate connection for a lock holder. The test database sets a
  short `idle_in_transaction_session_timeout`, so the holder would be killed
  while it waits; disable it for this connection only."
  []
  (let [conn (db/open th/*pool*)]
    (db/exec-one! conn ["SET idle_in_transaction_session_timeout = 0"])
    conn))

(defn- fresh-profile!
  ([] (fresh-profile! "cf7f2b"))
  ([prefix]
   (let [id (uuid/next)]
     (th/create-profile* id {:id id :email (str prefix "-" id "@test.invalid")
                             :is-active true}))))

(defn- update-role! [team owner member role]
  (th/command! {::th/type :update-team-member-role
                ::rpc/profile-id (:id owner)
                :team-id (:id team)
                :member-id (:id member)
                :role role}))

(defn- team-can-edit [team member]
  (:can-edit (fx/exec-one! "SELECT can_edit FROM team_profile_rel
                             WHERE team_id = ? AND profile_id = ?"
                           (:id team) (:id member))))

(defn- team!
  "Create an owner + editor team with a project, returning the pieces."
  [prefix project-i]
  (let [owner (fresh-profile! (str prefix "-owner"))
        editor (fresh-profile! (str prefix "-editor"))
        team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id (:id owner)
                                    :name (str prefix " Team " (uuid/next))}))]
    (th/create-team-role* {:team-id (:id team) :profile-id (:id editor)
                           :role :editor})
    (let [project (th/create-project* project-i {:profile-id (:id owner)
                                                 :team-id (:id team)
                                                 :name (str prefix " Project " (uuid/next))})]
      {:owner owner :editor editor :team team :project project})))

(defn- working-revn [file-id]
  (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file-id)))

(defn- update-file!
  [{:keys [profile-id file-id revn changes]}]
  (th/command! {::th/type :update-file
                ::rpc/profile-id profile-id
                :id file-id
                :session-id (uuid/next)
                :revn revn
                :vern 0
                :features cfeat/supported-features
                :changes changes}))

(defn- add-color-change []
  [{:type :add-color
    :color {:id (uuid/next) :name "Brand" :color "#abcdef" :opacity 1}}])

;; --- UPDATE FILE ------------------------------------------------------------

(t/deftest update-file-denied-when-edit-authority-revoked-before-project-lock
  ;; The holder takes the same File advisory lock `update-file` takes first, so
  ;; the RPC parks at `db/xact-lock!`, before its Project FOR SHARE and its
  ;; re-check. The demotion touches only the Project rows, not the advisory
  ;; lock, so it commits while the RPC waits.
  (let [{:keys [owner editor team project]} (team! "CF7F2B Update" 21)
        file   (:id (fx/create-file! owner (:id project) "update-file"))
        before (working-revn file)
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/xact-lock! holder file)
      (let [update-fut (future
                         (update-file! {:profile-id (:id editor)
                                        :file-id file
                                        :revn before
                                        :changes (add-color-change)}))
            _ (Thread/sleep 400)
            demotion (update-role! team owner editor :viewer)]
        (t/is (nil? (:error demotion)) (pr-str demotion))
        (t/is (= false (team-can-edit team editor))
              "the edit grant is durably revoked before update-file proceeds")
        (db/exec-one! holder ["COMMIT"])
        (let [update-result (deref update-fut 20000 ::timeout)]
          (t/is (not= ::timeout update-result))
          (t/is (some? (:error update-result))
                "update-file fails closed after the revocation")
          (t/is (= before (working-revn file))
                "the File revision did not move after the denial")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest update-file-allowed-when-edit-authority-is-kept
  (let [{:keys [owner project]} (team! "CF7F2B UpdateOK" 22)
        file   (:id (fx/create-file! owner (:id project) "update-ok"))
        before (working-revn file)
        result (update-file! {:profile-id (:id owner)
                              :file-id file
                              :revn before
                              :changes (add-color-change)})]
    (t/is (nil? (:error result)) "update-file succeeds for the team owner")
    (t/is (> (working-revn file) before)
          "the File revision advanced after an authorized edit")))

;; --- CREATE LOGOS BRANCH ----------------------------------------------------

(t/deftest create-logos-branch-denied-when-edit-authority-revoked-before-project-lock
  ;; `create-logos-branch` takes the advisory lock on the source File id, then
  ;; the Project FOR SHARE, then re-checks. The holder holds the same advisory
  ;; lock so the RPC parks there while the demotion commits.
  (let [{:keys [owner editor team project]} (team! "CF7F2B Branch" 23)
        file        (:id (fx/create-file! owner (:id project) "branch-main"))
        before-rows (:n (fx/exec-one! "SELECT count(*) AS n FROM logos_branch
                                        WHERE file_id = ?" file))
        holder      (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/xact-lock! holder file)
      (let [branch-fut (future
                         (th/command! {::th/type :create-logos-branch
                                       ::rpc/profile-id (:id editor)
                                       :file-id file
                                       :name "branch-after-revocation"}))
            _ (Thread/sleep 400)
            demotion (update-role! team owner editor :viewer)]
        (t/is (nil? (:error demotion)) (pr-str demotion))
        (t/is (= false (team-can-edit team editor))
              "the edit grant is durably revoked before create-logos-branch runs")
        (db/exec-one! holder ["COMMIT"])
        (let [branch-result (deref branch-fut 20000 ::timeout)
              after-rows   (:n (fx/exec-one! "SELECT count(*) AS n FROM logos_branch
                                               WHERE file_id = ?" file))]
          (t/is (not= ::timeout branch-result))
          (t/is (some? (:error branch-result))
                "create-logos-branch fails closed after the revocation")
          (t/is (= before-rows after-rows)
                "no branch row was inserted after the denial")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest create-logos-branch-allowed-when-edit-authority-is-kept
  (let [{:keys [owner project]} (team! "CF7F2B BranchOK" 24)
        file   (:id (fx/create-file! owner (:id project) "branch-ok"))
        result (th/command! {::th/type :create-logos-branch
                             ::rpc/profile-id (:id owner)
                             :file-id file
                             :name "branch-ok"})]
    (t/is (nil? (:error result)) "create-logos-branch succeeds for the owner")
    (t/is (some? (fx/exec-one! "SELECT id FROM logos_branch
                                 WHERE file_id = ? AND name = 'branch-ok'" file))
          "the named branch row was inserted")))
