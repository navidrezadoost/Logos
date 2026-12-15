;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.features.logos-main-protection
  "Durable protection for the Main File of a governed Logos Branch lineage
   (P0-013C).

   A File becomes a protected Main the moment its first `logos_branch` row is
   written with `is_main = true` and `branch_file_id = file.id`. That row is
   the only source of truth: the guard never consults a feature flag, so
   turning `:logos-branches` off cannot remove protection from a File that
   already has a lineage. Files without a lineage keep native behavior.

   The guard sits at the shared persistence boundary (`bfc/update-file!`) and
   at the destructive File commands, so it does not depend on a single RPC
   wrapper or on the frontend. The only way to write a protected Main is a
   server-owned capability bound for one File inside one transaction:

     (with-capability {:file-id id :review-id rid :purpose :review-merge}
       #(persist-file! cfg file))

   Client parameters never reach `*capability*`."
  (:require
   [app.common.exceptions :as ex]
   [app.db :as db]))

(def ^:dynamic *capability*
  "Server-owned write authorization for protected Main Files. Bound only by
   the approved Main merge execution and by narrow internal maintenance
   tasks; never derived from client input."
  nil)

(def ^:private sql:main-branch
  "SELECT b.id
     FROM logos_branch AS b
    WHERE b.branch_file_id = ?
      AND b.is_main")

(def ^:private sql:file-has-lineage
  "SELECT EXISTS (SELECT 1
                    FROM logos_branch
                   WHERE file_id = ? OR branch_file_id = ?)")

(def ^:private sql:project-has-lineage
  "SELECT EXISTS (SELECT 1
                    FROM logos_branch AS b
                    JOIN file AS f ON (f.id = b.branch_file_id)
                   WHERE f.project_id = ?)")

(def ^:private sql:team-has-lineage
  "SELECT EXISTS (SELECT 1
                    FROM logos_branch AS b
                    JOIN file AS f ON (f.id = b.branch_file_id)
                    JOIN project AS p ON (p.id = f.project_id)
                   WHERE p.team_id = ?)")

(defn- lineage-exists?
  [conn query & params]
  (true? (:exists (db/exec-one! conn (into [query] params)))))

(defn assert-file-lifecycle-allowed!
  "Reject lifecycle changes that would detach a File from its Branch history."
  [conn file-id operation]
  (when (lineage-exists? conn sql:file-has-lineage file-id file-id)
    (ex/raise :type :restriction
              :code :branch-governance-active
              :hint "a file in a governed branch lineage cannot be removed"
              :file-id file-id
              :operation operation))
  file-id)

(defn assert-project-lifecycle-allowed!
  "Reject Project deletion or movement while it contains a Branch lineage."
  [conn project-id operation]
  (when (lineage-exists? conn sql:project-has-lineage project-id)
    (ex/raise :type :restriction
              :code :branch-governance-active
              :hint "a project with branch history cannot be removed or moved"
              :project-id project-id
              :operation operation))
  project-id)

(defn assert-team-lifecycle-allowed!
  "Reject Team deletion while it contains a Branch lineage."
  [conn team-id operation]
  (when (lineage-exists? conn sql:team-has-lineage team-id)
    (ex/raise :type :restriction
              :code :branch-governance-active
              :hint "a team with branch history cannot be removed"
              :team-id team-id
              :operation operation))
  team-id)

(defn main-branch-id
  "The Main branch id of the lineage whose working file is `file-id`, or nil
   when the File has no lineage. Backed by the unique
   `logos_branch__branch_file__idx` index."
  [conn file-id]
  (when file-id
    (:id (db/exec-one! conn [sql:main-branch file-id]))))

(defn protected-main?
  [conn file-id]
  (some? (main-branch-id conn file-id)))

(defn- covered?
  [capability file-id operation]
  (and (map? capability)
       (= (:file-id capability) file-id)
       (case (:purpose capability)
         :review-merge (contains? #{:update-file :update-file-data} operation)
         :media-gc (contains? #{:update-file :update-file-data} operation)
         :data-offload (= :update-file-data operation)
         false)))

(defn- deny!
  [file-id operation]
  (ex/raise :type :restriction
            :code :main-protected
            :hint "the main file of a branch lineage cannot be modified directly"
            :file-id file-id
            :operation operation))

(defn assert-writable!
  "Authoritative content-write guard. Raises unless `file-id` is not a
   protected Main or the current dynamic capability covers exactly this File."
  ([conn file-id] (assert-writable! conn file-id :file-content-write))
  ([conn file-id operation]
   (when (protected-main? conn file-id)
     (when-not (covered? *capability* file-id operation)
       (deny! file-id operation)))
   file-id))

(defn assert-not-destroyed!
  "Destructive operations (deletion, replacement) follow the same rule: a
   protected Main cannot be removed or overwritten outside the approved
   merge path."
  ([conn file-id] (assert-not-destroyed! conn file-id :file-destroy))
  ([conn file-id operation]
   (when (protected-main? conn file-id)
     (when-not (covered? *capability* file-id operation)
       (deny! file-id operation)))
   file-id))

(defn with-capability
  "Run `f` with a Main write capability scoped to one File. The capability
   dies with the dynamic extent, so it cannot outlive the transaction that
   bound it."
  [capability f]
  (binding [*capability* capability]
    (f)))
