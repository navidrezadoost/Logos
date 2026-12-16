;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-branch-reviews-test
  "P0-013B Branch Review & Approval foundation.

  Runs the real RPC command pipeline (schema validation, transaction wrapper
  and the native File/Project permission resolver) against the isolated test
  PostgreSQL database."
  (:require
   [app.binfile.common :as bfc]
   [app.common.features :as cfeat]
   [app.common.time :as ct]
   [app.common.types.shape :as cts]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.features.logos-main-protection :as mp]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.logos-branches :as logos]
   [backend-tests.helpers :as th]
   [clojure.test :as t]))

(t/use-fixtures :once
  (partial th/init-config [:enable-logos-branches
                           :enable-logos-organizations
                           :enable-logos-organization-projects
                           :enable-logos-branch-reviews])
  th/init-system)

(defn- reset-database
  "TRUNCATE ... CASCADE is order independent, unlike the native reset helper,
  because a RESTRICT foreign key links project to logos_organization."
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
  ([profile file-id name]
   (create-branch! profile file-id name nil))
  ([profile file-id name source-branch-id]
   (th/command! (cond-> {::th/type :create-logos-branch
                         ::rpc/profile-id (:id profile)
                         :file-id file-id
                         :name name}
                  source-branch-id (assoc :source-branch-id source-branch-id)))))

(defn- get-branches! [profile file-id]
  (th/command! {::th/type :get-logos-branches
                ::rpc/profile-id (:id profile)
                :file-id file-id}))

(defn- create-review!
  ([profile source-branch-id target-branch-id]
   (create-review! profile source-branch-id target-branch-id false))
  ([profile source-branch-id target-branch-id raw?]
   (let [data {::th/type :create-logos-branch-review
               ::rpc/profile-id (:id profile)
               :source-branch-id source-branch-id
               :target-branch-id target-branch-id}]
     (if raw?
       (th/command-raw! data)
       (th/command! data)))))

(defn- get-reviews! [profile source-branch-id]
  (th/command! {::th/type :get-logos-branch-reviews
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id}))

(defn- get-review! [profile review-id]
  (th/command! {::th/type :get-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id}))

(defn- assign-reviewer! [profile review-id email]
  (th/command! {::th/type :assign-logos-branch-review-reviewer
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :email email}))

(defn- request-changes! [profile review-id reason]
  (th/command! {::th/type :request-logos-branch-review-changes
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :reason reason}))

(defn- resubmit! [profile review-id]
  (th/command! {::th/type :resubmit-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id}))

