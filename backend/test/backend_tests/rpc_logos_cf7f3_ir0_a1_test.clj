;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7f3-ir0-a1-test
  "CF7-F3-A1 real-RPC acceptance schedules for File/Project lock ordering."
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

(defn- open-conn []
  (db/open th/*pool*))

(defn- pid [conn]
  (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

(defn- wait-until-blocked-by
  [probe blocker-pid query-fragment]
  (loop [attempt 0]
    (let [activity (db/exec-one! probe
                                 ["SELECT a.pid, a.query, a.wait_event_type,
                                          a.wait_event, pg_blocking_pids(a.pid) AS blockers
                                     FROM pg_stat_activity AS a
                                    WHERE a.datname = current_database()
                                      AND ? = ANY(pg_blocking_pids(a.pid))
                                      AND a.query ILIKE ?
                                    LIMIT 1"
                                  (int blocker-pid)
                                  (str "%" (or query-fragment "") "%")])]
      (cond
        activity activity
        (< attempt 300) (do (Thread/sleep 25) (recur (inc attempt)))
        :else nil))))

(defn- sql-state [error]
  (loop [cause error]
    (cond
      (nil? cause) nil
      (instance? java.sql.SQLException cause)
      (.getSQLState ^java.sql.SQLException cause)
      :else (recur (.getCause ^Throwable cause)))))

(defn- fresh-profile! []
  (let [id (uuid/next)]
    (th/create-profile* id {:id id :email (str "cf7f3-a1-" id "@test.invalid")
                            :is-active true})))

(defn- setup-file! []
  (let [owner (fresh-profile!)
        team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id (:id owner)
                                    :name (str "CF7-F3 A1 " (uuid/next))}))
        projects [(th/create-project* 41 {:profile-id (:id owner)
                                          :team-id (:id team)
                                          :name (str "A1 project 41 " (uuid/next))})
                  (th/create-project* 42 {:profile-id (:id owner)
                                          :team-id (:id team)
                                          :name (str "A1 project 42 " (uuid/next))})]
        [source destination] (sort-by (comp str :id) projects)
        file (:id (fx/create-file! owner (:id source) "cf7f3-a1"))]
    {:owner owner :team team :source source :destination destination :file file}))

(defn- update-file-command
  [owner file revn color-id color]
  {::th/type :update-file
   ::rpc/profile-id (:id owner)
   :id file
   :session-id (uuid/next)
   :revn revn
   :vern 0
   :features cfeat/supported-features
   :changes [{:type :add-color
              :color {:id color-id :name "A1 color" :color color :opacity 1}}]})

(defn- update-future
  [owner file revn color-id color]
  (future (th/command! (update-file-command owner file revn color-id color))))

(defn- run-move-merge-overlap!
  [profile-id file destination-id merge-command]
  (let [blocker (open-conn)
        probe (open-conn)
        blocker-pid (pid blocker)
        merge-task (atom nil)
        move-task (atom nil)]
    (try
      ;; Park the actual Merge RPC after its file advisory and Project locks,
      ;; at the target File row read. Then start the actual move RPC.
      (db/exec-one! blocker ["BEGIN"])
      (db/exec-one! blocker ["SELECT id FROM file WHERE id = ? FOR UPDATE" file])
      (reset! merge-task (future (th/command! merge-command)))
      (let [merge-wait (wait-until-blocked-by probe blocker-pid "FROM file")]
        (reset! move-task
                (future
                  (th/command! {::th/type :move-files
                                ::rpc/profile-id profile-id
                                :ids #{file}
                                :project-id destination-id})))
        (let [move-wait (when merge-wait
                          (wait-until-blocked-by probe (:pid merge-wait)
                                                 "ORDER BY id ASC"))]
          ;; Release the third connection only after both RPC statements and
          ;; their PostgreSQL wait edges have been observed.
          (db/exec-one! blocker ["COMMIT"])
          {:merge-wait merge-wait
           :move-wait move-wait
           :merge-result (deref @merge-task 30000 ::timeout)
           :move-result (deref @move-task 30000 ::timeout)}))
      (finally
        (try (db/exec-one! blocker ["ROLLBACK"]) (catch Throwable _ nil))
        (doseq [task [@merge-task @move-task]]
          (when (future? task)
            (when (= ::timeout (deref task 30000 ::timeout))
              (future-cancel task))))
        (.close probe)
        (.close blocker)))))

(defn- create-content-branch!
  [owner executor project]
  (let [main-file (fx/create-file! owner (:id project) "a1-merge-main")
        source (:result (fx/create-branch! executor (:id main-file) "a1-source"))
        target (:result (fx/create-branch! executor (:id main-file) "a1-target"))
        color-id (uuid/next)
        _ (fx/update-file! owner (:branch-file-id source)
                           [{:type :add-color
                             :color {:id color-id :name "A1 merge"
                                     :color "#a1b401" :opacity 1}}])
        preview (:result (fx/preview! executor (:id source) (:id target)))]
    {:main-file main-file
     :source source
     :target target
     :preview preview
     :color-id color-id}))

(t/deftest a1-02-move-locks-project-before-update-file-starts
  ;; The destination sorts after the source. Holding its row parks move-files
  ;; in the ordered Project-lock statement after it has visited the source.
  ;; Then update-file starts and PostgreSQL records whether the real RPC pair
  ;; forms the known cycle. F3 must complete both calls without 40P01.
  (let [{:keys [owner source destination file]} (setup-file!)
        revn (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))
        blocker (open-conn)
        probe (open-conn)
        blocker-pid (pid blocker)
        move-task (atom nil)
        update-task (atom nil)
        color-id (uuid/next)]
    (try
      (t/is (neg? (compare (str (:id source)) (str (:id destination))))
            "the source Project sorts before the blocked destination")
      (db/exec-one! blocker ["BEGIN"])
      (db/exec-one! blocker ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE"
                             (:id destination)])
      (reset! move-task
              (future
                (th/command! {::th/type :move-files
                              ::rpc/profile-id (:id owner)
                              :ids #{file}
                              :project-id (:id destination)})))
      (let [move-wait (wait-until-blocked-by probe blocker-pid "FROM project")]
        (t/is (some? move-wait)
              "move-files is parked in its Project lock statement")
        (t/is (= "Lock" (:wait-event-type move-wait))
              "PostgreSQL reports a lock wait for move-files")
        (when move-wait
          (t/is (and (re-find #"ORDER BY id ASC" (:query move-wait))
                     (re-find #"FOR SHARE" (:query move-wait)))
                "the observed RPC statement takes ordered shared Project locks"))
        (when move-wait
          (let [pending-lock (:n (db/exec-one! probe
                                               ["SELECT count(*) AS n FROM pg_locks
                                                  WHERE pid = ? AND NOT granted"
                                                (int (:pid move-wait))]))]
            (t/is (pos? pending-lock)
                  "pg_locks identifies move-files' pending Project lock")))
        (reset! update-task
                (update-future owner file revn color-id "#a1b201"))
        (let [update-wait (when move-wait
                            (wait-until-blocked-by probe (:pid move-wait) nil))]
          (t/is (some? update-wait)
                "update-file starts after move-files acquired the first ordered Project lock")
          (when update-wait
            (t/is (= "Lock" (:wait-event-type update-wait))
                  "PostgreSQL reports update-file waiting behind move-files"))
          ;; Releasing the external blocker makes any RPC/RPC cycle observable.
          (db/exec-one! blocker ["COMMIT"])
          (let [move-result (deref @move-task 30000 ::timeout)
                update-result (deref @update-task 30000 ::timeout)
                move-state (when-not (= ::timeout move-result)
                             (sql-state (:error move-result)))
                update-state (when-not (= ::timeout update-result)
                               (sql-state (:error update-result)))
                after (db/exec-one! probe
                                    ["SELECT project_id, revn FROM file WHERE id = ?" file])
                content (fx/file-data file)]
            (t/is (not= ::timeout move-result) "move-files finishes within its bound")
            (t/is (not= ::timeout update-result) "update-file finishes within its bound")
            (t/is (not= "40P01" move-state) "move-files has no deadlock victim result")
            (t/is (not= "40P01" update-state) "update-file has no deadlock victim result")
            (t/is (nil? (:error move-result)) (pr-str move-result))
            (t/is (nil? (:error update-result)) (pr-str update-result))
            (t/is (= (:id destination) (:project-id after))
                  "the complete move persists")
            (t/is (= (inc revn) (:revn after))
                  "the complete content update persists once")
            (t/is (contains? (:colors content) color-id)
                  "the update's content persists with its revision"))))
      (finally
        (try (db/exec-one! blocker ["ROLLBACK"]) (catch Throwable _ nil))
        (doseq [task [@move-task @update-task]]
          (when (future? task)
            (when (= ::timeout (deref task 30000 ::timeout))
              (future-cancel task))))
        (.close probe)
        (.close blocker)))))

(t/deftest a1-03-authorized-same-file-updates-serialize
  (let [{:keys [owner source file]} (setup-file!)
        revn (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))
        blocker (open-conn)
        probe (open-conn)
        blocker-pid (pid blocker)
        first-task (atom nil)
        second-task (atom nil)
        first-color (uuid/next)
        second-color (uuid/next)]
    (try
      ;; Park the first real update at its Project timestamp write. It already
      ;; owns the File advisory lock; the second RPC must wait on that backend.
      (db/exec-one! blocker ["BEGIN"])
      (db/exec-one! blocker ["SELECT id FROM project WHERE id = ? FOR SHARE"
                             (:id source)])
      (reset! first-task
              (update-future owner file revn first-color "#a1b301"))
      (let [first-wait (wait-until-blocked-by probe blocker-pid "FOR NO KEY UPDATE OF p")]
        (t/is (some? first-wait) "the first update reached its Project write")
        (reset! second-task
                (update-future owner file revn second-color "#a1b302"))
        (let [second-wait (when first-wait
                            (wait-until-blocked-by probe (:pid first-wait) nil))]
          (t/is (some? second-wait)
                "the second authorized update waits behind the first RPC")
          (when second-wait
            (t/is (= "Lock" (:wait-event-type second-wait))
                  "PostgreSQL reports the second update's lock wait"))
          (db/exec-one! blocker ["COMMIT"])
          (let [first-result (deref @first-task 30000 ::timeout)
                second-result (deref @second-task 30000 ::timeout)
                after (db/exec-one! probe
                                    ["SELECT revn FROM file WHERE id = ?" file])
                content (:colors (fx/file-data file))
                both-succeeded? (and (nil? (:error first-result))
                                     (nil? (:error second-result)))
                one-succeeded? (or (and (nil? (:error first-result))
                                        (some? (:error second-result)))
                                   (and (some? (:error first-result))
                                        (nil? (:error second-result))))]
            (t/is (not= ::timeout first-result) "first update finishes within its bound")
            (t/is (not= ::timeout second-result) "second update finishes within its bound")
            (t/is (or both-succeeded? one-succeeded?)
                  "updates either both serialize or one returns a valid conflict")
            (if both-succeeded?
              (do
                (t/is (= (+ revn 2) (:revn after))
                      "both serialized content updates advance two revisions")
                (t/is (and (contains? content first-color)
                           (contains? content second-color))
                      "both serialized edits remain in persisted content"))
              (do
                (t/is (= (inc revn) (:revn after))
                      "a valid single-update outcome advances one revision")
                (t/is (or (contains? content first-color)
                          (contains? content second-color))
                      "the successful edit remains in persisted content"))))))
      (finally
        (try (db/exec-one! blocker ["ROLLBACK"]) (catch Throwable _ nil))
        (doseq [task [@first-task @second-task]]
          (when (future? task)
            (when (= ::timeout (deref task 30000 ::timeout))
              (future-cancel task))))
        (.close probe)
        (.close blocker)))))

(t/deftest a1-04-move-versus-direct-merge-uses-real-rpcs
  (let [owner (fresh-profile!)
        executor (fresh-profile!)
        team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id (:id owner)
                                    :name (str "A1 direct merge " (uuid/next))}))
        _ (th/create-team-role* {:team-id (:id team)
                                 :profile-id (:id executor)
                                 :role :admin})
        project (th/create-project* 51 {:profile-id (:id owner)
                                        :team-id (:id team)
                                        :name (str "A1 merge source " (uuid/next))})
        destination (th/create-project* 52 {:profile-id (:id owner)
                                            :team-id (:id team)
                                            :name (str "A1 merge destination " (uuid/next))})
        {:keys [source target preview color-id]}
        (create-content-branch! owner executor project)
        target-file (:branch-file-id target)
        revn (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" target-file))
        out (run-move-merge-overlap!
             (:id executor) target-file (:id destination)
             {::th/type :merge-logos-branch
              ::rpc/profile-id (:id executor)
              :source-branch-id (:id source)
              :target-branch-id (:id target)
              :source-revn (:source-revn preview)
              :target-revn (:target-revn preview)
              :base-revn (:base-revn preview)
              :preview-digest (:digest preview)})
        probe (open-conn)
        after (db/exec-one! probe
                            ["SELECT project_id, revn FROM file WHERE id = ?" target-file])]
    (try
      (t/is (some? (:merge-wait out)) "Direct Merge waits at the target File read")
      (t/is (= "Lock" (get-in out [:merge-wait :wait-event-type])))
      (t/is (some? (:move-wait out)) "move-files waits behind the Merge RPC")
      (t/is (= "Lock" (get-in out [:move-wait :wait-event-type])))
      (t/is (not= ::timeout (:merge-result out)) "Direct Merge finishes within its bound")
      (t/is (not= ::timeout (:move-result out)) "move-files finishes within its bound")
      (t/is (not= "40P01" (sql-state (get-in out [:merge-result :error])))
            "Direct Merge has no deadlock victim result")
      (t/is (not= "40P01" (sql-state (get-in out [:move-result :error])))
            "move-files has no deadlock victim result")
      (t/is (= "ok" (get-in out [:merge-result :result :status]))
            (pr-str (:merge-result out)))
      (t/is (nil? (get-in out [:move-result :error])) (pr-str (:move-result out)))
      (t/is (= (:id destination) (:project-id after)) "the move commits atomically")
      (t/is (= (inc revn) (:revn after)) "the merge commits one target revision")
      (t/is (= 1 (:c (fx/exec-one! "SELECT count(*) AS c FROM logos_branch_merge")))
            "the durable merge ledger has one matching transaction")
      (t/is (contains? (:colors (fx/file-data target-file)) color-id)
            "the merged content is present after both RPCs")
      (t/is (= (:branch-file-id target) (:target-file-id (first (fx/ledger-rows))))
            "the ledger names the merged target File")
      (finally (.close probe)))))

(t/deftest a1-05-move-versus-approved-main-merge-keeps-review-and-ledger-atomic
  (let [owner (fresh-profile!)
        requester (fresh-profile!)
        reviewer (fresh-profile!)
        team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id (:id owner)
                                    :name (str "A1 approved merge " (uuid/next))}))
        _ (th/create-team-role* {:team-id (:id team)
                                 :profile-id (:id requester)
                                 :role :admin})
        _ (th/create-team-role* {:team-id (:id team)
                                 :profile-id (:id reviewer)
                                 :role :admin})
        project (th/create-project* 61 {:profile-id (:id owner)
                                        :team-id (:id team)
                                        :name (str "A1 approved source " (uuid/next))})
        destination (th/create-project* 62 {:profile-id (:id owner)
                                            :team-id (:id team)
                                            :name (str "A1 approved destination " (uuid/next))})
        main-file (fx/create-file! owner (:id project) "a1-approved-main")
        branch (:result (fx/create-branch! requester (:id main-file) "a1-approved"))
        color-id (uuid/next)
        _ (fx/update-file! owner (:branch-file-id branch)
                           [{:type :add-color
                             :color {:id color-id :name "A1 approved"
                                     :color "#a1b402" :opacity 1}}])
        review (:result (fx/create-review! requester (:id branch) (:id main-file)))
        _ (fx/assign-reviewer! requester (:id review) (:email reviewer))
        approved (:result (fx/approve! reviewer (:id review) (:generation review)))
        revn (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" (:id main-file)))
        out (run-move-merge-overlap!
             (:id requester) (:id main-file) (:id destination)
             {::th/type :merge-approved-logos-branch-review
              ::rpc/profile-id (:id requester)
              :review-id (:id approved)
              :generation (:generation approved)})
        probe (open-conn)
        after (db/exec-one! probe
                            ["SELECT project_id, revn FROM file WHERE id = ?" (:id main-file)])
        review-after (fx/review-row (:id approved))
        ledger (fx/ledger-rows)]
    (try
      (t/is (some? (:merge-wait out)) "Approved Main Merge waits at the Main File read")
      (t/is (= "Lock" (get-in out [:merge-wait :wait-event-type])))
      (t/is (some? (:move-wait out)) "move-files waits behind Approved Main Merge")
      (t/is (= "Lock" (get-in out [:move-wait :wait-event-type])))
      (t/is (not= ::timeout (:merge-result out)) "Approved Main Merge finishes within its bound")
      (t/is (not= ::timeout (:move-result out)) "move-files finishes within its bound")
      (t/is (not= "40P01" (sql-state (get-in out [:merge-result :error])))
            "Approved Main Merge has no deadlock victim result")
      (t/is (not= "40P01" (sql-state (get-in out [:move-result :error])))
            "move-files has no deadlock victim result")
      (t/is (= "ok" (get-in out [:merge-result :result :status]))
            (pr-str (:merge-result out)))
      (t/is (nil? (get-in out [:move-result :error])) (pr-str (:move-result out)))
      (t/is (= (:id destination) (:project-id after)) "the Main File move commits")
      (t/is (= (inc revn) (:revn after)) "the approved merge commits one Main revision")
      (t/is (= "merged" (:status review-after)) "the approved review reaches merged state")
      (t/is (= 1 (count ledger)) "the merge ledger row commits once")
      (t/is (= (:id (first ledger)) (:merged-merge-id review-after))
            "the review points to the durable merge ledger row")
      (t/is (contains? (:colors (fx/file-data (:id main-file))) color-id)
            "the approved merged content persists")
      (finally (.close probe)))))
