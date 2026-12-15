;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7f2-file-lifecycle-authorization-test
  "P0-018B1-CF7-F2 slice A. Independent security checks for the File
  lifecycle RPCs (rename-file, delete-file, create-file).

  Each RPC decides edit authority and then writes. The fix takes the shared
  Project row lock the Team role writers conflict with, and re-checks while
  holding it. The race tests below make the Team-role demotion commit while
  the RPC is still waiting to take that lock, then show the RPC re-checks
  under the lock and denies, with nothing persisted. The GapGPT reference
  harness on the vulnerable baseline (c347ef038e) shows the opposite: the
  write commits after the revocation."
  (:require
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
  ([] (fresh-profile! "cf7f2"))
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
  "Create owner + editor team with a project, returning the pieces."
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

;; --- RENAME FILE ------------------------------------------------------------

(t/deftest rename-file-denied-when-edit-authority-revoked-before-project-lock
  ;; `rename-file` now takes the Project FOR SHARE lock and re-checks under it.
  ;; Holding ACCESS EXCLUSIVE on the `file` table blocks its lock query (which
  ;; reads `file`) before it can take the Project row lock, while the Team-role
  ;; writer (which touches `project` and `team_profile_rel`) commits freely.
  (let [{:keys [owner editor team project]} (team! "CF7F2 Rename" 11)
        file (:id (fx/create-file! owner (:id project) "original-name"))
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["LOCK TABLE file IN ACCESS EXCLUSIVE MODE"])
      (let [rename-fut (future
                         (th/command! {::th/type :rename-file
                                       ::rpc/profile-id (:id editor)
                                       :id file
                                       :name "renamed-after-revocation"}))
            _ (Thread/sleep 400)
            ;; The RPC is blocked before the Project lock. The demotion commits
            ;; while it waits, which is exactly the window the bug exploited.
            demotion (update-role! team owner editor :viewer)]
        (t/is (nil? (:error demotion)) (pr-str demotion))
        (t/is (= false (team-can-edit team editor))
              "the only edit grant is durably revoked before rename proceeds")
        (db/exec-one! holder ["COMMIT"])
        (let [rename-result (deref rename-fut 20000 ::timeout)
              persisted (fx/exec-one! "SELECT name FROM file WHERE id = ?" file)]
          (t/is (not= ::timeout rename-result))
          (t/is (some? (:error rename-result))
                "rename-file fails closed after the revocation")
          (t/is (= "original-name" (:name persisted))
                "the File name did not change after the denial")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest rename-file-allowed-when-edit-authority-is-kept
  (let [{:keys [owner project]} (team! "CF7F2 RenameOK" 12)
        file (:id (fx/create-file! owner (:id project) "keep-name"))
        result (th/command! {::th/type :rename-file
                             ::rpc/profile-id (:id owner)
                             :id file
                             :name "renamed-ok"})]
    (t/is (nil? (:error result)) (pr-str result))
    (t/is (= "renamed-ok" (:name (fx/exec-one! "SELECT name FROM file WHERE id = ?" file))))))

(t/deftest rename-file-denied-when-called-after-revocation
  (let [{:keys [owner editor team project]} (team! "CF7F2 RenamePost" 13)
        file (:id (fx/create-file! owner (:id project) "post-name"))
        _ (update-role! team owner editor :viewer)
        result (th/command! {::th/type :rename-file
                             ::rpc/profile-id (:id editor)
                             :id file
                             :name "should-not-apply"})]
    (t/is (some? (:error result)))
    (t/is (= "post-name" (:name (fx/exec-one! "SELECT name FROM file WHERE id = ?" file))))))

;; --- DELETE FILE ------------------------------------------------------------

(t/deftest delete-file-denied-when-edit-authority-revoked-before-project-lock
  (let [{:keys [owner editor team project]} (team! "CF7F2 Delete" 14)
        file (:id (fx/create-file! owner (:id project) "delete-ever"))
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["LOCK TABLE file IN ACCESS EXCLUSIVE MODE"])
      (let [delete-fut (future
                         (th/command! {::th/type :delete-file
                                       ::rpc/profile-id (:id editor)
                                       :id file}))
            _ (Thread/sleep 400)
            demotion (update-role! team owner editor :viewer)]
        (t/is (nil? (:error demotion)) (pr-str demotion))
        (t/is (= false (team-can-edit team editor)))
        (db/exec-one! holder ["COMMIT"])
        (let [delete-result (deref delete-fut 20000 ::timeout)
              persisted (fx/exec-one! "SELECT deleted_at FROM file WHERE id = ?" file)]
          (t/is (not= ::timeout delete-result))
          (t/is (some? (:error delete-result))
                "delete-file fails closed after the revocation")
          (t/is (nil? (:deleted-at persisted))
                "the File was not marked deleted after the denial")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest delete-file-allowed-when-edit-authority-is-kept
  (let [{:keys [owner project]} (team! "CF7F2 DeleteOK" 15)
        file (:id (fx/create-file! owner (:id project) "delete-ok"))
        result (th/command! {::th/type :delete-file
                             ::rpc/profile-id (:id owner)
                             :id file})]
    (t/is (nil? (:error result)) (pr-str result))
    (t/is (some? (:deleted-at (fx/exec-one! "SELECT deleted_at FROM file WHERE id = ?" file))))))

(t/deftest delete-file-denied-when-called-after-revocation
  (let [{:keys [owner editor team project]} (team! "CF7F2 DeletePost" 16)
        file (:id (fx/create-file! owner (:id project) "delete-post"))
        _ (update-role! team owner editor :viewer)
        result (th/command! {::th/type :delete-file
                             ::rpc/profile-id (:id editor)
                             :id file})]
    (t/is (some? (:error result)))
    (t/is (nil? (:deleted-at (fx/exec-one! "SELECT deleted_at FROM file WHERE id = ?" file))))))

;; --- CREATE FILE ------------------------------------------------------------
;;
;; `create-file` inserts a File into the Project after
;; `check-edition-permissions!`. The fix inserts the shared Project row lock
;; the Team role writers conflict with, and re-checks under it. The race test
;; below parks `create-file` at its Team `FOR UPDATE`, which runs before the
;; Project `FOR SHARE`, while a demotion commits, then shows the re-check
;; under the Project lock denies and no File row is written.
;;
;; The holder takes `FOR UPDATE` on the Team row. `create-file` reads
;; `team.features ... FOR UPDATE`, so it waits there. The demotion
;; (`update-team-member-role`) locks every Project row `FOR NO KEY UPDATE` and
;; never touches the `team` row, so it commits while create-file waits. When
;; the holder releases, create-file proceeds, re-reads authority under the
;; Project lock, sees the demotion, and fails closed.

(t/deftest create-file-denied-when-edit-authority-revoked-before-project-lock
  (let [{:keys [owner editor team project]} (team! "CF7F2 CreateRace" 17)
        holder (open-conn)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM team WHERE id = ? FOR UPDATE" (:id team)])
      (let [create-fut (future
                         (th/command! {::th/type :create-file
                                       ::rpc/profile-id (:id editor)
                                       :project-id (:id project)
                                       :name "created-in-flight"}))
            _ (Thread/sleep 400)
            ;; The demotion does not need the Team row lock, so it commits while
            ;; create-file is parked at its Team FOR UPDATE.
            demotion (update-role! team owner editor :viewer)]
        (t/is (nil? (:error demotion)) (pr-str demotion))
        (t/is (= false (team-can-edit team editor))
              "the edit grant is durably revoked before create-file proceeds")
        (db/exec-one! holder ["COMMIT"])
        (let [create-result (deref create-fut 20000 ::timeout)]
          (t/is (not= ::timeout create-result))
          (t/is (some? (:error create-result))
                "create-file fails closed after the revocation")
          (t/is (nil? (fx/exec-one! "SELECT id FROM file
                                       WHERE name = 'created-in-flight'
                                         AND project_id = ?" (:id project)))
                "no File row was inserted after the denial")))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest create-file-allowed-when-edit-authority-is-kept
  (let [{:keys [owner project]} (team! "CF7F2 CreateOK" 19)
        result (th/command! {::th/type :create-file
                             ::rpc/profile-id (:id owner)
                             :project-id (:id project)
                             :name "created-ok"})]
    (t/is (nil? (:error result)) "create-file succeeds for the team owner")
    (t/is (some? (fx/exec-one! "SELECT id FROM file
                                 WHERE name = 'created-ok' AND project_id = ?"
                               (:id project))))))

(t/deftest create-file-denied-when-called-after-revocation
  (let [{:keys [owner editor team project]} (team! "CF7F2 CreatePost" 18)
        _ (update-role! team owner editor :viewer)
        result (th/command! {::th/type :create-file
                             ::rpc/profile-id (:id editor)
                             :project-id (:id project)
                             :name "created-after-revocation"})]
    (t/is (some? (:error result)))
    (t/is (nil? (fx/exec-one! "SELECT id FROM file
                                WHERE name = 'created-after-revocation'
                                  AND project_id = ?" (:id project)))
          "no orphan File row was inserted after the denial")))