(defn- approve! [profile review-id generation]
  (th/command! {::th/type :approve-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn- cancel! [profile review-id]
  (th/command! {::th/type :cancel-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id}))

(defn- get-preview! [profile source-branch-id target-branch-id]
  (th/command! {::th/type :get-logos-branch-merge-preview
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(defn- add-team-member!
  [team-id profile-id is-admin]
  (exec-one! "INSERT INTO team_profile_rel
                 (team_id, profile_id, is_owner, is_admin, can_edit)
              VALUES (?, ?, false, ?, true)" team-id profile-id is-admin))

(defn- grant-project!
  [project-id profile-id role]
  (let [flags (case role
                "project-owner"  [true true true]
                "project-admin"  [false true true]
                "project-editor" [false false true]
                "project-viewer" [false false false])]
    (exec-one! "INSERT INTO project_profile_rel
                   (profile_id, project_id, is_owner, is_admin, can_edit)
                VALUES (?, ?, ?, ?, ?)"
               profile-id project-id (nth flags 0) (nth flags 1) (nth flags 2))))

(defn- revoke-project-grant!
  [project-id profile-id]
  (exec-one! "DELETE FROM project_profile_rel
               WHERE project_id = ? AND profile_id = ?" project-id profile-id))

(defn- open-lock-holder
  []
  (let [conn (db/open th/*pool*)]
    (db/exec-one! conn ["SET idle_in_transaction_session_timeout = 0"])
    conn))

(defn- wait-for-blocked-backend
  [blocker-pid]
  (loop [attempt 0]
    (let [blocked-pid
          (:pid (exec-one! "SELECT pid FROM pg_stat_activity
                             WHERE datname = current_database()
                               AND ? = ANY(pg_blocking_pids(pid))
                             LIMIT 1"
                            (long blocker-pid)))]
      (cond
        (some? blocked-pid) blocked-pid
        (< attempt 80) (do (Thread/sleep 100)
                           (recur (inc attempt)))
        :else nil))))

(defn- wait-for-blocked-backends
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
        (< attempt 80) (do (Thread/sleep 100)
                           (recur (inc attempt)))
        :else blocked-count))))

(defn- create-org-project!
  [owner]
  (let [team-id (:default-team-id owner)
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name (str "Review Org " (uuid/next))}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name (str "Review Project " (uuid/next))}))]
    {:org org :project project :team-id team-id}))

(defn- default-page-id
  [file-id]
  (-> (bfc/get-file th/*system* file-id :migrate? false :realize? true)
      :data :pages first))

(defn- update-file!
  [{:keys [profile-id file-id revn vern changes]}]
  (th/command! {::th/type :update-file
                ::rpc/profile-id profile-id
                :id file-id
                :session-id (uuid/next)
                :revn revn
                :vern vern
                :features cfeat/supported-features
                :changes changes}))

(defn- apply-changes!
  [profile file-id changes]
  (let [{:keys [revn vern]} (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                                       file-id)]
    (update-file! {:profile-id (:id profile)
                   :file-id file-id
                   :revn revn
                   :vern vern
                   :changes changes})))

(defn- rename-page!
  [profile file-id page-id name]
  (apply-changes! profile file-id
                  [{:type :mod-page :id page-id :name name}]))

(defn- rename-main-page!
  "Rename a page on a protected Main the way only an approved merge may, under
  the server-owned Main write capability. Direct `update-file` is denied on a
  protected Main; fixtures that need Main to diverge after a fork use this."
  [profile file-id page-id name]
  (mp/with-capability {:file-id file-id :purpose :review-merge}
    #(rename-page! profile file-id page-id name)))

(defn- main-file-snapshot
  [file-id]
  (exec-one! "SELECT f.revn, f.modified_at, md5(fd.data) AS hash
                FROM file AS f
                JOIN file_data AS fd ON (fd.file_id = f.id AND fd.id = f.id)
               WHERE f.id = ?" file-id))

(defn- review-row
  [review-id]
  (exec-one! "SELECT * FROM logos_branch_review WHERE id = ?" review-id))

(defn- event-types
  [review-id]
  (->> (exec! "SELECT event_type FROM logos_branch_review_event
                WHERE review_id = ? ORDER BY created_at ASC, id ASC" review-id)
       (mapv :event-type)))

(defn- event-count
  [review-id]
  (:n (exec-one! "SELECT count(*) AS n FROM logos_branch_review_event
                   WHERE review_id = ?" review-id)))

(defn- review-count
  []
  (:n (exec-one! "SELECT count(*) AS n FROM logos_branch_review")))

(defn- org-fixture
  "An Organization Project with a Main file and one branch, plus the owner.
  Returns the ids the tests need."
  []
  (let [owner   (th/create-profile* 1 {:is-active true})
        {:keys [org project team-id]} (create-org-project! owner)
        file    (create-file! owner (:id project) "review-main")
        branch  (:result (create-branch! owner (:id file) "review-feature"))]
    {:owner owner :org org :project project :team-id team-id
     :file file :branch branch}))

;; ---------------------------------------------------------------------------
;; 1. Creation pins the authoritative preview context
;; ---------------------------------------------------------------------------

(t/deftest review-creation-pins-authoritative-context
  (let [{:keys [owner file branch]} (org-fixture)
        out    (create-review! owner (:id branch) (:id file))
        review (:result out)]
    (t/is (nil? (:error out)))
    (t/is (= "open" (:status review)))
    (t/is (= "open" (:effective-status review)))
    (t/is (false? (:stale? review)))
    (t/is (= 1 (:generation review)))
    (t/is (= (:id owner) (:requester-id review)))
    (t/is (nil? (:reviewer-id review)))
    (t/is (= (:id branch) (:source-branch-id review)))
    (t/is (= (:id file) (:target-branch-id review)))
    (t/is (= (:branch-file-id branch) (:source-file-id review)))
    (t/is (= (:id file) (:target-file-id review)))
    (t/is (= "fork" (:base-kind review)))
    (t/is (nil? (:merge-history-id review)))
    (t/is (some? (:base-snapshot-id review)))
    (t/is (string? (:preview-digest review)))
    (t/is (= 64 (count (:preview-digest review))))

    ;; The pinned context equals the authoritative preview.
    (let [preview (:result (get-preview! owner (:id branch) (:id file)))]
      (t/is (= (:source-revn preview) (:source-revn review)))
      (t/is (= (:target-revn preview) (:target-revn review)))
      (t/is (= (:base-revn preview) (:base-revn review)))
      (t/is (= (:digest preview) (:preview-digest review))))

    ;; Listing and reading return the same review with its history.
    (let [listed (:result (get-reviews! owner (:id branch)))]
      (t/is (= 1 (count listed)))
      (t/is (= (:id review) (:id (first listed)))))
    (let [read (:result (get-review! owner (:id review)))]
      (t/is (= (:id review) (:id read)))
      (t/is (= ["created"] (mapv :event-type (:events read))))
      (t/is (= 1 (event-count (:id review)))))))

(t/deftest concurrent-review-creation-returns-one-domain-conflict
  (let [{:keys [owner file branch]} (org-fixture)
        original-preview logos/preview-result
        first-preview   (java.util.concurrent.CountDownLatch. 1)
        second-preview  (java.util.concurrent.CountDownLatch. 1)
        release-preview (java.util.concurrent.CountDownLatch. 1)
        preview-count   (atom 0)]
    (with-redefs [logos/preview-result
                  (fn [& args]
                    (case (swap! preview-count inc)
                      1 (.countDown first-preview)
                      2 (.countDown second-preview)
                      nil)
                    (.await release-preview 10 java.util.concurrent.TimeUnit/SECONDS)
                    (apply original-preview args))]
      (let [first-call  (future
                          (create-review! owner (:id branch) (:id file)))
            entered?    (.await first-preview 5 java.util.concurrent.TimeUnit/SECONDS)
            second-call (future
                          (create-review! owner (:id branch) (:id file)))]
        (t/is entered? "the first request reaches preview")
        ;; The first transaction holds the source lock while paused in preview.
        ;; An unsynchronized implementation lets the second request reach the
        ;; same point; the fixed implementation keeps it before preview.
        (t/is (not (.await second-preview 250 java.util.concurrent.TimeUnit/MILLISECONDS))
              "the competing request waits before preview while source is locked")
        (.countDown release-preview)
        (let [results [(deref first-call 20000 ::timeout)
                       (deref second-call 20000 ::timeout)]
              success (filter :result results)
              errors  (filter :error results)
              rows    (exec! "SELECT id, generation, status
                                FROM logos_branch_review
                               WHERE source_branch_id = ? AND target_branch_id = ?"
                             (:id branch) (:id file))]
          (t/is (not-any? #{::timeout} results) (pr-str results))
          (t/is (= 1 (count success)) (pr-str results))
          (t/is (= 1 (count errors)) (pr-str results))
          (t/is (th/ex-of-code? (:error (first errors)) :review-exists)
                "the losing request returns a domain conflict, not a SQL error")
          (t/is (= [{:generation 1 :status "open"}]
                   (mapv #(select-keys % [:generation :status]) rows)))
          (t/is (= 1 (event-count (get-in (first success) [:result :id])))
                "only the winning request writes its creation event"))))))

;; ---------------------------------------------------------------------------
;; 2. Creation denials
;; ---------------------------------------------------------------------------

(t/deftest review-creation-denials
  (let [{:keys [owner org project team-id file branch]} (org-fixture)
        member  (th/create-profile* 2 {:is-active true})
        viewer  (th/create-profile* 3 {:is-active true})
        editor  (th/create-profile* 4 {:is-active true})
        other   (th/create-profile* 5 {:is-active true})]

    ;; Team membership alone is not content access.
    (add-team-member! team-id (:id member) false)
    (t/is (th/ex-of-code? (:error (create-review! member (:id branch) (:id file)))
                          :object-not-found))

    ;; A read-only Project grant cannot submit a review.
    (grant-project! (:id project) (:id viewer) "project-viewer")
    (t/is (th/ex-of-code? (:error (create-review! viewer (:id branch) (:id file)))
                          :object-not-found))

    ;; An editor can submit.
    (grant-project! (:id project) (:id editor) "project-editor")
    (let [editor-review (:result (create-review! editor (:id branch) (:id file)))]
      (t/is (= "open" (:status editor-review)))
      (t/is (= 1 (review-count))))

    ;; A non-Main target is rejected.
    (let [second-branch (:result (create-branch! owner (:id file) "second"))]
      (t/is (th/ex-of-code? (:error (create-review! owner (:id branch)
                                                    (:id second-branch)))
                            :review-target-not-main)))

    ;; A Main file of another lineage is unrelated. Persisting a Main row
    ;; requires one branch on that file.
    (let [other-file (create-file! owner (:id project) "other-main")]
      (create-branch! owner (:id other-file) "other-branch")
      (t/is (th/ex-of-code? (:error (create-review! owner (:id branch)
                                                    (:id other-file)))
                            :review-unrelated)))

    ;; A missing fork snapshot yields an explicit blocked preview.
    (let [third-branch (:result (create-branch! owner (:id file) "third"))
          snapshot-id  (:source-snapshot-id
                        (exec-one! "SELECT source_snapshot_id
                                      FROM logos_branch WHERE id = ?"
                                   (:id third-branch)))]
      ;; The fork snapshot belongs to the source file it was copied from.
      (exec-one! "UPDATE file_data SET deleted_at = now()
                   WHERE file_id = ? AND id = ?"
                 (:id file) snapshot-id)
      (t/is (th/ex-of-code? (:error (create-review! owner (:id third-branch) (:id file)))
                            :review-preview-missing-history)))

    ;; A disabled Organization denies every review operation.
    (exec-one! "UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
               (:id org))
    (t/is (th/ex-of-code? (:error (create-review! owner (:id branch) (:id file)))
                          :object-not-found))
    (t/is (th/ex-of-code? (:error (get-reviews! owner (:id branch)))
                          :object-not-found))
    (t/is (= 1 (review-count)))))

;; ---------------------------------------------------------------------------
;; 3. Reviewer assignment rules
;; ---------------------------------------------------------------------------

(t/deftest reviewer-assignment-rules
  (let [{:keys [owner project file branch]} (org-fixture)
        second  (th/create-profile* 2 {:is-active true})
        third   (th/create-profile* 3 {:is-active true})
        editor  (th/create-profile* 4 {:is-active true})
        stranger (th/create-profile* 5 {:is-active true})
        review  (:result (create-review! owner (:id branch) (:id file)))]
    (grant-project! (:id project) (:id second) "project-owner")
    (grant-project! (:id project) (:id third) "project-admin")
    (grant-project! (:id project) (:id editor) "project-editor")

    ;; Only a manager may assign.
    (t/is (th/ex-of-code? (:error (assign-reviewer! editor (:id review) (:email second)))
                          :object-not-found))

    ;; The requester cannot be the reviewer.
    (t/is (th/ex-of-code? (:error (assign-reviewer! owner (:id review) (:email owner)))
                          :review-self-assignment))

    ;; A profile without a direct grant is not eligible.
    (t/is (th/ex-of-code? (:error (assign-reviewer! owner (:id review) (:email stranger)))
                          :invalid-reviewer))

    ;; An editor grant is not review authority.
    (t/is (th/ex-of-code? (:error (assign-reviewer! owner (:id review) (:email editor)))
                          :invalid-reviewer))

    ;; Assign and reassign a manager.
    (let [assigned (:result (assign-reviewer! owner (:id review) (:email second)))]
      (t/is (= (:id second) (:reviewer-id assigned))))
    (let [reassigned (:result (assign-reviewer! owner (:id review) (:email third)))]
      (t/is (= (:id third) (:reviewer-id reassigned))))
    (t/is (= ["created" "reviewer-assigned" "reviewer-changed"]
             (event-types (:id review))))

    ;; Reassigning the same reviewer is a no-op.
    (assign-reviewer! owner (:id review) (:email third))
    (t/is (= 3 (event-count (:id review))))))

;; ---------------------------------------------------------------------------
;; 4. Approval authorization
;; ---------------------------------------------------------------------------

(t/deftest approval-authorization
  (let [{:keys [owner project file branch]} (org-fixture)
        second (th/create-profile* 2 {:is-active true})
        editor (th/create-profile* 3 {:is-active true})
        review (:result (create-review! owner (:id branch) (:id file)))]
    (grant-project! (:id project) (:id second) "project-owner")
    (grant-project! (:id project) (:id editor) "project-editor")

    ;; No reviewer assigned yet.
    (t/is (th/ex-of-code? (:error (approve! owner (:id review) 1))
                          :review-reviewer-missing))

    ;; An editor is not the assigned reviewer.
    (assign-reviewer! owner (:id review) (:email second))
    (t/is (th/ex-of-code? (:error (approve! editor (:id review) 1))
                          :review-not-assigned-reviewer))

    ;; The requester cannot approve even if a row names them as reviewer.
    (exec-one! "UPDATE logos_branch_review SET reviewer_id = ? WHERE id = ?"
               (:id owner) (:id review))
    (t/is (th/ex-of-code? (:error (approve! owner (:id review) 1))
                          :review-self-approval))

    ;; A stale generation is rejected.
    (exec-one! "UPDATE logos_branch_review SET reviewer_id = ? WHERE id = ?"
               (:id second) (:id review))
    (t/is (th/ex-of-code? (:error (approve! second (:id review) 99))
                          :review-generation-stale))

    ;; Nothing was written by the denials.
    (t/is (= "open" (:status (review-row (:id review)))))
    (t/is (nil? (:decided-at (review-row (:id review)))))
    (t/is (= 2 (event-count (:id review))))))

;; ---------------------------------------------------------------------------
;; 5. Independent reviewer approval
;; ---------------------------------------------------------------------------

(t/deftest independent-reviewer-approval
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        main-before (main-file-snapshot (:id file))
        page-id  (default-page-id (:branch-file-id branch))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id branch) page-id "Reviewed page")

    (let [review (:result (create-review! owner (:id branch) (:id file)))
          _      (assign-reviewer! owner (:id review) (:email reviewer))
          out    (approve! reviewer (:id review) 1)
          result (:result out)]
      (t/is (nil? (:error out)))
      (t/is (= "approved" (:status result)))
      (t/is (= "approved" (:effective-status result)))
      (t/is (false? (:stale? result)))
      (t/is (= (:id reviewer) (:decided-by result)))
      (t/is (some? (:decided-at result)))
      (t/is (= ["created" "reviewer-assigned" "approved"]
               (event-types (:id review))))

      ;; The approval is readable with its full history.
      (let [read (:result (get-review! owner (:id review)))]
        (t/is (= "approved" (:effective-status read)))
        (t/is (= "approved" (:event-type (last (:events read))))))

      ;; Review RPCs never mutate Main.
      (t/is (= main-before (main-file-snapshot (:id file)))))))

;; ---------------------------------------------------------------------------
;; 6. Conflicting preview blocks approval
;; ---------------------------------------------------------------------------

(t/deftest conflict-blocks-approval
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        page-id  (default-page-id (:id file))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    ;; Both sides change the same page name differently.
    (rename-page! owner (:branch-file-id branch) page-id "Branch name")
    (rename-main-page! owner (:id file) page-id "Main name")

    ;; Creation is allowed with conflicts.
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (t/is (= "open" (:status review)))
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [out (approve! reviewer (:id review) 1)]
        (t/is (th/ex-of-code? (:error out) :review-preview-conflict)))
      (t/is (= "open" (:status (review-row (:id review)))))
      (t/is (nil? (:decided-at (review-row (:id review)))))
      ;; Only created + assigned events exist; the failed approval wrote none.
      (t/is (= 2 (event-count (:id review)))))))

;; ---------------------------------------------------------------------------
;; 7. Stale source or target invalidates approval
;; ---------------------------------------------------------------------------

(t/deftest stale-source-and-target-invalidate-approval
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        page-id  (default-page-id (:branch-file-id branch))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id branch) page-id "First")

    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))

      ;; The source advances before approval.
      (rename-page! owner (:branch-file-id branch) page-id "Second")
      (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                            :review-stale))
      (t/is (= "open" (:status (review-row (:id review)))))

      ;; Resubmitting pins the new revision and allows approval.
      (let [resubmitted (:result (resubmit! owner (:id review)))]
        (t/is (= 2 (:generation resubmitted)))
        (t/is (= "open" (:status resubmitted))))
      (t/is (nil? (:error (approve! reviewer (:id review) 2))))

      ;; A later source change makes the approval stale.
      (rename-page! owner (:branch-file-id branch) page-id "Third")
      (let [read (:result (get-review! owner (:id review)))]
        (t/is (= "approved" (:status read)))
        (t/is (= "stale" (:effective-status read)))
        (t/is (true? (:stale? read)))
        (t/is (some #{"source-advanced"} (:blockers read)))))))

;; ---------------------------------------------------------------------------
;; 8. Merge-history change invalidates approval
;; ---------------------------------------------------------------------------

(t/deftest merge-history-change-invalidates-approval
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        review   (:result (create-review! owner (:id branch) (:id file)))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (assign-reviewer! owner (:id review) (:email reviewer))

    ;; Simulate an integration checkpoint for the pair (a future Main merge
    ;; would create this row). The pinned base is the fork snapshot, so the
    ;; approval must be rejected as stale.
    (exec-one! "INSERT INTO logos_branch_merge
                  (id, file_id, source_branch_id, target_branch_id,
                   source_file_id, target_file_id, source_revn, target_revn,
                   base_revn, base_kind, base_merge_id, base_snapshot_id,
                   checkpoint_snapshot_id, new_target_revn, kind, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'fork', NULL, ?, ?, ?, 'no-op', ?)"
               (uuid/next) (:id file) (:id branch) (:id file)
               (:branch-file-id branch) (:id file)
               (:source-revn review) (:target-revn review) (:base-revn review)
               (:base-snapshot-id review) (:base-snapshot-id review)
               (:target-revn review) (:id owner))

    (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                          :review-stale))
    (let [read (:result (get-review! owner (:id review)))]
      (t/is (= "open" (:status read)))
      (t/is (some #{"merge-history-changed"} (:blockers read)))
      (t/is (some #{"base-kind-changed"} (:blockers read))))))

;; ---------------------------------------------------------------------------
;; 9. Request changes and resubmission require a fresh approval
;; ---------------------------------------------------------------------------

(t/deftest request-changes-and-resubmission
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        page-id  (default-page-id (:branch-file-id branch))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id branch) page-id "v1")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (t/is (nil? (:error (approve! reviewer (:id review) 1))))

      ;; Requesting changes replaces the approval with a decision.
      (let [changed (:result (request-changes! reviewer (:id review) "Needs work"))]
        (t/is (= "changes-requested" (:status changed)))
        (t/is (= "changes-requested" (:effective-status changed)))
        (t/is (= (:id reviewer) (:decided-by changed))))
      (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                            :review-not-open))

      ;; Only the assigned reviewer may request changes.
      (t/is (th/ex-of-code? (:error (request-changes! owner (:id review) "nope"))
                            :review-not-assigned-reviewer))

      ;; Resubmission starts a new generation and clears the old approval.
      (rename-page! owner (:branch-file-id branch) page-id "v2")
      (let [resubmitted (:result (resubmit! owner (:id review)))]
        (t/is (= 2 (:generation resubmitted)))
        (t/is (= "open" (:status resubmitted)))
        (t/is (nil? (:decided-at resubmitted))))
      (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                            :review-generation-stale))
      (t/is (nil? (:error (approve! reviewer (:id review) 2))))
      (t/is (= ["created" "reviewer-assigned" "approved" "changes-requested"
                "resubmitted" "approved"]
               (event-types (:id review)))))))

;; ---------------------------------------------------------------------------
;; 10. Grant revocation invalidates reviewer eligibility
;; ---------------------------------------------------------------------------

(t/deftest grant-revocation-invalidates-reviewer
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})]
    (grant-project! (:id project) (:id reviewer) "project-owner")

    ;; An approved review becomes stale once the reviewer loses the grant.
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (t/is (nil? (:error (approve! reviewer (:id review) 1))))
      (revoke-project-grant! (:id project) (:id reviewer))
      (let [read (:result (get-review! owner (:id review)))]
        (t/is (= "stale" (:effective-status read)))
        (t/is (some #{"reviewer-ineligible"} (:blockers read)))))

    ;; A revoked reviewer loses read access, so approval fails closed.
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (let [second-branch (:result (create-branch! owner (:id file) "revoked"))
          review        (:result (create-review! owner (:id second-branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (revoke-project-grant! (:id project) (:id reviewer))
      (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                            :object-not-found))
      (t/is (= "open" (:status (review-row (:id review))))))

    ;; A reviewer downgraded to a read-only grant can still read the review
    ;; but is no longer eligible to approve.
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (let [third-branch (:result (create-branch! owner (:id file) "downgraded"))
          review       (:result (create-review! owner (:id third-branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (exec-one! "UPDATE project_profile_rel
                     SET is_owner = false, is_admin = false, can_edit = false
                   WHERE project_id = ? AND profile_id = ?"
                 (:id project) (:id reviewer))
      (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                            :review-reviewer-ineligible))
      (t/is (= "open" (:status (review-row (:id review))))))))

(t/deftest reviewer-demoted-while-approval-waits-for-file-lock-is-denied
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})]
    (grant-project! (:id project) (:id reviewer) "project-admin")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [holder (open-lock-holder)]
        (try
          (db/exec-one! holder ["BEGIN"])
          (db/xact-lock! holder (:source-file-id review))
          (let [holder-pid (:pid (db/exec-one! holder
                                               ["SELECT pg_backend_pid() AS pid"]))
                approval  (future (approve! reviewer (:id review)
                                             (:generation review)))
                blocked-pid (wait-for-blocked-backend holder-pid)
                demoted (th/command! {::th/type :update-logos-organization-project-grant
                                      ::rpc/profile-id (:id owner)
                                      :project-id (:id project)
                                      :email (:email reviewer)
                                      :role "project-viewer"})]
            (t/is (some? blocked-pid)
                  "approval is waiting on the held file advisory lock")
            (t/is (nil? (:error demoted)) (pr-str demoted))
            (t/is (= {:is-owner false :is-admin false :can-edit false}
                     (exec-one! "SELECT is_owner, is_admin, can_edit
                                   FROM project_profile_rel
                                  WHERE project_id = ? AND profile_id = ?"
                                (:id project) (:id reviewer)))
                  "the assigned reviewer keeps read access but loses approval authority")
            (db/exec-one! holder ["COMMIT"])
            (let [result (deref approval 20000 ::timeout)]
              (t/is (not= ::timeout result))
              (t/is (th/ex-of-code? (:error result) :review-reviewer-ineligible)
                    "approval rechecks reviewer eligibility after waiting")
              (t/is (= "open" (:status (review-row (:id review))))
                    "the review remains open after denied approval")
              (t/is (= ["created" "reviewer-assigned"]
                       (event-types (:id review)))
                    "a denied approval does not append an approval event")))
          (finally
            (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
            (.close holder)))))))

(t/deftest concurrent-approval-and-resubmission-preserve-generation
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [holder (open-lock-holder)]
        (try
          (db/exec-one! holder ["BEGIN"])
          (db/exec-one! holder ["SELECT id FROM logos_branch_review
                                 WHERE id = ? FOR UPDATE"
                               (:id review)])
          (let [start        (java.util.concurrent.CountDownLatch. 1)
                approval   (future (.await start)
                                   (approve! reviewer (:id review) 1))
                resubmission (future (.await start)
                                     (resubmit! owner (:id review)))]
            (.countDown start)
            (t/is (= 2 (wait-for-blocked-backends 2))
                  "both state changes wait on the same review row lock")
            (db/exec-one! holder ["COMMIT"])
            (let [approved (deref approval 20000 ::timeout)
                  resubmitted (deref resubmission 20000 ::timeout)
                  final-review (review-row (:id review))
                  expected-events (if (nil? (:error approved))
                                    ["created" "reviewer-assigned" "approved" "resubmitted"]
                                    ["created" "reviewer-assigned" "resubmitted"])]
              (t/is (not= ::timeout approved))
              (t/is (not= ::timeout resubmitted))
              (t/is (nil? (:error resubmitted)) (pr-str resubmitted))
              (when (:error approved)
                (t/is (th/ex-of-code? (:error approved) :review-generation-stale)))
              (t/is (= "open" (:status final-review)))
              (t/is (= 2 (:generation final-review)))
              (t/is (nil? (:decided-at final-review)))
              (t/is (= expected-events (event-types (:id review))))))
          (finally
            (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
            (.close holder)))))))

(t/deftest concurrent-approval-and-cancellation-leave-review-cancelled
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [holder (open-lock-holder)]
        (try
          (db/exec-one! holder ["BEGIN"])
          (db/exec-one! holder ["SELECT id FROM logos_branch_review
                                 WHERE id = ? FOR UPDATE"
                               (:id review)])
          (let [start        (java.util.concurrent.CountDownLatch. 1)
                approval   (future (.await start)
                                   (approve! reviewer (:id review) 1))
                cancellation (future (.await start)
                                     (cancel! owner (:id review)))]
            (.countDown start)
            (t/is (= 2 (wait-for-blocked-backends 2))
                  "both state changes wait on the same review row lock")
            (db/exec-one! holder ["COMMIT"])
            (let [approved (deref approval 20000 ::timeout)
                  cancelled (deref cancellation 20000 ::timeout)
                  final-review (review-row (:id review))
                  events (event-types (:id review))]
              (t/is (not= ::timeout approved))
              (t/is (not= ::timeout cancelled))
              (t/is (nil? (:error cancelled)) (pr-str cancelled))
              (when (:error approved)
                (t/is (th/ex-of-code? (:error approved) :review-cancelled)))
              (t/is (= "cancelled" (:status final-review)))
              (t/is (= "cancelled" (last events)))
              (t/is (or (= ["created" "reviewer-assigned" "cancelled"] events)
                        (= ["created" "reviewer-assigned" "approved" "cancelled"]
                           events)))))
          (finally
            (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
            (.close holder)))))))

;; ---------------------------------------------------------------------------
;; 11. Archived branch and inactive Organization
;; ---------------------------------------------------------------------------

(t/deftest archived-branch-and-inactive-organization
  (let [{:keys [owner org project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (t/is (nil? (:error (approve! reviewer (:id review) 1))))

      ;; Archiving the source branch blocks new actions and stales approval.
      (exec-one! "UPDATE logos_branch SET status = 'archived' WHERE id = ?"
                 (:id branch))
      (let [read (:result (get-review! owner (:id review)))]
        (t/is (= "stale" (:effective-status read)))
        (t/is (some #{"source-inactive"} (:blockers read))))
      (let [second-branch (:result (create-branch! owner (:id file) "archived-src"))]
        (exec-one! "UPDATE logos_branch SET status = 'archived' WHERE id = ?"
                   (:id second-branch))
        (t/is (th/ex-of-code? (:error (create-review! owner (:id second-branch)
                                                      (:id file)))
                              :review-inactive)))

      ;; A disabled Organization fails closed for every review command.
      (exec-one! "UPDATE logos_organization SET status = 'disabled' WHERE id = ?"
                 (:id org))
      (t/is (th/ex-of-code? (:error (get-review! owner (:id review)))
                            :object-not-found))
      (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                            :object-not-found))
      ;; No review row was deleted or rewritten by the denial.
      (t/is (= 1 (:n (exec-one! "SELECT count(*) AS n FROM logos_branch_review
                                  WHERE id = ?" (:id review))))))))

;; ---------------------------------------------------------------------------
;; 12. Concurrent mutation and approval fail safely
;; ---------------------------------------------------------------------------

(t/deftest concurrent-mutation-and-approval-fail-safely
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        page-id  (default-page-id (:branch-file-id branch))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id branch) page-id "before")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))

      ;; A concurrent edit lands between submission and approval.
      (rename-page! owner (:branch-file-id branch) page-id "concurrent")
      (let [out (approve! reviewer (:id review) 1)]
        (t/is (th/ex-of-code? (:error out) :review-stale)))
      (t/is (= "open" (:status (review-row (:id review)))))
      (t/is (nil? (:decided-at (review-row (:id review)))))
      (t/is (= 2 (event-count (:id review)))))))

;; ---------------------------------------------------------------------------
;; 13. Transition failures roll back completely
;; ---------------------------------------------------------------------------

(t/deftest transition-failure-rolls-back
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        page-id  (default-page-id (:id file))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id branch) page-id "branch")
    (rename-main-page! owner (:id file) page-id "main")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (let [before (review-row (:id review))
            events (event-count (:id review))]
        (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                              :review-preview-conflict))
        (t/is (= before (review-row (:id review))))
        (t/is (= events (event-count (:id review))))))))

;; ---------------------------------------------------------------------------
;; 14. Audit props and decision history
;; ---------------------------------------------------------------------------

(t/deftest audit-and-decision-history
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (let [raw    (create-review! owner (:id branch) (:id file) true)
          props  (:app.loggers.audit/props (meta raw))]
      (t/is (some? props))
      (t/is (= (:id branch) (:source-branch-id props)))
      (t/is (= (:id file) (:target-branch-id props)))
      (t/is (= 1 (:generation props)))
      (t/is (string? (:preview-digest props))))

    (let [review (:result (get-reviews! owner (:id branch)))
          review (first review)]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (approve! reviewer (:id review) 1)
      (let [read (:result (get-review! owner (:id review)))
            evs  (:events read)]
        (t/is (= ["created" "reviewer-assigned" "approved"]
                 (mapv :event-type evs)))
        (t/is (= [nil "open" "open"] (mapv :from-status evs)))
        (t/is (= ["open" "open" "approved"] (mapv :to-status evs)))
        (t/is (= (:id owner) (:actor-id (first evs))))
        (t/is (= (:id reviewer) (:actor-id (last evs))))
        (t/is (every? #(some? (:preview-digest %)) evs))))))

;; ---------------------------------------------------------------------------
;; 15. Main content and revision remain unchanged
;; ---------------------------------------------------------------------------

(t/deftest main-content-unchanged
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        before   (main-file-snapshot (:id file))
        page-id  (default-page-id (:branch-file-id branch))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id branch) page-id "branch only")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (approve! reviewer (:id review) 1)
      (request-changes! reviewer (:id review) "again")
      (resubmit! owner (:id review))
      (approve! reviewer (:id review) 2)
      (cancel! owner (:id review)))
    (t/is (= before (main-file-snapshot (:id file))))))

;; ---------------------------------------------------------------------------
;; 16. Feature flag OFF preserves legacy behavior
;; ---------------------------------------------------------------------------

(t/deftest feature-flag-off
  (let [{:keys [owner file branch]} (org-fixture)]
    (with-redefs [cf/flags (disj cf/flags :logos-branch-reviews)]
      (t/is (th/ex-of-code? (:error (create-review! owner (:id branch) (:id file)))
                            :feature-disabled))
      (t/is (th/ex-of-code? (:error (get-reviews! owner (:id branch)))
                            :feature-disabled))
      (t/is (zero? (review-count))))
    ;; Branch behavior itself is unchanged.
    (t/is (= 2 (count (:result (get-branches! owner (:id file))))))))

;; ---------------------------------------------------------------------------
;; 18. Merge-history safeguards
;; ---------------------------------------------------------------------------

(defn- merge!
  [profile source-branch-id target-branch-id]
  (let [preview (:result (get-preview! profile source-branch-id target-branch-id))]
    (th/command! {::th/type :merge-logos-branch
                  ::rpc/profile-id (:id profile)
                  :source-branch-id source-branch-id
                  :target-branch-id target-branch-id
                  :source-revn (:source-revn preview)
                  :target-revn (:target-revn preview)
                  :base-revn (:base-revn preview)
                  :preview-digest (:digest preview)})))

(defn- insert-noop-merge!
  [file-id source-branch-id target-branch-id source-file-id target-file-id
   source-revn target-revn base-revn base-snapshot-id created-at]
  (let [id (uuid/next)]
    (exec-one! "INSERT INTO logos_branch_merge
                  (id, file_id, source_branch_id, target_branch_id,
                   source_file_id, target_file_id, source_revn, target_revn,
                   base_revn, base_kind, base_merge_id, base_snapshot_id,
                   checkpoint_snapshot_id, new_target_revn, kind, created_by,
                   created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'fork', NULL, ?, ?, ?,
                        'no-op', NULL, ?)"
               id file-id source-branch-id target-branch-id
               source-file-id target-file-id source-revn target-revn
               base-revn base-snapshot-id base-snapshot-id target-revn
               created-at)
    id))

(t/deftest rapid-merge-history-ordering-is-deterministic
  (let [{:keys [file branch]} (org-fixture)
        snapshot-id (:source-snapshot-id
                     (exec-one! "SELECT source_snapshot_id FROM logos_branch
                                  WHERE id = ?" (:id branch)))
        timestamp   (ct/now)
        id1 (insert-noop-merge! (:id file) (:id branch) (:id file)
                                (:branch-file-id branch) (:id file)
                                1 0 0 snapshot-id timestamp)
        id2 (insert-noop-merge! (:id file) (:id branch) (:id file)
                                (:branch-file-id branch) (:id file)
                                2 0 0 snapshot-id timestamp)
        expected (if (neg? (compare (str id1) (str id2))) id2 id1)
        ctx1 (logos/get-pair-context th/*pool* (:id branch) (:id file))
        ctx2 (logos/get-pair-context th/*pool* (:id branch) (:id file))]
    ;; Equal timestamps must still resolve one deterministic latest row.
    (t/is (= expected (:merge-history-id ctx1)))
    (t/is (= (:merge-history-id ctx1) (:merge-history-id ctx2)))
    (t/is (= "merge" (:base-kind ctx1)))))

(t/deftest three-branch-history-blocks-unprovable-base
  (let [{:keys [owner project file branch]} (org-fixture)
        other   (:result (create-branch! owner (:id file) "other"))
        third   (:result (create-branch! owner (:id file) "third"))
        fourth  (:result (create-branch! owner (:id file) "fourth"))
        reviewer (th/create-profile* 2 {:is-active true})
        page-id  (default-page-id (:id file))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id third) page-id "Third content")
    (rename-page! owner (:branch-file-id fourth) page-id "Fourth content")

    ;; Only one side integrates changes from a third branch: the fork base is
    ;; still the provable common ancestor.
    (t/is (= "ok" (:status (:result (merge! owner (:id third) (:id branch))))))
    (t/is (= "ok" (:status (:result (get-preview! owner (:id branch) (:id file))))))

    ;; Both sides integrate different third branches, so the pair's shared
    ;; base cannot be proven from the ledger.
    (t/is (= "ok" (:status (:result (merge! owner (:id fourth) (:id other))))))
    (let [preview (:result (get-preview! owner (:id branch) (:id other)))]
      (t/is (= "unsafe-base" (:status preview))))

    ;; A Main-target review whose recoverable base disappears cannot be
    ;; approved: the base is no longer provable.
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (exec-one! "UPDATE file_data SET deleted_at = now()
                   WHERE file_id = ? AND id = ?"
                 (:id file) (:base-snapshot-id review))
      (t/is (th/ex-of-code? (:error (approve! reviewer (:id review) 1))
                            :review-base-missing-history))
      (t/is (= "open" (:status (review-row (:id review))))))))

;; ---------------------------------------------------------------------------
;; 17. Standalone Project compatibility
;; ---------------------------------------------------------------------------

(t/deftest standalone-project-compatibility
  (let [owner   (th/create-profile* 1 {:is-active true})
        editor  (th/create-profile* 2 {:is-active true})
        admin   (th/create-profile* 3 {:is-active true})
        team-id (:default-team-id owner)
        project-id (:default-project-id owner)
        file    (create-file! owner project-id "standalone-main")
        branch  (:result (create-branch! owner (:id file) "standalone-feature"))]
    (add-team-member! team-id (:id editor) false)
    (add-team-member! team-id (:id admin) true)
    (grant-project! project-id (:id editor) "project-editor")
    (grant-project! project-id (:id admin) "project-admin")

    ;; The editor can submit a review.
    (let [review (:result (create-review! editor (:id branch) (:id file)))]
      (t/is (= "open" (:status review)))
      (t/is (= (:id editor) (:requester-id review)))

      ;; The editor cannot assign a reviewer.
      (t/is (th/ex-of-code? (:error (assign-reviewer! editor (:id review) (:email admin)))
                            :object-not-found))

      ;; A native Team admin holds project review authority.
      (t/is (nil? (:error (assign-reviewer! owner (:id review) (:email admin)))))
      (t/is (nil? (:error (approve! admin (:id review) 1))))
      (t/is (= "approved" (:status (:result (get-review! editor (:id review)))))))

    ;; Standalone branch listing and native file behavior are unchanged.
    (t/is (= 2 (count (:result (get-branches! owner (:id file))))))))

;; ---------------------------------------------------------------------------
;; R1 Design Review — feedback bound to identifiable design context
;;
;; A review decision alone records an approval; it does not record what the
;; reviewer saw. These tests prove that native comment threads (anchored to a
;; page, point and frame) can be attached to a review, persist, are recoverable
;; through the normal comment read path, carry the submission generation they
;; were raised against, and cannot be written by an unauthorized caller or
;; against a terminal review.
;; ---------------------------------------------------------------------------

(defn- create-comment-thread!
  ([profile file-id page-id content]
   (create-comment-thread! profile file-id page-id content nil))
  ([profile file-id page-id content review-id]
   (th/command! (cond-> {::th/type :create-comment-thread
                         ::rpc/profile-id (:id profile)
                         :file-id file-id
                         :page-id page-id
                         :frame-id uuid/zero
                         :position {:x 12 :y 24}
                         :content content}
                  review-id (assoc :review-id review-id)))))

(defn- get-comment-threads! [profile file-id]
  (th/command! {::th/type :get-comment-threads
                ::rpc/profile-id (:id profile)
                :file-id file-id}))

(defn- thread-row [thread-id]
  (exec-one! "SELECT * FROM comment_thread WHERE id = ?" thread-id))

(t/deftest review-feedback-binds-to-reviewed-revision
  (let [{:keys [owner file branch]} (org-fixture)
        page-id (default-page-id (:branch-file-id branch))
        review  (:result (create-review! owner (:id branch) (:id file)))
        out     (create-comment-thread! owner (:branch-file-id branch) page-id
                                        "Move this title up" (:id review))
        thread  (:result out)]
    (t/is (nil? (:error out)))
    (t/is (uuid? (:id thread)))

    ;; The thread records the review and the submission generation it targets.
    (let [row (thread-row (:id thread))]
      (t/is (= (:id review) (:review-id row)))
      (t/is (= 1 (:review-generation row)))
      (t/is (= page-id (:page-id row))))

    ;; Feedback is recoverable through the native comment read path, with its
    ;; review binding and design context intact.
    (let [threads (:result (get-comment-threads! owner (:branch-file-id branch)))
          found   (first (filter #(= (:id thread) (:id %)) threads))]
      (t/is (some? found))
      (t/is (= (:id review) (:review-id found)))
      (t/is (= 1 (:review-generation found)))
      (t/is (= page-id (:page-id found)))
      (t/is (= "Move this title up" (:content found))))))

(t/deftest review-feedback-rejects-wrong-revision
  (let [{:keys [owner file branch]} (org-fixture)
        page-id (default-page-id (:branch-file-id branch))
        review  (:result (create-review! owner (:id branch) (:id file)))
        ;; Pointing a review thread at Main instead of the reviewed branch
        ;; working file is rejected.
        out     (create-comment-thread! owner (:id file) page-id
                                        "on the wrong file" (:id review))]
    (t/is (th/ex-of-code? (:error out) :review-feedback-wrong-file))))

(t/deftest review-feedback-rejects-non-reviewer
  (let [{:keys [owner project file branch]} (org-fixture)
        viewer  (th/create-profile* 5 {:is-active true})
        page-id (default-page-id (:branch-file-id branch))
        review  (:result (create-review! owner (:id branch) (:id file)))]
    (grant-project! (:id project) (:id viewer) "project-viewer")

    ;; A project viewer may post an ordinary comment on the branch file...
    (t/is (nil? (:error (create-comment-thread! viewer (:branch-file-id branch)
                                                page-id "ordinary note"))))
    ;; ...but may not attach review feedback: not the requester, reviewer or a
    ;; project owner/admin, so the review resolves to not-found.
    (t/is (th/ex-of-code? (:error (create-comment-thread! viewer (:branch-file-id branch)
                                                          page-id "review note" (:id review)))
                          :object-not-found))))

(t/deftest review-feedback-rejects-terminal-review
  (let [{:keys [owner file branch]} (org-fixture)
        page-id (default-page-id (:branch-file-id branch))
        review  (:result (create-review! owner (:id branch) (:id file)))]
    (cancel! owner (:id review))
    (t/is (th/ex-of-code? (:error (create-comment-thread! owner (:branch-file-id branch)
                                                          page-id "too late" (:id review)))
                          :review-not-open))))

(t/deftest review-feedback-generation-tracks-resubmission
  (let [{:keys [owner project file branch]} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        page-id  (default-page-id (:branch-file-id branch))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (rename-page! owner (:branch-file-id branch) page-id "v1")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))

      (let [t1 (:result (create-comment-thread! reviewer (:branch-file-id branch)
                                                page-id "first pass" (:id review)))]
        (t/is (= 1 (:review-generation (thread-row (:id t1))))))

      (request-changes! reviewer (:id review) "needs work")
      (rename-page! owner (:branch-file-id branch) page-id "v2")
      (resubmit! owner (:id review))

      (let [t2 (:result (create-comment-thread! reviewer (:branch-file-id branch)
                                                page-id "second pass" (:id review)))]
        (t/is (= 2 (:review-generation (thread-row (:id t2))))))

      ;; Both feedback threads remain, distinguishable by generation, so the
      ;; feedback raised against the reviewed revision is not confused with
      ;; feedback raised after the branch was edited and resubmitted.
      (let [gens (->> (exec! "SELECT review_generation FROM comment_thread
                               WHERE review_id = ?
                               ORDER BY review_generation ASC, created_at ASC"
                             (:id review))
                      (mapv :review-generation))]
        (t/is (= [1 2] gens))))))

;; ---------------------------------------------------------------------------
;; R2 Handoff — developer handoff bound to an approved design revision
;; ---------------------------------------------------------------------------

(defn- create-handoff!
  ([profile review-id spec]
   (create-handoff! profile review-id spec nil nil))
  ([profile review-id spec artifact-status artifact-reference]
   (th/command! (cond-> {::th/type :create-logos-branch-handoff
                         ::rpc/profile-id (:id profile)
                         :review-id review-id
                         :spec spec}
                  artifact-status (assoc :artifact-status artifact-status)
                  artifact-reference (assoc :artifact-reference artifact-reference)))))

(defn- assign-handoff-developer! [profile handoff-id email]
  (th/command! {::th/type :assign-logos-branch-handoff-developer
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id
                :email email}))

(defn- acknowledge-handoff! [profile handoff-id]
  (th/command! {::th/type :acknowledge-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id}))

(defn- accept-handoff! [profile handoff-id]
  (th/command! {::th/type :accept-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id}))

(defn- cancel-handoff! [profile handoff-id]
  (th/command! {::th/type :cancel-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id}))

(defn- get-handoff! [profile handoff-id]
  (th/command! {::th/type :get-logos-branch-handoff
                ::rpc/profile-id (:id profile)
                :handoff-id handoff-id}))

(defn- get-handoffs! [profile review-id]
  (th/command! {::th/type :get-logos-branch-handoffs
                ::rpc/profile-id (:id profile)
                :review-id review-id}))

(defn- handoff-row [handoff-id]
  (exec-one! "SELECT * FROM logos_branch_handoff WHERE id = ?" handoff-id))

(defn- handoff-events [handoff-id]
  (exec! "SELECT * FROM logos_branch_handoff_event
           WHERE handoff_id = ? ORDER BY created_at ASC, id ASC"
         handoff-id))

(defn- approved-review-fixture
  "An approved review on a branch that has a real revision, plus the reviewer
  and a developer profile with project access."
  []
  (let [{:keys [owner project file branch] :as base} (org-fixture)
        reviewer (th/create-profile* 2 {:is-active true})
        developer (th/create-profile* 3 {:is-active true})
        page-id  (default-page-id (:branch-file-id branch))]
    (grant-project! (:id project) (:id reviewer) "project-owner")
    (grant-project! (:id project) (:id developer) "project-editor")
    (rename-page! owner (:branch-file-id branch) page-id "reviewed")
    (let [review (:result (create-review! owner (:id branch) (:id file)))]
      (assign-reviewer! owner (:id review) (:email reviewer))
      (t/is (nil? (:error (approve! reviewer (:id review) 1))))
      (assoc base :reviewer reviewer :developer developer
             :page-id page-id :review review))))

(t/deftest handoff-binds-to-approved-review-and-acknowledges
  (let [{:keys [owner reviewer developer review branch file]} (approved-review-fixture)
        out     (create-handoff! owner (:id review)
                                 "Implement the reviewed header layout")
        handoff (:result out)]
    (t/is (nil? (:error out)))
    ;; The handoff pins the exact approved revision, not a client value.
    (t/is (= (:id review) (:review-id handoff)))
    (t/is (= (:id branch) (:source-branch-id handoff)))
    (t/is (= (:generation review) (:generation handoff)))
    (t/is (= (:source-revn review) (:source-revn handoff)))
    (t/is (= (:preview-digest review) (:preview-digest handoff)))
    (t/is (= "draft" (:status handoff)))
    (t/is (= "not-verified" (:artifact-status handoff)))
    (t/is (false? (:stale? handoff)))

    ;; Assign the developer: draft -> requested.
    (let [assigned (:result (assign-handoff-developer! owner (:id handoff)
                                                       (:email developer)))]
      (t/is (= "requested" (:status assigned)))
      (t/is (= (:id developer) (:developer-id assigned))))

    ;; The developer acknowledges explicitly.
    (let [acked (:result (acknowledge-handoff! developer (:id handoff)))]
      (t/is (= "acknowledged" (:status acked)))
      (t/is (= (:id developer) (:acknowledged-by acked)))
      (t/is (some? (:acknowledged-at acked))))

    ;; Reload: the handoff is recoverable with its traceability intact.
    (let [reloaded (:result (get-handoff! owner (:id handoff)))]
      (t/is (= "acknowledged" (:status reloaded)))
      (t/is (= "acknowledged" (:effective-status reloaded)))
      (t/is (= "Implement the reviewed header layout" (:spec reloaded)))
      (t/is (= (:id review) (:review-id reloaded))))

    ;; Listing by review returns it.
    (t/is (= [(:id handoff)]
             (mapv :id (:result (get-handoffs! owner (:id review))))))

    ;; Acknowledging a handoff never merges: the review stays approved.
    (t/is (= "approved" (:status (:result (get-review! owner (:id review))))))))

(t/deftest handoff-requires-approved-review
  (let [{:keys [owner file branch]} (org-fixture)
        review (:result (create-review! owner (:id branch) (:id file)))]
    ;; An open (not approved) review cannot seed a handoff.
    (t/is (th/ex-of-code? (:error (create-handoff! owner (:id review) "spec"))
                          :handoff-review-not-approved))))

(t/deftest handoff-stale-after-branch-edit
  (let [{:keys [owner developer review branch page-id]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))
        _       (assign-handoff-developer! owner (:id handoff) (:email developer))
        ;; The branch advances after approval, so it no longer matches what the
        ;; review approved.
        _       (rename-page! owner (:branch-file-id branch) page-id "edited")]
    (let [reloaded (:result (get-handoff! owner (:id handoff)))]
      (t/is (true? (:stale? reloaded)))
      (t/is (= "stale" (:effective-status reloaded)))
      (t/is (some #{"review-stale"} (:blockers reloaded))))
    ;; A stale handoff cannot be acknowledged.
    (t/is (th/ex-of-code? (:error (acknowledge-handoff! developer (:id handoff)))
                          :handoff-stale))))

(t/deftest handoff-invalid-access
  (let [{:keys [owner project developer review]} (approved-review-fixture)
        viewer  (th/create-profile* 7 {:is-active true})
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (grant-project! (:id project) (:id viewer) "project-viewer")
    ;; A viewer is neither the requester nor a manager: cannot create a handoff.
    (t/is (th/ex-of-code? (:error (create-handoff! viewer (:id review) "spec"))
                          :object-not-found))
    ;; A caller who is not the assigned developer cannot acknowledge.
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (t/is (th/ex-of-code? (:error (acknowledge-handoff! viewer (:id handoff)))
                          :object-not-found))))

(t/deftest handoff-acceptance-is-explicit-and-developer-only
  (let [{:keys [owner reviewer developer review]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    ;; Assignment and management authority do not substitute for developer
    ;; acknowledgment and acceptance.
    (t/is (th/ex-of-code? (:error (accept-handoff! owner (:id handoff)))
                          :object-not-found))
    (t/is (th/ex-of-code? (:error (accept-handoff! developer (:id handoff)))
                          :handoff-not-acknowledged))
    (acknowledge-handoff! developer (:id handoff))
    (let [accepted (:result (accept-handoff! developer (:id handoff)))
          events   (handoff-events (:id handoff))
          row      (handoff-row (:id handoff))]
      (t/is (= "accepted" (:status accepted)))
      (t/is (= "accepted" (:effective-status accepted)))
      (t/is (= (:id developer) (:accepted-by row)))
      (t/is (some? (:accepted-at row)))
      (t/is (= ["created" "developer-assigned" "acknowledged" "accepted"]
               (mapv :event-type events)))
      (t/is (= (:id developer) (:actor-id (last events))))
      (t/is (= (:id developer) (:to-developer-id (last events))))
      ;; Acceptance is an idempotent retry and does not add a second decision.
      (t/is (= "accepted" (:status (:result (accept-handoff! developer (:id handoff))))))
      (t/is (= 4 (count (handoff-events (:id handoff)))))
      (t/is (th/ex-of-code? (:error (assign-handoff-developer! owner
                                                                  (:id handoff)
                                                                  (:email reviewer)))
                            :handoff-not-assignable)))))

(t/deftest accepted-handoff-cannot-be-cancelled
  (let [{:keys [owner developer review]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (acknowledge-handoff! developer (:id handoff))
    (accept-handoff! developer (:id handoff))
    (let [events-before (handoff-events (:id handoff))
          out (cancel-handoff! owner (:id handoff))]
      (t/is (th/ex-of-code? (:error out) :handoff-terminal))
      (t/is (= "accepted" (:status (handoff-row (:id handoff)))))
      (t/is (= events-before (handoff-events (:id handoff)))))))

(t/deftest handoff-cancellation-works-from-draft-and-requested
  (let [{:keys [owner reviewer developer review]} (approved-review-fixture)
        draft (:result (create-handoff! owner (:id review) "draft"))]
    (t/is (= "cancelled" (:status (:result (cancel-handoff! owner (:id draft))))))
    (let [replacement (:result (create-handoff! owner (:id review) "requested"))]
      (let [requested (:result (assign-handoff-developer! owner (:id replacement)
                                                          (:email developer)))]
        (t/is (= "requested" (:status requested))))
      (t/is (= "cancelled"
               (:status (:result (cancel-handoff! reviewer (:id replacement))))))
      (let [acknowledged (:result (create-handoff! owner (:id review) "acknowledged"))]
        (assign-handoff-developer! owner (:id acknowledged) (:email developer))
        (acknowledge-handoff! developer (:id acknowledged))
        (t/is (= "acknowledged" (:status (handoff-row (:id acknowledged)))))
        (t/is (= "cancelled"
                 (:status (:result (cancel-handoff! owner (:id acknowledged))))))))))

(t/deftest cancellation-racing-with-acknowledgment-remains-terminal
  (let [{:keys [owner developer review]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (let [holder (open-lock-holder)]
      (try
        (db/exec-one! holder ["BEGIN"])
        (db/exec-one! holder ["SELECT id FROM logos_branch_review
                               WHERE id = ? FOR UPDATE" (:id review)])
        (let [start (java.util.concurrent.CountDownLatch. 1)
              ack (future (.await start) (acknowledge-handoff! developer (:id handoff)))
              cancel (future (.await start) (cancel-handoff! owner (:id handoff)))]
          (.countDown start)
          (t/is (= 2 (wait-for-blocked-backends 2)))
          (db/exec-one! holder ["COMMIT"])
          (let [ack-out (deref ack 20000 ::timeout)
                cancel-out (deref cancel 20000 ::timeout)
                events (handoff-events (:id handoff))]
            (t/is (not= ::timeout ack-out))
            (t/is (not= ::timeout cancel-out))
            (t/is (nil? (:error cancel-out)))
            (when (:error ack-out)
              (t/is (th/ex-of-code? (:error ack-out) :handoff-not-requested)))
            (t/is (= "cancelled" (:status (handoff-row (:id handoff)))))
            (t/is (= 1 (count (filter #(= "cancelled" (:event-type %)) events))))
            (t/is (not-any? #(= "accepted" (:event-type %)) events))))
        (finally
          (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
          (.close holder))))))

(t/deftest cancellation-racing-with-reassignment-remains-terminal
  (let [{:keys [owner project developer review]} (approved-review-fixture)
        replacement (th/create-profile* 8 {:is-active true})
        _            (grant-project! (:id project) (:id replacement) "project-editor")
        handoff      (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (let [holder (open-lock-holder)]
      (try
        (db/exec-one! holder ["BEGIN"])
        (db/exec-one! holder ["SELECT id FROM logos_branch_review
                               WHERE id = ? FOR UPDATE" (:id review)])
        (let [start (java.util.concurrent.CountDownLatch. 1)
              reassignment (future (.await start)
                                   (assign-handoff-developer! owner (:id handoff)
                                                              (:email replacement)))
              cancellation (future (.await start)
                                   (cancel-handoff! owner (:id handoff)))]
          (.countDown start)
          (t/is (= 2 (wait-for-blocked-backends 2)))
          (db/exec-one! holder ["COMMIT"])
          (let [reassigned (deref reassignment 20000 ::timeout)
                cancelled (deref cancellation 20000 ::timeout)]
            (t/is (not= ::timeout reassigned))
            (t/is (not= ::timeout cancelled))
            (t/is (nil? (:error cancelled)))
            (when (:error reassigned)
              (t/is (th/ex-of-code? (:error reassigned) :handoff-not-assignable)))
            (t/is (= "cancelled" (:status (handoff-row (:id handoff)))))
            (t/is (= 1 (count (filter #(= "cancelled" (:event-type %))
                                      (handoff-events (:id handoff))))))))
        (finally
          (try (db/exec-one! holder ["ROLLBACK"]) (catch Throwable _ nil))
          (.close holder))))))

(t/deftest handoff-reassignment-revokes-acknowledgment-and-preserves-history
  (let [{:keys [owner project developer review]} (approved-review-fixture)
        replacement (th/create-profile* 8 {:is-active true})
        _            (grant-project! (:id project) (:id replacement)
                                     "project-editor")
        handoff      (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (acknowledge-handoff! developer (:id handoff))
    (let [reassigned (:result (assign-handoff-developer! owner (:id handoff)
                                                         (:email replacement)))
          events     (handoff-events (:id handoff))]
      (t/is (= "requested" (:status reassigned)))
      (t/is (= (:id replacement) (:developer-id reassigned)))
      (t/is (nil? (:acknowledged-at reassigned)))
      (t/is (nil? (:acknowledged-by reassigned)))
      (t/is (= ["created" "developer-assigned" "acknowledged"
                "developer-reassigned"]
               (mapv :event-type events)))
      (t/is (= (:id developer) (:actor-id (nth events 2))))
      (t/is (= (:id developer) (:from-developer-id (last events))))
      (t/is (= (:id replacement) (:to-developer-id (last events))))
      (t/is (th/ex-of-code? (:error (accept-handoff! developer (:id handoff)))
                            :object-not-found))
      (t/is (th/ex-of-code? (:error (accept-handoff! replacement (:id handoff)))
                            :handoff-not-acknowledged))
      (acknowledge-handoff! replacement (:id handoff))
      (t/is (= "accepted"
               (:status (:result (accept-handoff! replacement (:id handoff)))))))))

(t/deftest revoked-developer-cannot-accept-acknowledged-handoff
  (let [{:keys [owner project developer review]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (acknowledge-handoff! developer (:id handoff))
    (let [revoked (th/command! {::th/type :delete-logos-organization-project-grant
                                ::rpc/profile-id (:id owner)
                                :project-id (:id project)
                                :email (:email developer)})]
      (t/is (nil? (:error revoked)))
      (t/is (th/ex-of-code? (:error (accept-handoff! developer (:id handoff)))
                            :object-not-found))
      (t/is (= "acknowledged" (:status (handoff-row (:id handoff)))))
      (t/is (not-any? #(= "accepted" (:event-type %))
                      (handoff-events (:id handoff)))))))

(t/deftest handoff-cancellation-is-authorized-idempotent-and-terminal
  (let [{:keys [owner reviewer developer review]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (acknowledge-handoff! developer (:id handoff))
    ;; Developer assignment does not grant cancellation authority.
    (t/is (th/ex-of-code? (:error (cancel-handoff! developer (:id handoff)))
                          :object-not-found))
    (let [cancelled (:result (cancel-handoff! owner (:id handoff)))
          events    (handoff-events (:id handoff))
          row       (handoff-row (:id handoff))]
      (t/is (= "cancelled" (:status cancelled)))
      (t/is (= (:id owner) (:cancelled-by row)))
      (t/is (some? (:cancelled-at row)))
      (t/is (= (:id owner) (:actor-id (last events))))
      (t/is (= "cancelled" (:to-status (last events))))
      (t/is (= "cancelled" (:status (:result (cancel-handoff! owner (:id handoff))))))
      (t/is (= 4 (count (handoff-events (:id handoff)))))
      (t/is (th/ex-of-code? (:error (assign-handoff-developer! owner
                                                                  (:id handoff)
                                                                  (:email reviewer)))
                            :handoff-not-assignable)))))

(t/deftest handoff-cancel-by-manager-does-not-allow-unassigned-manager-to-accept
  (let [{:keys [owner reviewer developer review]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (t/is (th/ex-of-code? (:error (accept-handoff! reviewer (:id handoff)))
                          :object-not-found))
    (t/is (= "cancelled" (:status (:result (cancel-handoff! reviewer (:id handoff))))))))

(t/deftest handoff-stales-after-review-resubmission
  (let [{:keys [owner reviewer developer review]} (approved-review-fixture)
        handoff (:result (create-handoff! owner (:id review) "spec"))]
    (assign-handoff-developer! owner (:id handoff) (:email developer))
    (acknowledge-handoff! developer (:id handoff))
    (t/is (nil? (:error (request-changes! reviewer (:id review) "revise"))))
    (t/is (nil? (:error (resubmit! owner (:id review)))))
    (let [reloaded (:result (get-handoff! owner (:id handoff)))]
      (t/is (true? (:stale? reloaded)))
      (t/is (= "stale" (:effective-status reloaded)))
      (t/is (some #{"review-not-approved" "review-generation-changed"}
                  (:blockers reloaded)))
      (t/is (th/ex-of-code? (:error (accept-handoff! developer (:id handoff)))
                            :handoff-stale)))))

(t/deftest handoff-verified-artifact-requires-reference
  (let [{:keys [owner review]} (approved-review-fixture)]
    ;; The reference is not an independent verifier, with or without a digest.
    (t/is (th/ex-of-code? (:error (create-handoff! owner (:id review) "spec"
                                                    "verified" nil))
                          :handoff-verified-needs-reference))
    (t/is (th/ex-of-code? (:error (create-handoff! owner (:id review) "spec"
                                                    "verified" "sha256:deadbeef"))
                          :handoff-artifact-unverified))
    (let [handoff (:result (create-handoff! owner (:id review) "spec"
                                            "not-verified" "sha256:deadbeef"))]
      (t/is (= "not-verified" (:artifact-status handoff)))
      (t/is (= "sha256:deadbeef" (:artifact-reference handoff))))))
