;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7f3-deadlock-recovery-test
  "P0-018B1-CF7-F3 slice A: update-file / move-files deadlock elimination.

   The independent CF7-F2 review (bfc2f15d5a) confirmed a real PostgreSQL
   `40P01` between `update-file` and `move-files`. `update-file` holds the
   Project row `FOR SHARE` (from `check-file-edit-under-lock!`) and then
   writes the File row; `persist-file!` upgraded that share lock to a write
   because it updated `project.modified-at`. `move-files` used to take Project
   `FOR SHARE` first and only then UPDATE the File row:

     move-files  : UPDATE file SET project_id      waits for update-file's
                                                   File row lock
     update-file : UPDATE project SET modified_at  waits for move-files'
                                                   Project `FOR SHARE`

   The F3 fix has four parts:
   - `persist-file!` no longer writes `project.modified-at`, so `update-file`
     never upgrades its Project lease to a write and never parks on
     `UPDATE project`.
   - `check-file-edit-under-lock!` takes `FOR KEY SHARE` (not `FOR SHARE`) on
     the Project, which still conflicts with the authority writers but not with
     the `FOR KEY SHARE` the `file.project_id` foreign-key check takes.
   - `move-files` no longer writes `project.modified-at` either, so it never
     takes a Project write lock, and never parks on `UPDATE project` while it
     holds the moved File rows.
   - `move-files` takes the File row `FOR NO KEY UPDATE` *before* any Project
     lock, so it never holds a Project lock while it waits for a File row.

   These tests exercise the real RPCs through their public transaction entry
   points (`th/command!`) and assert:

   - F3A-01: the exact IR schedule (an external transaction holds the source
     Project `FOR SHARE`, then `update-file` and `move-files` run) completes
     with no `40P01`, and both the content edit and the move persist. It is a
     no-parking discriminator: on the pre-fix source `update-file` parks on
     `UPDATE project` and the pair deadlocks (the CF6/deadlock counter
     increments); with the fix `update-file` never runs `UPDATE project`, so no
     backend ever blocks there, and both RPCs complete.
   - F3A-02: a plain concurrent `update-file` and `move-files` (no external
     blocker) on the same File both succeed and serialize, with no `40P01`.
   - F3A-03: the move still writes the File with no content change
     (control — the File-row lock does not over-restrict a lone move)."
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
                           :enable-logos-organization-projects])
  th/init-system)

(t/use-fixtures :each (th/serial fx/reset-database th/clean-storage))

