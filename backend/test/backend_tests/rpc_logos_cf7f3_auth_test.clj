;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.rpc-logos-cf7f3-auth-test
  "P0-AUTH: the File edit authorization lease must block the authority
   writers that can revoke the editor's rights while the edit is in flight.

   The F3 candidate changed the lease to `FOR KEY SHARE`, which does NOT
   conflict with the Team role writers' `FOR NO KEY UPDATE`. A Team
   demotion could then commit through the edit's authorization window and
   the edit would persist under revoked authority. The F3-A2 corrective
   takes `FOR NO KEY UPDATE` on the Project, which conflicts with the Team
   writer. These tests are the `AUTH-*` discriminators for that fix."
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

(defn- fresh-profile! [tag]
  (let [id (uuid/next)]
    (th/create-profile* id {:id id :email (str tag "-" id "@test.invalid")
                            :is-active true})))

(defn- add-color-change []
  [{:type :add-color
    :color {:id (uuid/next) :name "AUTH" :color "#a1b2c3" :opacity 1}}])

(defn- backend-pid [conn]
  (:pid (db/exec-one! conn ["SELECT pg_backend_pid() AS pid"])))

(defn- count-blocked-by [conn blocker-pid]
  (long (:n (db/exec-one! conn
                          ["SELECT count(*) AS n FROM pg_stat_activity
                             WHERE datname = current_database()
                               AND ? = ANY(pg_blocking_pids(pid))"
                           blocker-pid]))))

(defn- wait-blocked-by
  "Wait until `blocker-pid` has at least `n` transactions waiting on it, or
   time out and return whatever count is current."
  [conn blocker-pid n]
  (loop [i 0]
    (let [c (long (:n (db/exec-one! conn
                                    ["SELECT count(*) AS n FROM pg_stat_activity
                                       WHERE datname = current_database()
                                         AND ? = ANY(pg_blocking_pids(pid))"
                                     blocker-pid])))]
      (cond (>= c n) c
            (< i 120) (do (Thread/sleep 100) (recur (inc i)))
            :else c))))

;; ----------------------------------------------------------------------------
;; AUTH-01: lease mode is FOR NO KEY UPDATE (source-of-truth SQL guard)
;; ----------------------------------------------------------------------------

