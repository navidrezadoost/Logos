(ns backend-tests.rpc-logos-cf7f3-lock-order-test
  "P0-018B1-CF7-F3-A3: lock-order discriminator for the edit/move cycle.

   `update-file` and `move-files` both touch the same File row and its
   Project. If the edit path takes Project `FOR NO KEY UPDATE` and then the
   File row, while `move-files` takes the File row `FOR NO KEY UPDATE` and
   then Project `FOR SHARE`, the two invert and PostgreSQL reports a
   `40P01` deadlock. This test drives the two orders on raw connections with
   a short random stagger so the interleave actually happens, and asserts:

   - the OLD edit order (Project -> File) really does deadlock (control),
   - the NEW edit order the code uses (File -> Project) never does.

   The NEW order is what `lock-file-project-for-edit!` implements: it takes
   `sql:lock-file-row-for-edit` (File `FOR NO KEY UPDATE`) before
   `sql:lock-file-project-for-edit` (Project `FOR NO KEY UPDATE`), matching
   `move-files` (File row, then Project)."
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
                           :enable-logos-organization-projects])
  th/init-system)

(t/use-fixtures :each (th/serial fx/reset-database th/clean-storage))

(defn- fresh-profile! [tag]
  (let [id (uuid/next)]
    (th/create-profile* id {:id id :email (str tag "-" id "@test.invalid")
                            :is-active true})))

(defn- sql-state [e]
  (try (some-> ^java.sql.SQLException e (.getSQLState))
       (catch Throwable _ nil)))

(defn- run-txn
  "Run `body` (receives a conn) inside BEGIN/COMMIT on a fresh connection.
   Returns `:ok`, or `{:sqlstate <state>}` when the body raised."
  [body]
  (let [conn (db/open th/*pool*)]
    (try
      (db/exec! conn ["BEGIN"])
      (body conn)
      (db/exec! conn ["COMMIT"])
      :ok
      (catch Exception e
        (try (db/exec! conn ["ROLLBACK"]) (catch Exception _))
        {:sqlstate (sql-state e)})
      (finally (.close conn)))))

(defn- one-trial
  "Run one edit-order transaction and one move-order transaction against the
   same File, both staggered so the interleave is likely. `edit-order` is
   `:old` (Project then File) or `:new` (File then Project). Returns whether
   either side was a `40P01` victim."
  [edit-order]
  (let [owner (fresh-profile! "lockorder")
        team  (:result (th/command! {::th/type :create-team
                                     ::rpc/profile-id (:id owner)
                                     :name (str "LO team " (uuid/next))}))
        src   (th/create-project* (rand-int 100000000)
                                  {:profile-id (:id owner)
                                   :team-id (:id team)
                                   :name (str "LO src " (uuid/next))})
        file  (:id (fx/create-file! owner (:id src) (str "lo " (uuid/next))))
        pid   (:id src)
        lock-file! #(db/exec! % ["SELECT id FROM file WHERE id = ? FOR NO KEY UPDATE" file])
        lock-proj! #(db/exec! % ["SELECT id FROM project WHERE id = ? FOR NO KEY UPDATE" pid])
        stagger    #(Thread/sleep (long (rand-int 3)))
        edit (future
               (run-txn
                (fn [c]
                  (case edit-order
                    :old (do (lock-proj! c) (stagger) (lock-file! c))
                    :new (do (lock-file! c) (stagger) (lock-proj! c))))))
        move (future
               (run-txn
                (fn [c]
                  ;; move-files: File row, then Project `FOR SHARE`.
                  (lock-file! c)
                  (stagger)
                  (db/exec! c ["SELECT id FROM project WHERE id = ? FOR SHARE" pid]))))
        re (deref edit 30000 ::timeout)
        rm (deref move 30000 ::timeout)]
    (or (= "40P01" (:sqlstate re))
        (= "40P01" (:sqlstate rm)))))

(t/deftest edit-vs-move-edit-projects-before-file-deadlocks
  ;; Control: the OLD edit order (Project -> File) inverts against move-files
  ;; (File -> Project). Over many staggered trials it must deadlock at least
  ;; once; this proves the discriminator actually exercises the cycle.
  (let [deadlocks (count (filter true? (repeatedly 40 #(one-trial :old))))]
    (t/is (pos? deadlocks)
          (str "the old Project->File edit order must deadlock against "
               "move-files at least once; saw " deadlocks " in 40"))))

(t/deftest edit-vs-move-edit-file-before-project-does-not-deadlock
  ;; The NEW edit order (File -> Project) matches move-files (File -> Project),
  ;; so a cycle cannot form. Over many staggered trials it must never deadlock.
  (let [deadlocks (count (filter true? (repeatedly 20 #(one-trial :new))))]
    (t/is (zero? deadlocks)
          (str "the new File->Project edit order must never deadlock against "
               "move-files; saw " deadlocks " in 20"))))