(defn- open-conn [] (db/open th/*pool*))

(defn- deadlock-count [conn]
  (:n (db/exec-one! conn ["SELECT deadlocks AS n FROM pg_stat_database
                            WHERE datname = current_database()"])))

(defn- blocked-update-project-rows
  "Return every pg_stat_activity row that is currently blocked by another
   backend and runs an `UPDATE project` statement. The pre-fix `update-file`
   parks here under the IR schedule; the F3 fix never runs that statement, so
   this always returns an empty seq. Runs on a non-transactional connection."
  [probe]
  (db/exec! probe
            ["SELECT a.pid, a.query
                FROM pg_stat_activity AS a
               WHERE a.datname = current_database()
                 AND a.wait_event_type = 'Lock'
                 AND cardinality(pg_blocking_pids(a.pid)) > 0
                 AND a.query ILIKE '%UPDATE project%'
               LIMIT 5"]))

(defn- file-project [file-id]
  (:project-id (fx/exec-one! "SELECT project_id FROM file WHERE id = ?" file-id)))

(defn- file-revn [file-id]
  (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file-id)))

(defn- project-modified-at [project-id]
  (:modified-at (fx/exec-one! "SELECT modified_at FROM project WHERE id = ?"
                              project-id)))

(defn- file-modified-at [file-id]
  (:modified-at (fx/exec-one! "SELECT modified_at FROM file WHERE id = ?" file-id)))

(defn- add-color-change []
  [{:type :add-color
    :color {:id (uuid/next) :name "F3 lock probe" :color "#abcdef" :opacity 1}}])

(defn- setup!
  "Owner on a Team, a source and destination Project in the same Team, one
   File in the source Project."
  []
  (let [owner (th/create-profile* (uuid/next)
                                  {:id (uuid/next) :is-active true})
        owner-id (:id owner)
        team (:result (th/command! {::th/type :create-team
                                    ::rpc/profile-id owner-id
                                    :name (str "CF7-F3 team " (uuid/next))}))
        source (th/create-project* 11 {:profile-id owner-id
                                       :team-id (:id team)
                                       :name (str "source " (uuid/next))})
        destination (th/create-project* 12 {:profile-id owner-id
                                            :team-id (:id team)
                                            :name (str "destination " (uuid/next))})
        file (:id (fx/create-file! owner (:id source) "f3-subject"))]
    {:owner-id owner-id
     :team-id (:id team)
     :source (:id source)
     :destination (:id destination)
     :file file}))

(t/deftest f3b-01-move-does-not-bump-project-modified-at
  ;; T2 consequence: a move is a File-scope change, so it must leave the
  ;; destination Project's `modified-at` untouched. This is what lets the
  ;; move avoid a Project write lock (and thus any wait on `UPDATE project`).
  (let [{:keys [owner-id destination file source]} (setup!)
        dest-before (project-modified-at destination)
        src-before  (project-modified-at source)]
    (Thread/sleep 20)
    (let [out (th/command! {::th/type :move-files
                            ::rpc/profile-id owner-id
                            :ids #{file}
                            :project-id destination})]
      (t/is (nil? (:error out)) (pr-str out))
      (t/is (= destination (file-project file)))
      (t/is (= dest-before (project-modified-at destination))
            "the move did not bump the destination Project timestamp")
      (t/is (= src-before (project-modified-at source))
            "the move did not bump the source Project timestamp"))))

(t/deftest f3b-02-edit-still-bumps-file-modified-at
  ;; The File list orders by `file.modified-at`, which the Project timestamp
  ;; change does not touch. An edit must still advance it.
  (let [{:keys [owner-id file]} (setup!)
        before (file-modified-at file)
        revn   (file-revn file)]
    (Thread/sleep 20)
    (let [out (th/command! {::th/type :update-file
                            ::rpc/profile-id owner-id
                            :id file
                            :session-id (uuid/next)
                            :revn revn
                            :vern 0
                            :features cfeat/supported-features
                            :changes (add-color-change)})]
      (t/is (nil? (:error out)) (pr-str out))
      (t/is (> (clojure.core/compare (file-modified-at file) before) 0)
            "the edit advanced the File's own modified-at"))))

(t/deftest f3a-03-lone-move-succeeds
  (let [{:keys [owner-id destination file source]} (setup!)]
    (t/is (= source (file-project file)))
    (let [out (th/command! {::th/type :move-files
                            ::rpc/profile-id owner-id
                            :ids #{file}
                            :project-id destination})]
      (t/is (nil? (:error out)) (pr-str out))
      (t/is (= destination (file-project file))
            "a lone move relocates the File with the File-row lock held first"))))

(t/deftest f3a-02-concurrent-update-and-move-serialize
  (let [{:keys [owner-id destination file]} (setup!)
        probe (open-conn)
        before (deadlock-count probe)]
    (try
      (let [revn (file-revn file)
            update-fut (future
                         (th/command! {::th/type :update-file
                                       ::rpc/profile-id owner-id
                                       :id file
                                       :session-id (uuid/next)
                                       :revn revn
                                       :vern 0
                                       :features cfeat/supported-features
                                       :changes (add-color-change)}))
            move-fut (future
                       (th/command! {::th/type :move-files
                                     ::rpc/profile-id owner-id
                                     :ids #{file}
                                     :project-id destination}))
            update-out (deref update-fut 30000 ::timeout)
            move-out (deref move-fut 30000 ::timeout)
            after (deadlock-count probe)]
        (t/is (not= ::timeout update-out) "update-file completed or aborted")
        (t/is (not= ::timeout move-out) "move-files completed or aborted")
        ;; The two mutations may serialize in either order, but neither may
        ;; deadlock, and the File must end in the destination.
        (t/is (= after before)
              "no PostgreSQL 40P01 is recorded for a concurrent update and move")
        (t/is (= destination (file-project file))
              "the move still relocated the File"))
      (finally (.close probe)))))

(t/deftest f3a-01-ir-schedule-no-deadlock-both-persist
  ;; The exact independent-review schedule: a third transaction holds the
  ;; source Project `FOR SHARE`. On the pre-fix source that parks `update-file`
  ;; at `persist-file!`'s `UPDATE project SET modified_at`; `move-files` then
  ;; runs and forms the 40P01 cycle. With the F3 fix `update-file` never runs
  ;; `UPDATE project`, so it never parks and there is no cycle to expose. The
  ;; discriminator is the absence of any blocked `UPDATE project` backend plus
  ;; the zero-40P01 counter; both must hold while the blocker is still held.
  (let [{:keys [owner-id source destination file]} (setup!)
        blocker (open-conn)
        probe (open-conn)
        revn (file-revn file)
        before (deadlock-count probe)]
    (try
      (db/exec-one! blocker ["BEGIN"])
      (db/exec-one! blocker ["SELECT id FROM project WHERE id = ? FOR SHARE" source])
      (let [update-fut (future
                         (th/command! {::th/type :update-file
                                       ::rpc/profile-id owner-id
                                       :id file
                                       :session-id (uuid/next)
                                       :revn revn
                                       :vern 0
                                       :features cfeat/supported-features
                                       :changes (add-color-change)}))
            move-fut (future
                       (th/command! {::th/type :move-files
                                     ::rpc/profile-id owner-id
                                     :ids #{file}
                                     :project-id destination}))
            ;; Give both RPCs time to reach the blocker (if they ever would).
            ;; The fixed update-file never touches the Project row, so it does
            ;; not wait; the move locks the File row first and its FK check
            ;; takes `FOR KEY SHARE`, which the blocker's `FOR SHARE` lets
            ;; through. No backend should be blocked on `UPDATE project`.
            _ (Thread/sleep 500)
            parked (blocked-update-project-rows probe)]
        (t/is (empty? parked)
              (str "no update-file backend parks on UPDATE project under the "
                   "IR schedule: " (pr-str parked)))
        ;; Release the external Project lock so any residual wait clears.
        (db/exec-one! blocker ["COMMIT"])
        (let [update-out (deref update-fut 30000 ::timeout)
              move-out (deref move-fut 30000 ::timeout)
              after (deadlock-count probe)
              final-revn (file-revn file)
              final-project (file-project file)]
          (t/is (not= ::timeout update-out) "update-file did not time out")
          (t/is (not= ::timeout move-out) "move-files did not time out")
          (t/is (nil? (:error update-out))
                (str "update-file committed without error: " (pr-str update-out)))
          (t/is (nil? (:error move-out))
                (str "move-files committed without error: " (pr-str move-out)))
          (t/is (= after before)
                "PostgreSQL recorded no 40P01 for the IR update/move schedule")
          (t/is (= destination final-project)
                "the move persisted: the File is in the destination Project")
          (t/is (> final-revn revn)
                "the content edit persisted: the revision advanced")))
      (finally
        (try (db/exec-one! blocker ["ROLLBACK"]) (catch Throwable _ nil))
        (.close probe)
        (.close blocker)))))