(t/deftest auth-01-edit-lease-is-no-key-update
  (t/is (some? (resolve 'app.rpc.commands.files/lock-file-project-for-edit!))
        "the edit lease lock helper must exist")
  (let [sql (var-get (resolve 'app.rpc.commands.files/sql:lock-file-project-for-edit))]
    (t/is (string? sql))
    (t/is (re-find #"(?i)FOR\s+NO\s+KEY\s+UPDATE\s+OF\s+p" sql)
          "the edit lease must take FOR NO KEY UPDATE on the Project row"))
  ;; A3: the edit path must lock the File row FOR NO KEY UPDATE before the
  ;; Project, so its order matches move-files (File row, then Project) and
  ;; the two never deadlock.
  (let [file-sql (var-get (resolve 'app.rpc.commands.files/sql:lock-file-row-for-edit))]
    (t/is (string? file-sql))
    (t/is (re-find #"(?i)FOR\s+NO\s+KEY\s+UPDATE\s+OF\s+f" file-sql)
          "the edit path must take FOR NO KEY UPDATE on the File row first")))

;; ----------------------------------------------------------------------------
;; AUTH-02: the Team role writer takes FOR NO KEY UPDATE (compat precondition)
;; ----------------------------------------------------------------------------

(t/deftest auth-02-team-writer-holds-no-key-update
  (let [sql (var-get (resolve 'app.rpc.commands.teams/sql:lock-team-project-rows-for-cleanup))]
    (t/is (string? sql))
    (t/is (re-find #"(?i)FOR\s+NO\s+KEY\s+UPDATE" sql)
          "the Team role/membership writer must take FOR NO KEY UPDATE")))

;; ----------------------------------------------------------------------------
;; AUTH-03: the edit lease (File row then Project `FOR NO KEY UPDATE`) blocks a
;; Team-role demotion. This holds the exact lock footprint `update-file` takes
;; (advisory aside) on a raw connection, then runs a real demotion RPC, which
;; must wait until the lease is released. Under the old `FOR KEY SHARE` lease
;; the demotion does NOT block; under `FOR NO KEY UPDATE` it must.
;; ----------------------------------------------------------------------------

(t/deftest auth-03-edit-lease-blocks-team-demotion
  (let [owner    (fresh-profile! "auth03-owner")
        editor   (fresh-profile! "auth03-editor")
        team     (:result (th/command! {::th/type :create-team
                                        ::rpc/profile-id (:id owner)
                                        :name (str "AUTH03 team " (uuid/next))}))
        _        (th/create-team-role* {:team-id (:id team)
                                        :profile-id (:id editor)
                                        :role :editor})
        project  (th/create-project* 3 {:profile-id (:id owner)
                                        :team-id (:id team)
                                        :name (str "AUTH03 proj " (uuid/next))})
        file     (:id (fx/create-file! owner (:id project) "auth03-subject"))
        lease    (open-conn) ; holds the exact edit lease footprint
        probe    (open-conn)
        lease-pid (backend-pid lease)]
    (try
      (db/exec-one! lease ["BEGIN"])
      ;; Reproduce `lock-file-project-for-edit!`: File row, then Project row.
      (db/exec-one! lease ["SELECT id FROM file WHERE id = ? FOR NO KEY UPDATE" file])
      (db/exec-one! lease ["SELECT p.id FROM file AS f JOIN project AS p ON p.id = f.project_id
                             WHERE f.id = ? FOR NO KEY UPDATE OF p" file])
      (let [demotion (future
                       (th/command! {::th/type :update-team-member-role
                                     ::rpc/profile-id (:id owner)
                                     :team-id (:id team)
                                     :member-id (:id editor)
                                     :role :viewer}))
            _        (wait-blocked-by probe lease-pid 1)]
        (t/is (> (count-blocked-by probe lease-pid) 0)
              "the demotion must block behind the edit lease")
        (Thread/sleep 800)
        (t/is (not (future-done? demotion))
              "a Team demotion must WAIT for the edit lease")
        ;; Release the lease; the demotion must finish and succeed.
        (db/exec-one! lease ["ROLLBACK"])
        (let [demot-res (deref demotion 15000 ::timeout)]
          (t/is (not= ::timeout demot-res) "the demotion must finish after release")
          (t/is (nil? (:error demot-res)) "the demotion must succeed after release")))
      (finally
        (try (db/exec-one! lease ["ROLLBACK"]) (catch Throwable _ nil))
        (.close lease) (.close probe)))))

;; ----------------------------------------------------------------------------
;; AUTH-04: after the demotion commits, a later edit under the lease is denied
;; ----------------------------------------------------------------------------

(t/deftest auth-04-edit-after-demotion-denied
  (let [owner  (fresh-profile! "auth04-owner")
        editor (fresh-profile! "auth04-editor")
        team   (:result (th/command! {::th/type :create-team
                                      ::rpc/profile-id (:id owner)
                                      :name (str "AUTH04 team " (uuid/next))}))
        _      (th/create-team-role* {:team-id (:id team)
                                      :profile-id (:id editor)
                                      :role :editor})
        project (th/create-project* 3 {:profile-id (:id owner)
                                       :team-id (:id team)
                                       :name (str "AUTH04 proj " (uuid/next))})
        file    (:id (fx/create-file! owner (:id project) "auth04-subject"))
        revn    (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))]
    ;; Demote first, then the editor edits: the lease must see the new role.
    (th/command! {::th/type :update-team-member-role
                  ::rpc/profile-id (:id owner)
                  :team-id (:id team)
                  :member-id (:id editor)
                  :role :viewer})
    (let [res (th/command! {::th/type :update-file
                            ::rpc/profile-id (:id editor)
                            :id file
                            :session-id (uuid/next)
                            :revn revn :vern 0
                            :features cfeat/supported-features
                            :changes (add-color-change)})]
      (t/is (some? (:error res))
            "a demoted editor must not edit once the lease sees the demotion"))))

;; ----------------------------------------------------------------------------
;; AUTH-05: an authorized editor still edits (lease does not over-block)
;; ----------------------------------------------------------------------------

(t/deftest auth-05-authorized-edit-succeeds
  (let [owner  (fresh-profile! "auth05-owner")
        editor (fresh-profile! "auth05-editor")
        team   (:result (th/command! {::th/type :create-team
                                      ::rpc/profile-id (:id owner)
                                      :name (str "AUTH05 team " (uuid/next))}))
        _      (th/create-team-role* {:team-id (:id team)
                                      :profile-id (:id editor)
                                      :role :editor})
        project (th/create-project* 3 {:profile-id (:id owner)
                                       :team-id (:id team)
                                       :name (str "AUTH05 proj " (uuid/next))})
        file    (:id (fx/create-file! owner (:id project) "auth05-subject"))
        revn    (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))
        res     (th/command! {::th/type :update-file
                              ::rpc/profile-id (:id editor)
                              :id file
                              :session-id (uuid/next)
                              :revn revn :vern 0
                              :features cfeat/supported-features
                              :changes (add-color-change)})
        revn'   (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))]
    (t/is (nil? (:error res)) "an authorized editor must still edit under the lease")
    (t/is (> revn' revn) "the edit must advance the file revn")))

;; ----------------------------------------------------------------------------
;; AUTH-06: a demoted editor cannot edit; the lease does not corrupt the file
;; ----------------------------------------------------------------------------

(t/deftest auth-06-demoted-editor-cannot-edit
  (let [owner  (fresh-profile! "auth06-owner")
        editor (fresh-profile! "auth06-editor")
        team   (:result (th/command! {::th/type :create-team
                                      ::rpc/profile-id (:id owner)
                                      :name (str "AUTH06 team " (uuid/next))}))
        _      (th/create-team-role* {:team-id (:id team)
                                      :profile-id (:id editor)
                                      :role :editor})
        project (th/create-project* 3 {:profile-id (:id owner)
                                       :team-id (:id team)
                                       :name (str "AUTH06 proj " (uuid/next))})
        file    (:id (fx/create-file! owner (:id project) "auth06-subject"))
        revn    (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))]
    (th/command! {::th/type :update-team-member-role
                  ::rpc/profile-id (:id owner)
                  :team-id (:id team)
                  :member-id (:id editor)
                  :role :viewer})
    (let [res (th/command! {::th/type :update-file
                            ::rpc/profile-id (:id editor)
                            :id file
                            :session-id (uuid/next)
                            :revn revn :vern 0
                            :features cfeat/supported-features
                            :changes (add-color-change)})
          revn' (:revn (fx/exec-one! "SELECT revn FROM file WHERE id = ?" file))]
      (t/is (some? (:error res)) "demoted editor is denied")
      (t/is (= revn revn') "a denied edit must not advance the file revn"))))
