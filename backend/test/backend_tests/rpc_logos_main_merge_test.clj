;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-main-merge-test
  "P0-013C approved Main merge.

  Exercises the only authorized path that can change a protected Main: an
  approved Review Request executed through `merge-approved-logos-branch-review`
  against isolated PostgreSQL."
  (:require
   [app.binfile.common :as bfc]
   [app.common.features :as cfeat]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.msgbus :as mbus]
   [app.nitrate :as nitrate]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.logos-branches :as logos]
   [app.rpc.permissions :as permissions]
   [backend-tests.helpers :as th]
   [clojure.test :as t]))

(t/use-fixtures :once
  (partial th/init-config [:enable-logos-branches
                           :enable-logos-organizations
                           :enable-logos-organization-projects
                           :enable-logos-branch-reviews])
  th/init-system)

(defn- reset-database
  [next]
  (th/verify-test-database-authorization! th/*pool*)
  (db/transact! th/*pool*
                (fn [conn]
                  (db/exec-one! conn ["SET LOCAL rules.deletion_protection TO off"])
                  (db/exec! conn ["DO $$ DECLARE t text; BEGIN
                                     FOR t IN SELECT table_name
                                                FROM information_schema.tables
                                               WHERE table_schema = 'public'
                                                 AND table_name <> 'migrations'
                                     LOOP EXECUTE format('TRUNCATE TABLE %I CASCADE', t);
                                     END LOOP; END $$;"])))
  (next))

(t/use-fixtures :each (th/serial reset-database th/clean-storage))

;; ---------------------------------------------------------------------------
;; Helpers
;; ---------------------------------------------------------------------------

(defn- exec! [sql & params]
  (db/exec! th/*pool* (into [sql] params)))

(defn- exec-one! [sql & params]
  (db/exec-one! th/*pool* (into [sql] params)))

(defn- create-file!
  [profile project-id name]
  (th/create-file* 1 {:id (uuid/next)
                      :profile-id (:id profile)
                      :project-id project-id
                      :name name}))

(defn- create-branch!
  [profile file-id name]
  (th/command! {::th/type :create-logos-branch
                ::rpc/profile-id (:id profile)
                :file-id file-id
                :name name}))

(defn- grant-project!
  [project-id profile-id role]
  (let [flags (case role
                "project-owner"  [true true true]
                "project-admin"  [false true true]
                "project-editor" [false false true])]
    (exec-one! "INSERT INTO project_profile_rel
                   (profile_id, project_id, is_owner, is_admin, can_edit)
                VALUES (?, ?, ?, ?, ?)"
               profile-id project-id (nth flags 0) (nth flags 1) (nth flags 2))))

(defn- revoke-project-grant!
  [project-id profile-id]
  (exec-one! "DELETE FROM project_profile_rel
               WHERE project_id = ? AND profile_id = ?" project-id profile-id))

(defn- add-team-member!
  [team-id profile-id]
  (exec-one! "INSERT INTO team_profile_rel
                 (team_id, profile_id, is_owner, is_admin, can_edit)
              VALUES (?, ?, false, false, true)"
             team-id profile-id))

(defn- grant-team-project!
  [organization-id project-id team-id role]
  (exec-one! "INSERT INTO logos_project_team_grant
                 (organization_id, project_id, team_id, role)
              VALUES (?, ?, ?, ?)"
             organization-id project-id team-id role))

(defn- set-team-project-status!
  [project-id team-id status]
  (exec-one! "UPDATE logos_project_team_grant
                 SET status = ?, revoked_at = CASE WHEN ? = 'revoked'
                                                   THEN now()
                                                   ELSE NULL END
               WHERE project_id = ? AND team_id = ?"
             status status project-id team-id))

(defn- create-org-project!
  [owner]
  (let [team-id (:default-team-id owner)
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name (str "Merge Org " (uuid/next))}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name (str "Merge Project " (uuid/next))}))]
    {:org org :project project :team-id team-id}))

(defn- default-page-id
  [file-id]
  (-> (bfc/get-file th/*system* file-id :migrate? false :realize? true)
      :data :pages first))

(defn- page-name
  [file-id page-id]
  (-> (bfc/get-file th/*system* file-id :migrate? false :realize? true)
      :data :pages-index (get page-id) :name))

(defn- update-file!
  [profile file-id changes]
  (let [{:keys [revn vern]} (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                                       file-id)]
    (th/command! {::th/type :update-file
                  ::rpc/profile-id (:id profile)
                  :id file-id
                  :session-id (uuid/next)
                  :revn revn
                  :vern vern
                  :features cfeat/supported-features
                  :changes changes})))

(defn- rename-page!
  [profile file-id page-id name]
  (update-file! profile file-id [{:type :mod-page :id page-id :name name}]))

(defn- add-page!
  [profile file-id page-id name]
  (update-file! profile file-id [{:type :add-page :id page-id :name name}]))

(defn- create-review!
  [profile source-branch-id target-branch-id]
  (th/command! {::th/type :create-logos-branch-review
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(defn- assign-reviewer!
  [profile review-id email]
  (th/command! {::th/type :assign-logos-branch-review-reviewer
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :email email}))

(defn- request-changes!
  [profile review-id reason]
  (th/command! {::th/type :request-logos-branch-review-changes
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :reason reason}))

(defn- approve!
  [profile review-id generation]
  (th/command! {::th/type :approve-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn- execute-merge!
  [profile review-id generation]
  (th/command! {::th/type :merge-approved-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn- create-handoff!
  [profile review-id]
  (th/command! {::th/type :create-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :spec "Implement the approved changes"}))

(defn- assign-handoff-developer!
  [profile handoff-id email]
  (th/command! {::th/type :assign-logos-branch-handoff-developer
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id
                :email email}))

(defn- acknowledge-handoff!
  [profile handoff-id]
  (th/command! {::th/type :acknowledge-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id}))

(defn- accept-handoff!
  [profile handoff-id]
  (th/command! {::th/type :accept-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id}))

(defn- cancel-handoff!
  [profile handoff-id]
  (th/command! {::th/type :cancel-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id}))

(defn- handoff-events
  [handoff-id]
  (exec! "SELECT * FROM logos_branch_handoff_event
           WHERE handoff_id = ? ORDER BY created_at ASC, id ASC"
         handoff-id))

(defn- review-row
  [review-id]
  (exec-one! "SELECT * FROM logos_branch_review WHERE id = ?" review-id))

(defn- event-types
  [review-id]
  (->> (exec! "SELECT event_type FROM logos_branch_review_event
                WHERE review_id = ? ORDER BY created_at ASC, id ASC" review-id)
       (mapv :event-type)))

(defn- ledger-rows
  []
  (exec! "SELECT * FROM logos_branch_merge"))

(defn- main-revn
  [file-id]
  (:revn (exec-one! "SELECT revn FROM file WHERE id = ?" file-id)))

(defn- main-file-snapshot
  [file-id]
  (exec-one! "SELECT f.revn, f.modified_at, md5(fd.data) AS hash
                FROM file AS f
                JOIN file_data AS fd ON (fd.file_id = f.id AND fd.id = f.id)
               WHERE f.id = ?" file-id))

(defn- get-file-snapshot!
  [profile file-id snapshot-id]
  (th/command! {::th/type :get-file-snapshot
                ::rpc/profile-id (:id profile)
                :file-id file-id
                :id snapshot-id}))

(defn- terminal-witness
  [review-id file-id page-id]
  (let [review (review-row review-id)
        ledger (exec-one! "SELECT * FROM logos_branch_merge WHERE id = ?"
                          (:merged-merge-id review))]
    {:review review
     :events (exec! "SELECT * FROM logos_branch_review_event
                      WHERE review_id = ? ORDER BY created_at ASC, id ASC"
                    review-id)
     :ledger ledger
     :main (main-file-snapshot file-id)
     :page-name (page-name file-id page-id)
     :checkpoint (exec-one! "SELECT id, file_id, revn, md5(data) AS hash
                               FROM file_change WHERE id = ?"
                            (:checkpoint-snapshot-id ledger))}))

(defn- wait-for-blocked-review-calls
  [expected]
  (loop [attempt 0]
    (let [blocked-count
          (:n (exec-one! "SELECT count(*) AS n FROM pg_stat_activity
                           WHERE datname = current_database()
                             AND wait_event_type = 'Lock'
                             AND cardinality(pg_blocking_pids(pid)) > 0
                             AND query ILIKE '%logos_branch_review%'"))]
      (cond
        (>= blocked-count expected) blocked-count
        (< attempt 100) (do (Thread/sleep 100)
                            (recur (inc attempt)))
        :else blocked-count))))

(defn- fixture
  "An Organization Project with a protected Main, one branch, the requester
  (Project owner) and an independent reviewer with a direct owner grant.

  `prepare`, when given, runs against the Main File before the lineage exists,
  so a test can seed native Main content that direct edits can no longer
  produce once Main is protected."
  ([] (fixture nil))
  ([prepare]
   (let [owner    (th/create-profile* 1 {:is-active true})
         reviewer (th/create-profile* 2 {:is-active true})
         {:keys [org project team-id]} (create-org-project! owner)
         file     (create-file! owner (:id project) "main")
         _        (when prepare (prepare owner file))
         branch   (:result (create-branch! owner (:id file) "feature"))]
     (grant-project! (:id project) (:id reviewer) "project-owner")
     {:owner owner :reviewer reviewer :org org :project project
      :team-id team-id :file file :branch branch})))

(defn- approved-review!
  [{:keys [owner reviewer file branch]}]
  (let [review (:result (create-review! owner (:id branch) (:id file)))]
    (t/is (= "open" (:status review)))
    (assign-reviewer! owner (:id review) (:email reviewer))
    (let [approved (:result (approve! reviewer (:id review) (:generation review)))]
      (t/is (= "approved" (:status approved)))
      approved)))

;; ---------------------------------------------------------------------------
;; The happy path
;; ---------------------------------------------------------------------------

(t/deftest approved-review-merges-into-main
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "merged page")
        review  (approved-review! fx)
        before  (main-revn (:id file))
        out     (execute-merge! owner (:id review) (:generation review))]

    (t/is (nil? (:error out)) (pr-str out))
    (let [result (:result out)]
      (t/is (= "ok" (:status result)))
      (t/is (= (inc before) (:new-target-revn result)))
      (t/is (= (inc before) (:merged-revn result)))
      (t/is (= (:id owner) (:merged-by result)))
      (t/is (= "merged" (get-in result [:review :status])))
      (t/is (= "merged" (get-in result [:review :effective-status]))))

    ;; Main content carries the reviewed change.
    (t/is (= "merged page" (page-name (:id file) page-id)))
    (t/is (= (inc before) (main-revn (:id file))))

    ;; Durable execution provenance.
    (let [row (review-row (:id review))]
      (t/is (= "merged" (:status row)))
      (t/is (= (:id owner) (:merged-by row)))
      (t/is (= (inc before) (:merged-revn row)))
      (t/is (some? (:merged-merge-id row)))
      (t/is (some? (:merged-at row))))
    (t/is (= ["created" "reviewer-assigned" "approved" "merged"]
             (event-types (:id review))))

    ;; Native history and the merge ledger agree with the new revision.
    (let [ledger (first (ledger-rows))]
      (t/is (= "content" (:kind ledger)))
      (t/is (= (:id file) (:target-branch-id ledger)))
      (t/is (= (:id file) (:target-file-id ledger)))
      (t/is (= (:id branch) (:source-branch-id ledger)))
      (t/is (= (inc before) (:new-target-revn ledger))))
    (t/is (some? (exec-one! "SELECT id FROM file_change
                              WHERE file_id = ? AND revn = ?"
                            (:id file) (inc before))))

    ;; The reviewer still holds authority; the approval is consumed.
    (t/is (= "merged" (:status (:result (th/command!
                                         {::th/type :get-logos-branch-review
                                          ::rpc/profile-id (:id reviewer)
                                          :review-id (:id review)})))))))

(t/deftest team-content-edit-does-not-authorize-main-merge
  (let [{:keys [owner org project team-id file branch] :as fx} (fixture)
        team-member (th/create-profile* 3 {:is-active true})
        page-id     (default-page-id (:id file))
        _           (add-team-member! team-id (:id team-member))
        _           (rename-page! owner (:branch-file-id branch) page-id "team")
        review      (approved-review! fx)
        before      {:main  (main-file-snapshot (:id file))
                     :ledger (count (ledger-rows))
                     :review (review-row (:id review))}]
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-teams-organizations
                      (mapv (fn [id] {:id id :organization {:id (:id org)}})
                            (:team-ids params))
                      :get-organization-membership
                      {:is-member true :organization-id (:id org)}
                      nil))]
      (binding [permissions/*enable-team-project-grants-for-tests* true]
        (doseq [role ["ux-ui-designer" "developer" "head-of-design"
                      "ux-researcher" "project-viewer"]]
          (grant-team-project! (:id org) (:id project) team-id role)
          (let [summary (th/command! {::th/type :get-logos-branch-review
                                      ::rpc/profile-id (:id team-member)
                                      :review-id (:id review)})
                denied  (execute-merge! team-member (:id review)
                                        (:generation review))]
            (t/is (false? (get-in summary [:result :can-execute?]))
                  (str role " must not advertise Main Merge"))
            (t/is (= :not-found (:type (ex-data (:error denied))))
                  (str role " must not execute Main Merge"))
            (t/is (= before {:main (main-file-snapshot (:id file))
                             :ledger (count (ledger-rows))
                             :review (review-row (:id review))})
                  (str role " denial must leave Main and merge state unchanged"))
            (exec-one! "DELETE FROM logos_project_team_grant
                         WHERE project_id = ? AND team_id = ?"
                       (:id project) team-id)))))))

(t/deftest inactive-or-out-of-scope-team-grant-does-not-authorize-main-merge
  (let [{:keys [owner org project team-id file branch] :as fx} (fixture)
        team-member (th/create-profile* 3 {:is-active true})
        page-id     (default-page-id (:id file))
        scope-id    (atom (:id org))
        _           (add-team-member! team-id (:id team-member))
        _           (rename-page! owner (:branch-file-id branch) page-id "team")
        review      (approved-review! fx)]
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-teams-organizations
                      (mapv (fn [id] {:id id :organization {:id @scope-id}})
                            (:team-ids params))
                      :get-organization-membership
                      {:is-member true :organization-id @scope-id}
                      nil))]
      (binding [permissions/*enable-team-project-grants-for-tests* true]
        (doseq [[label status] [["suspended" "suspended"]
                                ["revoked" "revoked"]
                                ["missing" nil]
                                ["out-of-scope" "active"]]]
          (grant-team-project! (:id org) (:id project) team-id "developer")
          (if (= "out-of-scope" label)
            (reset! scope-id (uuid/next))
            (reset! scope-id (:id org)))
          (cond
            (= "missing" label)
            (exec-one! "DELETE FROM logos_project_team_grant
                         WHERE project_id = ? AND team_id = ?"
                       (:id project) team-id)

            (not= status "active")
            (set-team-project-status! (:id project) team-id status))
          (let [denied (execute-merge! team-member (:id review)
                                       (:generation review))]
            (t/is (= :not-found (:type (ex-data (:error denied))))
                  (str label " Team grant must not authorize Main Merge")))
          (exec-one! "DELETE FROM logos_project_team_grant
                       WHERE project_id = ? AND team_id = ?"
                     (:id project) team-id))))))

(t/deftest direct-grant-removal-does-not-fall-back-to-team-merge-authority
  (let [{:keys [owner org project team-id file branch] :as fx} (fixture)
        editor      (th/create-profile* 3 {:is-active true})
        page-id     (default-page-id (:id file))
        _           (add-team-member! team-id (:id editor))
        _           (grant-project! (:id project) (:id editor) "project-editor")
        _           (rename-page! owner (:branch-file-id branch) page-id "team")
        review      (approved-review! fx)]
    (revoke-project-grant! (:id project) (:id editor))
    (grant-team-project! (:id org) (:id project) team-id "developer")
    (with-redefs [cf/flags (conj cf/flags :logos-project-team-grants)
                  nitrate/call
                  (fn [_ method params]
                    (case method
                      :get-teams-organizations
                      (mapv (fn [id] {:id id :organization {:id (:id org)}})
                            (:team-ids params))
                      :get-organization-membership
                      {:is-member true :organization-id (:id org)}
                      nil))]
      (binding [permissions/*enable-team-project-grants-for-tests* true]
        (let [summary (th/command! {::th/type :get-logos-branch-review
                                    ::rpc/profile-id (:id editor)
                                    :review-id (:id review)})
              denied  (execute-merge! editor (:id review)
                                      (:generation review))]
          (t/is (false? (get-in summary [:result :can-execute?])))
          (t/is (= :not-found (:type (ex-data (:error denied))))))))))

(t/deftest main-merge-result-survives-gc-and-later-merges
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        source-page-id (uuid/next)
        later-page-id (uuid/next)
        target-branch (:result (create-branch! owner (:id file) "target-change"))
        _ (rename-page! owner (:branch-file-id target-branch) page-id "target change")
        _ (add-page! owner (:branch-file-id branch) source-page-id "source change")
        target-review (approved-review! (assoc fx :branch target-branch))
        target-merge (execute-merge! owner (:id target-review)
                                     (:generation target-review))
        source-review (approved-review! fx)
        source-merge (execute-merge! owner (:id source-review)
                                     (:generation source-review))
        result-row (exec-one! "SELECT * FROM logos_branch_merge
                                WHERE id = ?" (:merge-id (:result source-merge)))
        result-snapshot-id (:result-snapshot-id result-row)]
    (t/is (nil? (:error target-merge)) (pr-str target-merge))
    (t/is (nil? (:error source-merge)) (pr-str source-merge))
    (t/is (some? result-snapshot-id))
    (t/is (= (:id file) (:target-file-id result-row)))
    (t/is (= (:new-target-revn result-row)
             (:revn (exec-one! "SELECT revn FROM file_change WHERE id = ?"
                               result-snapshot-id))))
    (t/is (= "merge" (:created-by (exec-one! "SELECT created_by, deleted_at
                                                 FROM file_change WHERE id = ?"
                                             result-snapshot-id))))
    (t/is (nil? (:deleted-at (exec-one! "SELECT deleted_at FROM file_change
                                         WHERE id = ?" result-snapshot-id))))
    (let [snapshot (:result (get-file-snapshot! owner (:id file)
                                                result-snapshot-id))]
      (t/is (= (:new-target-revn result-row) (:revn snapshot)))
      (t/is (some? (:data snapshot)))
      (t/is (= "target change"
               (get-in snapshot [:data :pages-index page-id :name])))
      (t/is (some? (get-in snapshot [:data :pages-index source-page-id]))))

    (t/testing "current File authorization gates historical reads"
      (let [unrelated (th/create-profile* 3 {:is-active true})
            denied (get-file-snapshot! unrelated (:id file) result-snapshot-id)]
        (t/is (th/ex-of-code? (:error denied) :object-not-found))))

    (t/testing "ordinary GC preserves the exact result repeatedly"
      (th/run-task! :objects-gc {:skip-delay true})
      (th/run-task! :objects-gc {:skip-delay true})
      (let [snapshot (:result (get-file-snapshot! owner (:id file)
                                                  result-snapshot-id))]
        (t/is (= (:new-target-revn result-row) (:revn snapshot)))
        (t/is (= "target change"
                 (get-in snapshot [:data :pages-index page-id :name])))
        (t/is (some? (get-in snapshot [:data :pages-index source-page-id])))))

    (t/testing "a later Main merge does not replace the earlier result"
      (let [later-branch (:result (create-branch! owner (:id file) "later"))]
        (add-page! owner (:branch-file-id later-branch) later-page-id "later change")
        (let [later-review (approved-review! (assoc fx :branch later-branch))
              later-merge (execute-merge! owner (:id later-review)
                                          (:generation later-review))
              snapshot (:result (get-file-snapshot! owner (:id file)
                                                    result-snapshot-id))]
          (t/is (nil? (:error later-merge)) (pr-str later-merge))
          (t/is (some? (get-in (bfc/get-file th/*system* (:id file)
                                             :migrate? false :realize? true)
                               [:data :pages-index later-page-id])))
          (t/is (nil? (get-in snapshot [:data :pages-index later-page-id])))
          (t/is (= "target change"
                   (get-in snapshot [:data :pages-index page-id :name]))))))

    (t/testing "revoked File access blocks historical reads"
      (revoke-project-grant! (:id (:project fx)) (:id reviewer))
      (let [denied (get-file-snapshot! reviewer (:id file) result-snapshot-id)]
        (t/is (th/ex-of-code? (:error denied) :object-not-found))))))

(t/deftest missing-merge-result-is-not-reconstructed-from-source-checkpoint
  (let [{:keys [owner file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _ (rename-page! owner (:branch-file-id branch) page-id "source result")
        review (approved-review! fx)
        merged (execute-merge! owner (:id review) (:generation review))
        merge-id (:merge-id (:result merged))
        row (exec-one! "SELECT * FROM logos_branch_merge WHERE id = ?" merge-id)
        result-snapshot-id (:result-snapshot-id row)]
    (t/is (nil? (:error merged)) (pr-str merged))
    (t/is (some? result-snapshot-id))
    ;; Model a legacy ledger row whose result payload has already been
    ;; collected. Its source checkpoint must not stand in for the result.
    (exec-one! "UPDATE logos_branch_merge SET result_snapshot_id = NULL
                 WHERE id = ?" merge-id)
    (exec-one! "UPDATE file_change SET deleted_at = now() - interval '1 day'
                 WHERE id = ?" result-snapshot-id)
    (exec-one! "UPDATE file_data SET deleted_at = now() - interval '1 day'
                 WHERE file_id = ? AND id = ? AND type = 'snapshot'"
               (:id file) result-snapshot-id)
    (th/run-task! :objects-gc {:skip-delay true})
    (let [out (get-file-snapshot! owner (:id file) result-snapshot-id)]
      (t/is (th/ex-of-code? (:error out) :snapshot-not-found)))))

(t/deftest failed-main-merge-rolls-back-and-publishes-after-commit
  (let [{:keys [owner file branch] :as fx} (fixture)
        page-id    (default-page-id (:branch-file-id branch))
        _          (rename-page! owner (:branch-file-id branch) page-id "after commit")
        review     (approved-review! fx)
        before     {:revn (main-revn (:id file))
                    :page-name (page-name (:id file) page-id)}
        original   logos/execute-merge!
        published  (atom [])]
    (with-redefs [logos/execute-merge!
                  (fn [& args]
                    (apply original args)
                    (throw (ex-info "injected failure after native persistence" {})))
                  mbus/pub!
                  (fn [_instance & {:keys [topic message]}]
                    (swap! published conj {:topic topic :message message}))]
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (some? (:error out)) (pr-str out))))

    (t/is (= before {:revn (main-revn (:id file))
                     :page-name (page-name (:id file) page-id)}))
    (t/is (empty? (ledger-rows)))
    (t/is (zero? (:n (exec-one! "SELECT count(*) AS n FROM file_change
                                  WHERE created_by = 'merge'")))
          "rollback must not leave a committed result or source checkpoint")
    (t/is (= "approved" (:status (review-row (:id review)))))
    (t/is (empty? @published) "rollback must not publish a success event")

    (with-redefs [mbus/pub!
                  (fn [_instance & {:keys [topic message]}]
                    (t/is (= (:revn message) (main-revn (:id file)))
                          "the event is published only after the revision commits")
                    (swap! published conj {:topic topic :message message}))]
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (nil? (:error out)) (pr-str out))))

    (t/is (= 1 (count @published)))
    (t/is (= "after commit" (page-name (:id file) page-id)))))

(t/deftest target-only-changes-survive-the-merge
  (let [page-b (uuid/next)
        {:keys [owner reviewer file]}
        (fixture (fn [owner file]
                   (add-page! owner (:id file) page-b "second page")))
        page-a (default-page-id (:id file))
        branch-a (:result (create-branch! owner (:id file) "branch-a"))
        branch-b (:result (create-branch! owner (:id file) "branch-b"))
        _      (rename-page! owner (:branch-file-id branch-a) page-a "A page")
        _      (rename-page! owner (:branch-file-id branch-b) page-b "B page")]

    ;; First merge brings A's change into Main.
    (let [review-a (:result (create-review! owner (:id branch-a) (:id file)))]
      (assign-reviewer! owner (:id review-a) (:email reviewer))
      (approve! reviewer (:id review-a) (:generation review-a))
      (let [out (execute-merge! owner (:id review-a) (:generation review-a))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))))
    (t/is (= "A page" (page-name (:id file) page-a)))

    ;; B's merge must keep A's change and apply B's.
    (let [review-b (:result (create-review! owner (:id branch-b) (:id file)))]
      (assign-reviewer! owner (:id review-b) (:email reviewer))
      (approve! reviewer (:id review-b) (:generation review-b))
      (let [out (execute-merge! owner (:id review-b) (:generation review-b))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))))
    (t/is (= "A page" (page-name (:id file) page-a)))
    (t/is (= "B page" (page-name (:id file) page-b)))))

(t/deftest no-op-approval-does-not-create-a-fake-revision
  (let [{:keys [owner reviewer file branch]} (fixture)
        second  (:result (create-branch! owner (:id file) "second"))
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "same page")
        _       (rename-page! owner (:branch-file-id second) page-id "same page")]

    ;; The first merge applies the change to Main.
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (approve! reviewer (:id review) (:generation review))
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))))
    (let [revn (main-revn (:id file))
          ;; The second branch carries the identical change, so the merge
          ;; applies no content and must not invent a Main revision.
          review (:result (create-review! owner (:id second) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (approve! reviewer (:id review) (:generation review))
      (let [out (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "no-op" (get-in out [:result :status])) (pr-str out))
        (t/is (= revn (get-in out [:result :new-target-revn])))
        (t/is (= revn (get-in out [:result :merged-revn]))))
      (t/is (= revn (main-revn (:id file))))
      (t/is (= "no-op" (:kind (last (ledger-rows)))))
      (t/is (= revn (:merged-revn (review-row (:id review)))))
      (t/is (= "merged" (:status (review-row (:id review))))))))

;; ---------------------------------------------------------------------------
;; Execution denials
;; ---------------------------------------------------------------------------

(t/deftest unapproved-review-cannot-merge
  (let [{:keys [owner file branch]} (fixture)
        review (:result (create-review! owner (:id branch) (:id file)))
        before (main-revn (:id file))
        out    (execute-merge! owner (:id review) (:generation review))]
    (t/is (th/ex-of-code? (:error out) :review-not-approved))
    (t/is (= before (main-revn (:id file))))
    (t/is (empty? (ledger-rows)))
    (t/is (= "open" (:status (review-row (:id review)))))))

(t/deftest stale-generation-cannot-merge
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        review (approved-review! fx)
        before (main-revn (:id file))
        out    (execute-merge! owner (:id review) (inc (:generation review)))]
    (t/is (th/ex-of-code? (:error out) :review-generation-stale))
    (t/is (= before (main-revn (:id file))))
    (t/is (empty? (ledger-rows)))
    (t/is (= "approved" (:status (review-row (:id review)))))
    (t/is (= (:id reviewer) (:reviewer-id (review-row (:id review)))))))

(t/deftest self-approved-review-cannot-merge
  ;; The assignment path forbids self-assignment; this simulates a tampered
  ;; row where the reviewer equals the requester. Execution must still refuse.
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        review (approved-review! fx)
        before (main-revn (:id file))]
    (exec-one! "UPDATE logos_branch_review SET reviewer_id = requester_id
                 WHERE id = ?" (:id review))
    (let [out (execute-merge! owner (:id review) (:generation review))]
      (t/is (th/ex-of-code? (:error out) :review-self-approval))
      (t/is (= before (main-revn (:id file))))
      (t/is (empty? (ledger-rows)))
      (t/is (= "approved" (:status (review-row (:id review))))))))

(t/deftest source-advancement-invalidates-the-approval
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        review  (approved-review! fx)
        before  (main-revn (:id file))]
    (rename-page! owner (:branch-file-id branch) page-id "two")
    (let [out (execute-merge! owner (:id review) (:generation review))]
      (t/is (th/ex-of-code? (:error out) :review-stale))
      (t/is (= before (main-revn (:id file))))
      (t/is (empty? (ledger-rows)))
      (t/is (= "approved" (:status (review-row (:id review))))))))

(t/deftest main-advancement-invalidates-the-approval
  (let [{:keys [owner reviewer file branch]} (fixture)
        other-branch (:result (create-branch! owner (:id file) "other"))
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id other-branch) page-id "other page")
        review  (approved-review! {:owner owner :reviewer reviewer
                                   :file file :branch branch})]
    ;; Another approved merge moves Main.
    (let [other-review (:result (create-review! owner (:id other-branch) (:id file)))]
      (assign-reviewer! owner (:id other-review) (:email reviewer))
      (approve! reviewer (:id other-review) (:generation other-review))
      (let [out (execute-merge! owner (:id other-review) (:generation other-review))]
        (t/is (= "ok" (get-in out [:result :status])) (pr-str out))))
    (let [before (main-revn (:id file))
          out    (execute-merge! owner (:id review) (:generation review))]
      (t/is (th/ex-of-code? (:error out) :review-stale))
      (t/is (= before (main-revn (:id file))))
      (t/is (= 1 (count (ledger-rows)))))))

(t/deftest reviewer-grant-revocation-invalidates-the-approval
  (let [{:keys [owner reviewer project file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        review  (approved-review! fx)
        before  (main-revn (:id file))]
    (revoke-project-grant! (:id project) (:id reviewer))
    (let [out (execute-merge! owner (:id review) (:generation review))]
      (t/is (th/ex-of-code? (:error out) :review-reviewer-ineligible))
      (t/is (= before (main-revn (:id file))))
      (t/is (empty? (ledger-rows))))))

(t/deftest executor-grant-revocation-denies-execution
  (let [{:keys [owner reviewer project file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        review  (approved-review! fx)
        editor  (th/create-profile* 3 {:is-active true})
        before  (main-revn (:id file))]
    (grant-project! (:id project) (:id editor) "project-editor")
    (revoke-project-grant! (:id project) (:id owner))
    (let [out (execute-merge! owner (:id review) (:generation review))]
      (t/is (= :not-found (:type (ex-data (:error out)))))
      (t/is (= before (main-revn (:id file))))
      (t/is (empty? (ledger-rows)))
      ;; A remaining editor can still execute the approved merge.
      (let [ok (execute-merge! editor (:id review) (:generation review))]
        (t/is (= "ok" (get-in ok [:result :status])) (pr-str ok))
        (t/is (= (:id editor) (:merged-by (review-row (:id review)))))))))

(t/deftest inactive-organization-denies-execution
  (let [{:keys [owner file branch org] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        review  (approved-review! fx)
        before  (main-revn (:id file))]
    (exec-one! "UPDATE logos_organization SET status = 'archived' WHERE id = ?"
               (:id org))
    (let [out (execute-merge! owner (:id review) (:generation review))]
      (t/is (= :not-found (:type (ex-data (:error out)))))
      (t/is (= before (main-revn (:id file))))
      (t/is (empty? (ledger-rows))))))

(t/deftest cancelled-review-cannot-merge
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        review  (approved-review! fx)]
    (th/command! {::th/type :cancel-logos-branch-review
                  ::rpc/profile-id (:id owner)
                  :review-id (:id review)})
    (let [out (execute-merge! owner (:id review) (:generation review))]
      (t/is (th/ex-of-code? (:error out) :review-not-approved))
      (t/is (empty? (ledger-rows)))
      (t/is (= "cancelled" (:status (review-row (:id review))))))))

;; ---------------------------------------------------------------------------
;; Idempotence and concurrency
;; ---------------------------------------------------------------------------

(t/deftest duplicate-execution-is-idempotent
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        review  (approved-review! fx)
        first*  (execute-merge! owner (:id review) (:generation review))
        revn    (main-revn (:id file))
        before  (terminal-witness (:id review) (:id file) page-id)
        second* (execute-merge! owner (:id review) (:generation review))]
    (t/is (= "ok" (get-in first* [:result :status])))
    (t/is (= "already-merged" (get-in second* [:result :status])) (pr-str second*))
    (t/is (= revn (main-revn (:id file))))
    (t/is (= 1 (count (ledger-rows))))
    (t/is (= (:merged-merge-id (review-row (:id review)))
             (get-in second* [:result :merge-id])))
    (t/is (= before (terminal-witness (:id review) (:id file) page-id))
          "completed-merge replay does not alter its durable witnesses")
    (t/is (= ["created" "reviewer-assigned" "approved" "merged"]
             (event-types (:id review))))))

(t/deftest unaccepted-handoff-blocks-approved-main-merge
  (let [{:keys [owner reviewer project file branch] :as fx} (fixture)
        developer (th/create-profile* 3 {:is-active true})
        _         (grant-project! (:id project) (:id developer) "project-editor")
        _         (rename-page! owner (:branch-file-id branch)
                                (default-page-id (:id file)) "reviewed")
        review    (approved-review! fx)
        page-id (default-page-id (:id file))
        handoff (:result (create-handoff! owner (:id review)))
        _       (assign-handoff-developer! owner (:id handoff)
                                           (:email developer))
        _       (acknowledge-handoff! developer (:id handoff))
        before  (terminal-witness (:id review) (:id file) page-id)
        result  (execute-merge! owner (:id review) (:generation review))]
    (t/is (th/ex-of-code? (:error result) :handoff-not-accepted))
    (t/is (= before (terminal-witness (:id review) (:id file) page-id)))
    (t/is (= ["created" "developer-assigned" "acknowledged"]
             (mapv :event-type (handoff-events (:id handoff)))))))

(t/deftest cancelled-handoff-requires-an-accepted-replacement
  (let [{:keys [owner project file branch] :as fx} (fixture)
        developer (th/create-profile* 3 {:is-active true})
        _         (grant-project! (:id project) (:id developer) "project-editor")
        _         (rename-page! owner (:branch-file-id branch)
                                (default-page-id (:id file)) "reviewed")
        review  (approved-review! fx)
        page-id (default-page-id (:id file))
        first*  (:result (create-handoff! owner (:id review)))]
    (assign-handoff-developer! owner (:id first*) (:email developer))
    (cancel-handoff! owner (:id first*))
    (let [blocked (execute-merge! owner (:id review) (:generation review))]
      (t/is (th/ex-of-code? (:error blocked) :handoff-not-accepted))
      (t/is (= 0 (count (ledger-rows)))))
    (let [replacement (create-handoff! owner (:id review))
          handoff (:result replacement)]
      (t/is (nil? (:error replacement)))
      (assign-handoff-developer! owner (:id handoff) (:email developer))
      (acknowledge-handoff! developer (:id handoff))
      (accept-handoff! developer (:id handoff))
      (let [merged (execute-merge! owner (:id review) (:generation review))]
        (t/is (= "ok" (get-in merged [:result :status])) (pr-str merged))
        (t/is (= 1 (count (ledger-rows))))
        (t/is (= "accepted" (:status (exec-one!
                                      "SELECT status FROM logos_branch_handoff WHERE id = ?"
                                      (:id handoff)))))))))

(t/deftest handoff-from-prior-review-generation-cannot-unlock-merge
  (let [{:keys [owner reviewer project file branch] :as fx} (fixture)
        developer (th/create-profile* 3 {:is-active true})
        _         (grant-project! (:id project) (:id developer) "project-editor")
        page-id   (default-page-id (:id file))
        _         (rename-page! owner (:branch-file-id branch) page-id "v1")
        review    (approved-review! fx)
        old       (:result (create-handoff! owner (:id review)))]
    (assign-handoff-developer! owner (:id old) (:email developer))
    (acknowledge-handoff! developer (:id old))
    (accept-handoff! developer (:id old))
    (request-changes! reviewer (:id review) "update the reviewed design")
    (let [resubmitted (:result (th/command! {::th/type :resubmit-logos-branch-review
                                             ::rpc/profile-id (:id owner)
                                             :review-id (:id review)}))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (approve! reviewer (:id review) (:generation resubmitted))
      (t/is (th/ex-of-code? (:error (execute-merge! owner (:id review)
                                                    (:generation resubmitted)))
                            :handoff-stale))
      (let [replacement (:result (create-handoff! owner (:id review)))]
        (assign-handoff-developer! owner (:id replacement) (:email developer))
        (acknowledge-handoff! developer (:id replacement))
        (accept-handoff! developer (:id replacement))
        (t/is (= "ok" (get-in (execute-merge! owner (:id review)
                                              (:generation resubmitted))
                              [:result :status])))))))

(t/deftest concurrent-handoff-acceptance-and-cancellation-have-one-terminal-winner
  (let [{:keys [owner project file branch] :as fx} (fixture)
        developer (th/create-profile* 3 {:is-active true})
        _         (grant-project! (:id project) (:id developer) "project-editor")
        _         (rename-page! owner (:branch-file-id branch)
                                (default-page-id (:id file)) "reviewed")
        review    (approved-review! fx)
        handoff   (:result (create-handoff! owner (:id review)))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (acknowledge-handoff! developer (:id handoff))
    (let [holder (db/open th/*pool*)]
      (try
        (db/exec-one! holder ["BEGIN"])
        (db/exec-one! holder ["SELECT id FROM logos_branch_review
                               WHERE id = ? FOR UPDATE" (:id review)])
        (let [start (java.util.concurrent.CountDownLatch. 1)
              accepting (future (.await start)
                                (accept-handoff! developer (:id handoff)))
              cancelling (future (.await start)
                                 (cancel-handoff! owner (:id handoff)))]
          (.countDown start)
          (t/is (= 2 (wait-for-blocked-review-calls 2)))
          (db/exec-one! holder ["COMMIT"])
          (let [accepted (deref accepting 20000 ::timeout)
                cancelled (deref cancelling 20000 ::timeout)
                row (exec-one! "SELECT status FROM logos_branch_handoff WHERE id = ?"
                               (:id handoff))
                events (handoff-events (:id handoff))]
            (t/is (not= ::timeout accepted))
            (t/is (not= ::timeout cancelled))
            (if (= "accepted" (:status row))
              (do
                (t/is (nil? (:error accepted)) (pr-str accepted))
                (t/is (th/ex-of-code? (:error cancelled) :handoff-terminal))
                (t/is (= 1 (count (filter #(= "accepted" (:event-type %)) events))))
                (t/is (not-any? #(= "cancelled" (:event-type %)) events)))
              (do
                (t/is (= "cancelled" (:status row)))
                (t/is (nil? (:error cancelled)) (pr-str cancelled))
                (t/is (th/ex-of-code? (:error accepted) :handoff-not-acknowledged))
                (t/is (= 1 (count (filter #(= "cancelled" (:event-type %)) events))))
                (t/is (not-any? #(= "accepted" (:event-type %)) events))))))
        (finally
          (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
          (.close holder))))))

(t/deftest concurrent-handoff-cancellation-and-main-merge-fail-closed
  (let [{:keys [owner project file branch] :as fx} (fixture)
        developer (th/create-profile* 3 {:is-active true})
        _         (grant-project! (:id project) (:id developer) "project-editor")
        page-id   (default-page-id (:id file))
        _         (rename-page! owner (:branch-file-id branch) page-id "reviewed")
        review    (approved-review! fx)
        handoff   (:result (create-handoff! owner (:id review)))
        _         (assign-handoff-developer! owner (:id handoff) (:email developer))
        _         (acknowledge-handoff! developer (:id handoff))
        before    (terminal-witness (:id review) (:id file) page-id)
        holder    (db/open th/*pool*)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM logos_branch_review
                             WHERE id = ? FOR UPDATE" (:id review)])
      (let [start (java.util.concurrent.CountDownLatch. 1)
            merging (future (.await start)
                            (execute-merge! owner (:id review) (:generation review)))
            cancelling (future (.await start)
                               (cancel-handoff! owner (:id handoff)))]
        (.countDown start)
        (t/is (= 2 (wait-for-blocked-review-calls 2)))
        (db/exec-one! holder ["COMMIT"])
        (let [merge-out (deref merging 20000 ::timeout)
              cancel-out (deref cancelling 20000 ::timeout)]
          (t/is (not= ::timeout merge-out))
          (t/is (not= ::timeout cancel-out))
          (t/is (th/ex-of-code? (:error merge-out) :handoff-not-accepted)
                (pr-str merge-out))
          (t/is (nil? (:error cancel-out)) (pr-str cancel-out))
          (t/is (= "cancelled" (:status (exec-one!
                                         "SELECT status FROM logos_branch_handoff WHERE id = ?"
                                         (:id handoff)))))
          (t/is (= before (terminal-witness (:id review) (:id file) page-id)))
          (t/is (empty? (ledger-rows)))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest cancellation-racing-with-project-permission-revocation-rechecks-authority
  (let [{:keys [owner reviewer project file branch] :as fx} (fixture)
        developer (th/create-profile* 3 {:is-active true})
        _         (grant-project! (:id project) (:id developer) "project-editor")
        _         (rename-page! owner (:branch-file-id branch)
                                (default-page-id (:id file)) "reviewed")
        review    (approved-review! fx)
        handoff   (:result (create-handoff! owner (:id review)))
        _         (assign-handoff-developer! owner (:id handoff) (:email developer))
        holder    (db/open th/*pool*)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SELECT id FROM logos_branch_review
                             WHERE id = ? FOR UPDATE" (:id review)])
      (let [start (java.util.concurrent.CountDownLatch. 1)
            cancelling (future (.await start)
                               (cancel-handoff! reviewer (:id handoff)))
            revoking (future (.await start)
                             (th/command! {::th/type :delete-logos-organization-project-grant
                                           ::rpc/profile-id (:id owner)
                                           :project-id (:id project)
                                           :email (:email reviewer)}))]
        (.countDown start)
        (t/is (= 1 (wait-for-blocked-review-calls 1)))
        (let [revoke-out (deref revoking 20000 ::timeout)]
          (t/is (not= ::timeout revoke-out))
          (t/is (nil? (:error revoke-out)) (pr-str revoke-out)))
        (db/exec-one! holder ["COMMIT"])
        (let [cancel-out (deref cancelling 20000 ::timeout)
              row (exec-one! "SELECT * FROM logos_branch_handoff WHERE id = ?"
                             (:id handoff))
              events (handoff-events (:id handoff))]
          (t/is (not= ::timeout cancel-out))
          (t/is (= "requested" (:status row)))
          (t/is (th/ex-of-code? (:error cancel-out) :object-not-found))
          (t/is (not-any? #(= "cancelled" (:event-type %)) events))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(defn- assert-merged-review-transition-rejected
  [transition]
  (let [{:keys [owner reviewer project file branch] :as fx} (fixture)
        replacement (th/create-profile* 3 {:is-active true})
        page-id     (default-page-id (:id file))
        _           (rename-page! owner (:branch-file-id branch)
                                  page-id "terminal-state")
        review      (approved-review! fx)
        merge-out   (execute-merge! owner (:id review) (:generation review))]
    (grant-project! (:id project) (:id replacement) "project-owner")
    (t/is (= "ok" (get-in merge-out [:result :status])) (pr-str merge-out))
    (let [before (terminal-witness (:id review) (:id file) page-id)
          out    (case transition
                   :assign (assign-reviewer! owner (:id review)
                                             (:email replacement))
                   :request-changes (request-changes! reviewer (:id review)
                                                      "reopen after merge")
                   :resubmit (th/command! {::th/type :resubmit-logos-branch-review
                                           ::rpc/profile-id (:id owner)
                                           :review-id (:id review)})
                   :cancel (th/command! {::th/type :cancel-logos-branch-review
                                         ::rpc/profile-id (:id owner)
                                         :review-id (:id review)}))]
      (t/is (th/ex-of-code? (:error out) :review-merged) (pr-str out))
      (t/is (= before (terminal-witness (:id review) (:id file) page-id))
            "a rejected transition preserves review, events, ledger, Main, and checkpoint"))))

(t/deftest completed-merge-review-cannot-be-reassigned
  (assert-merged-review-transition-rejected :assign))

(t/deftest completed-merge-review-cannot-request-changes
  (assert-merged-review-transition-rejected :request-changes))

(t/deftest completed-merge-review-cannot-be-resubmitted
  (assert-merged-review-transition-rejected :resubmit))

(t/deftest completed-merge-review-cannot-be-cancelled
  (assert-merged-review-transition-rejected :cancel))

(t/deftest completed-merge-allows-a-new-review-generation
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "first")
        first-review (approved-review! fx)
        merge-out    (execute-merge! owner (:id first-review)
                                     (:generation first-review))]
    (t/is (= "ok" (get-in merge-out [:result :status])) (pr-str merge-out))
    (rename-page! owner (:branch-file-id branch) page-id "second")
    (let [next-review (:result (create-review! owner (:id branch) (:id file)))]
      (t/is (not= (:id first-review) (:id next-review)))
      (t/is (= 2 (:generation next-review)))
      (t/is (= "open" (:status next-review)))
      (t/is (= "merged" (:status (review-row (:id first-review)))))
      (t/is (= ["created"] (event-types (:id next-review)))))))

(t/deftest concurrent-merge-and-cancel-preserve-terminal-state
  (let [{:keys [owner file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "concurrent")
        review  (approved-review! fx)
        before-revn (main-revn (:id file))
        holder  (db/open th/*pool*)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SET LOCAL idle_in_transaction_session_timeout = 0"])
      (db/exec-one! holder ["SELECT id FROM logos_branch_review
                             WHERE id = ? FOR UPDATE" (:id review)])
      (let [start  (java.util.concurrent.CountDownLatch. 1)
            merge* (future (.await start)
                           (execute-merge! owner (:id review) (:generation review)))
            cancel* (future (.await start)
                            (th/command! {::th/type :cancel-logos-branch-review
                                          ::rpc/profile-id (:id owner)
                                          :review-id (:id review)}))]
        (.countDown start)
        (t/is (= 2 (wait-for-blocked-review-calls 2)))
        (db/exec-one! holder ["COMMIT"])
        (let [merged (deref merge* 20000 ::timeout)
              cancelled (deref cancel* 20000 ::timeout)
              row (review-row (:id review))]
          (t/is (not= ::timeout merged))
          (t/is (not= ::timeout cancelled))
          (if (= "merged" (:status row))
            (do
              (t/is (= "ok" (get-in merged [:result :status])) (pr-str merged))
              (t/is (th/ex-of-code? (:error cancelled) :review-merged))
              (t/is (= 1 (count (ledger-rows))))
              (t/is (= (inc before-revn) (main-revn (:id file))))
              (t/is (= "merged" (last (event-types (:id review)))))
              (t/is (some? (:merged-merge-id row))))
            (do
              (t/is (= "cancelled" (:status row)))
              (t/is (th/ex-of-code? (:error merged) :review-not-approved))
              (t/is (nil? (:error cancelled)))
              (t/is (empty? (ledger-rows)))
              (t/is (= before-revn (main-revn (:id file))))
              (t/is (= "cancelled" (last (event-types (:id review)))))))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest concurrent-merge-and-resubmit-preserve-terminal-state
  (let [{:keys [owner file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "concurrent")
        review  (approved-review! fx)
        before-revn (main-revn (:id file))
        holder  (db/open th/*pool*)]
    (try
      (db/exec-one! holder ["BEGIN"])
      (db/exec-one! holder ["SET LOCAL idle_in_transaction_session_timeout = 0"])
      (db/exec-one! holder ["SELECT id FROM logos_branch_review
                             WHERE id = ? FOR UPDATE" (:id review)])
      (let [start  (java.util.concurrent.CountDownLatch. 1)
            merge* (future (.await start)
                           (execute-merge! owner (:id review) (:generation review)))
            resubmit* (future (.await start)
                              (th/command! {::th/type :resubmit-logos-branch-review
                                            ::rpc/profile-id (:id owner)
                                            :review-id (:id review)}))]
        (.countDown start)
        (t/is (= 2 (wait-for-blocked-review-calls 2)))
        (db/exec-one! holder ["COMMIT"])
        (let [merged (deref merge* 20000 ::timeout)
              resubmitted (deref resubmit* 20000 ::timeout)
              row (review-row (:id review))]
          (t/is (not= ::timeout merged))
          (t/is (not= ::timeout resubmitted))
          (if (= "merged" (:status row))
            (do
              (t/is (= "ok" (get-in merged [:result :status])) (pr-str merged))
              (t/is (th/ex-of-code? (:error resubmitted) :review-merged))
              (t/is (= 1 (count (ledger-rows))))
              (t/is (= (inc before-revn) (main-revn (:id file))))
              (t/is (= "merged" (last (event-types (:id review)))))
              (t/is (some? (:merged-merge-id row))))
            (do
              (t/is (= "open" (:status row)))
              (t/is (= 2 (:generation row)))
              (t/is (th/ex-of-code? (:error merged) :review-generation-stale))
              (t/is (nil? (:error resubmitted)))
              (t/is (empty? (ledger-rows)))
              (t/is (= before-revn (main-revn (:id file))))
              (t/is (= "resubmitted" (last (event-types (:id review)))))))))
      (finally
        (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
        (.close holder)))))

(t/deftest concurrent-executions-serialize
  (let [{:keys [owner reviewer file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        review  (approved-review! fx)
        before  (main-revn (:id file))
        calls   (doall (repeatedly 2 #(future
                                        (execute-merge!
                                         owner (:id review) (:generation review)))))
        outs    (mapv deref calls)
        statuses (mapv #(get-in % [:result :status]) outs)
        ledger (first (ledger-rows))
        replay (first (filter #(= "already-merged" (get-in % [:result :status]))
                              outs))]
    (t/is (= 0 (count (filter :error outs))) (pr-str outs))
    (t/is (= #{"ok" "already-merged"} (set statuses)) (pr-str statuses))
    (t/is (some? (:result-snapshot-id ledger)))
    (t/is (= (:result-snapshot-id ledger)
             (get-in replay [:result :merge-snapshot-id])))
    (t/is (= (inc before) (main-revn (:id file))))
    (t/is (= 1 (count (ledger-rows))))
    (t/is (= 1 (count (filter #(= "merged" (:event-type %))
                              (exec! "SELECT event_type FROM logos_branch_review_event
                                       WHERE review_id = ?" (:id review))))))))

;; ---------------------------------------------------------------------------
;; Approval and execution stay separate
;; ---------------------------------------------------------------------------

(t/deftest approval-does-not-touch-main
  (let [{:keys [owner file branch] :as fx} (fixture)
        page-id (default-page-id (:id file))
        _       (rename-page! owner (:branch-file-id branch) page-id "one")
        before  (exec-one! "SELECT revn, modified_at FROM file WHERE id = ?"
                           (:id file))]
    (approved-review! fx)
    (t/is (= before (exec-one! "SELECT revn, modified_at FROM file WHERE id = ?"
                               (:id file))))
    (t/is (empty? (ledger-rows)))))
