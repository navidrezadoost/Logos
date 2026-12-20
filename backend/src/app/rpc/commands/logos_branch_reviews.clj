;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.commands.logos-branch-reviews
  "Branch Review & Approval foundation (P0-013B).

   A review request binds one Branch -> Main comparison to the exact preview
   context the server computed. Approval records permission to merge that
   immutable context; it never mutates the target file and never enables a
   Main merge.

   Authorization reuses the native Project grant: a direct Project editor or
   higher may submit a request, and only a direct Project owner or admin may
   assign a reviewer or approve. Organization membership and Team membership
   alone never grant review authority. Every command fails closed while
   `:logos-branch-reviews` (and the underlying `:logos-branches`) is off."
  (:require
   [app.common.exceptions :as ex]
   [app.common.schema :as sm]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.db :as db]
   [app.loggers.audit :as-alias audit]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.files :as files]
   [app.rpc.commands.logos-branches :as logos]
   [app.rpc.doc :as-alias doc]
   [app.rpc.helpers :as rph]
   [app.rpc.permissions :as perms]
   [app.util.services :as sv]
   [clojure.string :as str]))

(def ^:private max-reason-length 2000)

(defn- assert-feature-enabled
  "Fail closed: review operations require both the Branch domain and the
   Review gate. The UI state never decides this."
  []
  (when-not (contains? cf/flags :logos-branches)
    (ex/raise :type :validation
              :code :feature-disabled
              :hint "logos branches feature is disabled"))
  (when-not (contains? cf/flags :logos-branch-reviews)
    (ex/raise :type :validation
              :code :feature-disabled
              :hint "logos branch reviews feature is disabled")))

(defn- not-found!
  []
  (ex/raise :type :not-found
            :code :object-not-found
            :hint "not found"))

(defn- review-failure!
  [code hint & {:as extra}]
  (ex/raise :type :validation
            :code code
            :hint hint
            :context (not-empty extra)))

(defn- check-review-not-merged!
  [review]
  (when (= "merged" (:status review))
    (review-failure! :review-merged
                     "a completed merge review is terminal")))

(declare handoff-blockers)
(declare sql:current-handoff-for-review)

;; --- SQL

(def ^:private sql:get-review
  "SELECT * FROM logos_branch_review WHERE id = ?")

(def ^:private sql:lock-review
  "SELECT * FROM logos_branch_review WHERE id = ? FOR UPDATE")

(def ^:private sql:get-reviews-by-source
  "SELECT * FROM logos_branch_review
    WHERE source_branch_id = ?
    ORDER BY generation DESC, created_at DESC, id DESC")

(def ^:private sql:get-active-review-for-pair
  "SELECT id FROM logos_branch_review
    WHERE source_branch_id = ?
      AND target_branch_id = ?
      AND status IN ('open', 'changes-requested', 'approved')
    LIMIT 1")

(def ^:private sql:max-generation
  "SELECT coalesce(max(generation), 0) AS n
     FROM logos_branch_review
    WHERE source_branch_id = ?
      AND target_branch_id = ?")

(def ^:private sql:insert-review
  "INSERT INTO logos_branch_review
     (id, file_id, source_branch_id, target_branch_id, requester_id,
      reviewer_id, status, generation, source_file_id, target_file_id,
      source_revn, target_revn, base_revn, base_kind, merge_history_id,
      base_snapshot_id, preview_digest, submitted_at, created_at,
      modified_at)
   VALUES (?, ?, ?, ?, ?, NULL, 'open', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
   RETURNING *")

(def ^:private sql:update-review-context
  "UPDATE logos_branch_review
      SET status = 'open',
          generation = ?,
          source_file_id = ?,
          target_file_id = ?,
          source_revn = ?,
          target_revn = ?,
          base_revn = ?,
          base_kind = ?,
          merge_history_id = ?,
          base_snapshot_id = ?,
          preview_digest = ?,
          submitted_at = ?,
          decided_at = NULL,
          decided_by = NULL,
          modified_at = ?
    WHERE id = ?
    RETURNING *")

(def ^:private sql:set-reviewer
  "UPDATE logos_branch_review
      SET reviewer_id = ?,
          status = CASE WHEN status = 'approved' THEN 'open' ELSE status END,
          decided_at = CASE WHEN status = 'approved' THEN NULL ELSE decided_at END,
          decided_by = CASE WHEN status = 'approved' THEN NULL ELSE decided_by END,
          modified_at = ?
    WHERE id = ?
    RETURNING *")

(def ^:private sql:set-review-status
  "UPDATE logos_branch_review
      SET status = ?,
          decided_at = ?,
          decided_by = ?,
          modified_at = ?
    WHERE id = ?
    RETURNING *")

(def ^:private sql:insert-event
  "INSERT INTO logos_branch_review_event
     (id, review_id, actor_id, event_type, from_status, to_status, generation,
      reason, source_revn, target_revn, base_revn, preview_digest, created_at)
   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")

(def ^:private sql:get-events
  "SELECT id, review_id, actor_id, event_type, from_status, to_status,
          generation, reason, source_revn, target_revn, base_revn,
          preview_digest, created_at
     FROM logos_branch_review_event
    WHERE review_id = ?
    ORDER BY created_at ASC, id ASC")

(def ^:private sql:active-profile-by-email
  "SELECT id FROM profile
    WHERE lower(email) = lower(?)
      AND deleted_at IS NULL")

(def ^:private sql:set-review-merged
  "UPDATE logos_branch_review
      SET status = 'merged',
          merged_at = ?,
          merged_by = ?,
          merged_revn = ?,
          merged_merge_id = ?,
          modified_at = ?
    WHERE id = ?
    RETURNING *")

;; --- Schemas

(def ^:private schema:review
  [:map {:title "LogosBranchReview"}
   [:id ::sm/uuid]
   [:file-id ::sm/uuid]
   [:source-branch-id ::sm/uuid]
   [:target-branch-id ::sm/uuid]
   [:requester-id [:maybe ::sm/uuid]]
   [:reviewer-id [:maybe ::sm/uuid]]
   [:status [:enum "open" "changes-requested" "approved" "cancelled"
             "merged"]]
   [:effective-status [:enum "open" "changes-requested" "approved"
                       "cancelled" "merged" "stale"]]
   [:stale? :boolean]
   [:blockers [:vector ::sm/text]]
   [:generation ::sm/int]
   [:source-file-id ::sm/uuid]
   [:target-file-id ::sm/uuid]
   [:source-revn ::sm/int]
   [:target-revn ::sm/int]
   [:base-revn ::sm/int]
   [:base-kind [:enum "fork" "merge"]]
   [:merge-history-id [:maybe ::sm/uuid]]
   [:base-snapshot-id [:maybe ::sm/uuid]]
   [:preview-digest ::sm/text]
   [:submitted-at ct/schema:inst]
   [:decided-at [:maybe ct/schema:inst]]
   [:decided-by [:maybe ::sm/uuid]]
   [:created-at ct/schema:inst]
   [:modified-at ct/schema:inst]
   [:merged-at [:maybe ct/schema:inst]]
   [:merged-by [:maybe ::sm/uuid]]
   [:merged-revn [:maybe ::sm/int]]
   [:merged-merge-id [:maybe ::sm/uuid]]
   [:can-execute? {:optional true} :boolean]
   [:events {:optional true} [:vector ::sm/any]]])

(def ^:private schema:create-review
  [:map {:title "create-logos-branch-review" :closed true}
   [:source-branch-id ::sm/uuid]
   [:target-branch-id ::sm/uuid]])

(def ^:private schema:get-reviews
  [:map {:title "get-logos-branch-reviews" :closed true}
   [:source-branch-id ::sm/uuid]])

(def ^:private schema:get-review
  [:map {:title "get-logos-branch-review" :closed true}
   [:review-id ::sm/uuid]])

(def ^:private schema:assign-reviewer
  [:map {:title "assign-logos-branch-review-reviewer" :closed true}
   [:review-id ::sm/uuid]
   [:email [:string {:max 254 :min 3}]]])

(def ^:private schema:request-changes
  [:map {:title "request-logos-branch-review-changes" :closed true}
   [:review-id ::sm/uuid]
   [:reason [:string {:max max-reason-length :min 1}]]])

(def ^:private schema:review-id
  [:map {:title "logos-branch-review-id" :closed true}
   [:review-id ::sm/uuid]])

(def ^:private schema:approve-review
  [:map {:title "approve-logos-branch-review" :closed true}
   [:review-id ::sm/uuid]
   [:generation ::sm/int]])

;; --- Authorization helpers

(defn- get-management-permissions
  "Direct Project grant for the lineage project. For an Organization Project
   this is the explicit `project_profile_rel` grant and only while the
   Organization is active; for a standalone Project it is the native File
   permission. Team membership alone never resolves an Organization Project."
  [cfg profile-id file-id]
  (perms/get-file-content-permissions cfg profile-id file-id))

(defn- manager?
  [cfg profile-id file-id]
  (let [perms (get-management-permissions cfg profile-id file-id)]
    (boolean (and perms (or (:is-owner perms) (:is-admin perms))))))

(defn- check-manager!
  "A caller without direct Project owner/admin authority gets the same
   not-found answer as a missing review, so the command cannot probe
   existence."
  [cfg profile-id file-id]
  (when-not (manager? cfg profile-id file-id)
    (not-found!)))

(defn- get-review!
  [conn review-id]
  (or (db/exec-one! conn [sql:get-review review-id])
      (not-found!)))

(defn- lock-review!
  [conn review-id]
  (or (db/exec-one! conn [sql:lock-review review-id])
      (not-found!)))

(defn- check-read!
  [cfg profile-id file-id]
  (files/check-read-permissions! cfg profile-id file-id))

(defn- check-edit!
  [cfg profile-id file-id]
  (files/check-edition-permissions! cfg profile-id file-id))

(defn assert-review-comment-allowed!
  "Fail closed unless `profile-id` may attach native design feedback (a comment
   thread) to `review-id` on the review's source working file. Returns the
   review submission generation the feedback is raised against, so a later
   resubmission can be told apart from the revision that was reviewed.

   Only the requester, the assigned reviewer, or a direct Project owner/admin
   may attach feedback. A caller without read access is denied by the native
   file permission check; a reader who is none of those roles gets the same
   not-found answer as a missing review, so the command cannot probe it."
  [cfg profile-id file-id review-id]
  (assert-feature-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (let [review (get-review! conn review-id)]
               (when-not (= file-id (:source-file-id review))
                 (review-failure! :review-feedback-wrong-file
                                  "feedback must target the reviewed revision"))
               (check-read! cfg profile-id (:file-id review))
               (when-not (contains? #{"open" "changes-requested"} (:status review))
                 (review-failure! :review-not-open
                                  "feedback can only be attached to an open review"
                                  :status (:status review)))
               (when-not (or (= profile-id (:requester-id review))
                             (= profile-id (:reviewer-id review))
                             (manager? cfg profile-id (:file-id review)))
                 (not-found!))
               (:generation review)))))

(defn- resolve-reviewer!
  "Resolve an active profile by email and require a current direct
   owner/admin grant on the lineage project. The requester can never be the
   reviewer, regardless of role."
  [cfg conn {:keys [email requester-id file-id]}]
  (let [email   (str/trim email)
        profile (when-not (str/blank? email)
                  (db/exec-one! conn [sql:active-profile-by-email email]))]
    (when (or (nil? profile) (= uuid/zero (:id profile)))
      (review-failure! :invalid-reviewer "reviewer profile not found"))
    (when (= (:id profile) requester-id)
      (review-failure! :review-self-assignment
                       "the requester cannot be assigned as reviewer"))
    (when-not (manager? cfg (:id profile) file-id)
      (review-failure! :invalid-reviewer
                       "reviewer must hold a direct Project owner or admin grant"))
    profile))

;; --- Staleness (derived)

(defn- review-blockers
  "Derived reasons the pinned context no longer matches the live branch pair
   or the assigned reviewer is no longer eligible. Staleness is never
   persisted: this is the single source of truth for an effective approval.

   A terminal review (`merged` or `cancelled`) has no blockers: its outcome is
   durable and its approval can never be resurrected."
  [cfg conn review]
  (if (contains? #{"merged" "cancelled"} (:status review))
    []
    (let [ctx (logos/get-pair-context conn (:source-branch-id review)
                                      (:target-branch-id review))
          approved? (= "approved" (:status review))]
      (cond-> []
        (nil? ctx)
        (conj "branch-missing")

        (and ctx (not= "active" (:source-status ctx)))
        (conj "source-inactive")

        (and ctx (not= "active" (:target-status ctx)))
        (conj "target-inactive")

        (and ctx (not= "ok" (:base-status ctx)))
        (conj (str "base-" (:base-status ctx)))

        (and ctx (not= (:source-revn review) (:source-revn ctx)))
        (conj "source-advanced")

        (and ctx (not= (:target-revn review) (:target-revn ctx)))
        (conj "target-advanced")

        (and ctx (not= (:base-revn review) (:base-revn ctx)))
        (conj "base-advanced")

        (and ctx (not= (:base-kind review) (:base-kind ctx)))
        (conj "base-kind-changed")

        (and ctx (not= (:merge-history-id review) (:merge-history-id ctx)))
        (conj "merge-history-changed")

        (and ctx (not= (:base-snapshot-id review) (:base-snapshot-id ctx)))
        (conj "base-snapshot-changed")

        (and approved? (nil? (:reviewer-id review)))
        (conj "reviewer-missing")

        (and approved? (some? (:reviewer-id review))
             (not (manager? cfg (:reviewer-id review) (:file-id review))))
        (conj "reviewer-ineligible")))))

(defn- can-execute?
  "Whether this caller could execute the approved Main merge right now. The
   execution command revalidates every condition inside its transaction; this
   flag only lets the Workspace show the action to a caller the server would
   accept."
  [cfg profile-id review blockers]
  (boolean
   (and (some? profile-id)
        (= "approved" (:status review))
        (empty? blockers)
        (files/has-main-merge-permissions? cfg profile-id (:target-file-id review)))))

(defn- review->summary
  ([cfg conn review] (review->summary cfg conn review nil))
  ([cfg conn review profile-id]
   (let [blockers (review-blockers cfg conn review)
         stale?   (boolean (and (= "approved" (:status review))
                                (seq blockers)))]
     (cond-> {:id                (:id review)
              :file-id           (:file-id review)
              :source-branch-id  (:source-branch-id review)
              :target-branch-id  (:target-branch-id review)
              :requester-id      (:requester-id review)
              :reviewer-id       (:reviewer-id review)
              :status            (:status review)
              :effective-status  (if stale? "stale" (:status review))
              :stale?            stale?
              :blockers          (vec blockers)
              :generation        (:generation review)
              :source-file-id    (:source-file-id review)
              :target-file-id    (:target-file-id review)
              :source-revn       (:source-revn review)
              :target-revn       (:target-revn review)
              :base-revn         (:base-revn review)
              :base-kind         (:base-kind review)
              :merge-history-id  (:merge-history-id review)
              :base-snapshot-id  (:base-snapshot-id review)
              :preview-digest    (:preview-digest review)
              :submitted-at      (:submitted-at review)
              :decided-at        (:decided-at review)
              :decided-by        (:decided-by review)
              :created-at        (:created-at review)
              :modified-at       (:modified-at review)
              :merged-at         (:merged-at review)
              :merged-by         (:merged-by review)
              :merged-revn       (:merged-revn review)
              :merged-merge-id   (:merged-merge-id review)}

       (some? profile-id)
       (assoc :can-execute? (can-execute? cfg profile-id review blockers))))))

(defn- event->summary
  [row]
  {:id             (:id row)
   :review-id      (:review-id row)
   :actor-id       (:actor-id row)
   :event-type     (:event-type row)
   :from-status    (:from-status row)
   :to-status      (:to-status row)
   :generation     (:generation row)
   :reason         (:reason row)
   :source-revn    (:source-revn row)
   :target-revn    (:target-revn row)
   :base-revn      (:base-revn row)
   :preview-digest (:preview-digest row)
   :created-at     (:created-at row)})

(defn- record-event!
  [conn {:keys [review actor-id event-type from-status to-status generation
                reason]}]
  (db/exec-one! conn [sql:insert-event
                      (uuid/next)
                      (:id review)
                      actor-id
                      (name event-type)
                      from-status
                      to-status
                      generation
                      reason
                      (:source-revn review)
                      (:target-revn review)
                      (:base-revn review)
                      (:preview-digest review)
                      (ct/now)])
  nil)

(defn- preview-context
  "The subset of an authoritative preview the review pins."
  [preview]
  {:source-file-id   (:source-file-id preview)
   :target-file-id   (:target-file-id preview)
   :source-revn      (:source-revn preview)
   :target-revn      (:target-revn preview)
   :base-revn        (:base-revn preview)
   :base-kind        (:base-kind preview)
   :merge-history-id (:merge-history-id preview)
   :base-snapshot-id (:merge-base-snapshot-id preview)
   :preview-digest   (:digest preview)})

(defn- check-preview-approvable!
  "Reject a preview that cannot be approved. Conflicts and unsupported
   changes are reported explicitly instead of being skipped."
  [preview]
  (when (not= "ok" (:status preview))
    (review-failure! (keyword (str "review-preview-" (:status preview)))
                     (str "merge preview is " (:status preview))
                     :status (:status preview)))
  (when (:truncated? preview)
    (review-failure! :review-preview-truncated
                     "the merge preview is truncated"))
  (when (pos? (get-in preview [:summary :conflict] 0))
    (review-failure! :review-preview-conflict
                     "the merge preview contains conflicts"))
  (when (pos? (get-in preview [:summary :unsupported] 0))
    (review-failure! :review-preview-unsupported
                     "the merge preview contains unsupported changes")))

;; --- Command: Create Review Request

(defn- create-review
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id source-branch-id target-branch-id]}]
  (let [s (logos/get-branch-state conn source-branch-id)
        t (logos/get-branch-state conn target-branch-id)]
    (when (or (nil? s) (nil? t)
              (some? (:source-deleted-at s))
              (some? (:working-deleted-at s))
              (some? (:source-deleted-at t))
              (some? (:working-deleted-at t)))
      (not-found!))

    ;; A Project editor or higher may submit a request for a branch they can
    ;; edit. The native resolver fails closed for an inactive Organization.
    (check-edit! cfg profile-id (:branch-file-id s))

    (when-not (:is-main t)
      (review-failure! :review-target-not-main
                       "a review request must target Main"))
    (when (not= (:file-id s) (:file-id t))
      (review-failure! :review-unrelated
                       "the source and target belong to different lineages"))
    (when (or (not= "active" (:status s))
              (not= "active" (:status t)))
      (review-failure! :review-inactive
                       "both branches must be active"))

    ;; Serialize active-review and generation checks for one source branch.
    ;; The unique generation index remains the final database invariant, while
    ;; this lock turns a racing duplicate into the normal domain conflict.
    (db/xact-lock! conn source-branch-id)

    (when (db/exec-one! conn [sql:get-active-review-for-pair
                              source-branch-id target-branch-id])
      (review-failure! :review-exists
                       "an active review already exists for this branch pair"))

    (let [preview (logos/preview-result cfg conn profile-id
                                        source-branch-id target-branch-id)]
      (when (not= "ok" (:status preview))
        (review-failure! (keyword (str "review-preview-" (:status preview)))
                         (str "merge preview is " (:status preview))
                         :status (:status preview)))
      (let [ctx        (preview-context preview)
            generation (inc (:n (db/exec-one! conn [sql:max-generation
                                                    source-branch-id
                                                    target-branch-id])))
            timestamp  (ct/now)
            review     (db/exec-one! conn [sql:insert-review
                                           (uuid/next)
                                           (:file-id s)
                                           source-branch-id
                                           target-branch-id
                                           profile-id
                                           generation
                                           (:source-file-id ctx)
                                           (:target-file-id ctx)
                                           (:source-revn ctx)
                                           (:target-revn ctx)
                                           (:base-revn ctx)
                                           (:base-kind ctx)
                                           (:merge-history-id ctx)
                                           (:base-snapshot-id ctx)
                                           (:preview-digest ctx)
                                           timestamp
                                           timestamp
                                           timestamp])]
        (record-event! conn {:review review
                             :actor-id profile-id
                             :event-type :created
                             :from-status nil
                             :to-status "open"
                             :generation generation})
        (-> (review->summary cfg conn review profile-id)
            (rph/with-meta
              {::audit/props
               {:review-id (:id review)
                :file-id (:file-id review)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id
                :generation generation
                :source-revn (:source-revn ctx)
                :target-revn (:target-revn ctx)
                :base-revn (:base-revn ctx)
                :preview-digest (:preview-digest ctx)}}))))))

(sv/defmethod ::create-logos-branch-review
  "Create a Review Request for an active Branch into Main. The server
  recomputes the authoritative preview and pins its exact context; a
  client-computed preview is never accepted. Conflicts are allowed here but
  block approval."
  {::doc/added "2.20"
   ::sm/params schema:create-review
   ::sm/result schema:review
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (create-review cfg params))

;; --- Command: List / Read Reviews

(sv/defmethod ::get-logos-branch-reviews
  "List the review requests of a source branch the caller can read, newest
  generation first. Each entry reports its derived effective status."
  {::doc/added "2.20"
   ::sm/params schema:get-reviews
   ::sm/result [:vector schema:review]}
  [cfg {:keys [::rpc/profile-id source-branch-id]}]
  (assert-feature-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (let [branch (logos/get-branch-state conn source-branch-id)]
               (when-not branch
                 (not-found!))
               (check-read! cfg profile-id (:file-id branch))
               (->> (db/exec! conn [sql:get-reviews-by-source source-branch-id])
                    (mapv #(review->summary cfg conn % profile-id)))))))

(sv/defmethod ::get-logos-branch-review
  "Read one review request with its durable decision history. A review the
  caller cannot read resolves to not-found."
  {::doc/added "2.20"
   ::sm/params schema:get-review
   ::sm/result schema:review}
  [cfg {:keys [::rpc/profile-id review-id]}]
  (assert-feature-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (let [review (get-review! conn review-id)]
               (check-read! cfg profile-id (:file-id review))
               (-> (review->summary cfg conn review profile-id)
                   (assoc :events (mapv event->summary
                                        (db/exec! conn [sql:get-events review-id]))))))))

;; --- Command: Assign Reviewer

(defn- assign-reviewer
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id review-id email]}]
  (let [review (lock-review! conn review-id)]
    (check-manager! cfg profile-id (:file-id review))
    (when (= "cancelled" (:status review))
      (review-failure! :review-cancelled "the review is cancelled"))
    (check-review-not-merged! review)
    (let [reviewer (resolve-reviewer! cfg conn {:email email
                                                :requester-id (:requester-id review)
                                                :file-id (:file-id review)})
          same?    (= (:reviewer-id review) (:id reviewer))
          updated  (if same?
                     review
                     (db/exec-one! conn [sql:set-reviewer
                                         (:id reviewer)
                                         (ct/now)
                                         review-id]))]
      (when-not same?
        (record-event! conn {:review updated
                             :actor-id profile-id
                             :event-type (if (nil? (:reviewer-id review))
                                           :reviewer-assigned
                                           :reviewer-changed)
                             :from-status (:status review)
                             :to-status (:status updated)
                             :generation (:generation updated)}))
      (-> (review->summary cfg conn updated profile-id)
          (rph/with-meta
            {::audit/props
             {:review-id review-id
              :reviewer-id (:id reviewer)
              :file-id (:file-id review)
              :generation (:generation updated)}})))))

(sv/defmethod ::assign-logos-branch-review-reviewer
  "Assign or change the reviewer of a review request. Only a direct Project
  owner or admin may call it. The reviewer must be an active profile with a
  current direct owner/admin grant and must differ from the requester.
  Changing the reviewer invalidates an existing approval."
  {::doc/added "2.20"
   ::sm/params schema:assign-reviewer
   ::sm/result schema:review
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (assign-reviewer cfg params))

;; --- Command: Request Changes

(defn- request-changes
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id review-id reason]}]
  (let [review (lock-review! conn review-id)]
    (check-read! cfg profile-id (:file-id review))
    (when (= "cancelled" (:status review))
      (review-failure! :review-cancelled "the review is cancelled"))
    (when-not (= profile-id (:reviewer-id review))
      (review-failure! :review-not-assigned-reviewer
                       "only the assigned reviewer can request changes"))
    (when-not (manager? cfg profile-id (:file-id review))
      (review-failure! :review-reviewer-ineligible
                       "the reviewer no longer holds review authority"))
    (check-review-not-merged! review)
    (let [timestamp (ct/now)
          updated   (db/exec-one! conn [sql:set-review-status
                                        "changes-requested"
                                        timestamp
                                        profile-id
                                        timestamp
                                        review-id])]
      (record-event! conn {:review updated
                           :actor-id profile-id
                           :event-type :changes-requested
                           :from-status (:status review)
                           :to-status "changes-requested"
                           :generation (:generation updated)
                           :reason reason})
      (-> (review->summary cfg conn updated profile-id)
          (rph/with-meta
            {::audit/props
             {:review-id review-id
              :file-id (:file-id review)
              :generation (:generation updated)
              :reason reason}})))))

(sv/defmethod ::request-logos-branch-review-changes
  "Request changes on a review request with a reason. Only the assigned
  reviewer may call it, and the approval is cleared."
  {::doc/added "2.20"
   ::sm/params schema:request-changes
   ::sm/result schema:review
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (request-changes cfg params))

;; --- Command: Resubmit

(defn- resubmit-review
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id review-id]}]
  (let [review (lock-review! conn review-id)]
    (check-edit! cfg profile-id (:source-file-id review))
    (when (= "cancelled" (:status review))
      (review-failure! :review-cancelled "the review is cancelled"))
    (check-review-not-merged! review)
    (let [preview (logos/preview-result cfg conn profile-id
                                        (:source-branch-id review)
                                        (:target-branch-id review))]
      (when (not= "ok" (:status preview))
        (review-failure! (keyword (str "review-preview-" (:status preview)))
                         (str "merge preview is " (:status preview))
                         :status (:status preview)))
      (let [ctx        (preview-context preview)
            generation (inc (:generation review))
            timestamp  (ct/now)
            updated    (db/exec-one! conn [sql:update-review-context
                                           generation
                                           (:source-file-id ctx)
                                           (:target-file-id ctx)
                                           (:source-revn ctx)
                                           (:target-revn ctx)
                                           (:base-revn ctx)
                                           (:base-kind ctx)
                                           (:merge-history-id ctx)
                                           (:base-snapshot-id ctx)
                                           (:preview-digest ctx)
                                           timestamp
                                           timestamp
                                           review-id])]
        (record-event! conn {:review updated
                             :actor-id profile-id
                             :event-type :resubmitted
                             :from-status (:status review)
                             :to-status "open"
                             :generation generation})
        (-> (review->summary cfg conn updated profile-id)
            (rph/with-meta
              {::audit/props
               {:review-id review-id
                :file-id (:file-id review)
                :generation generation
                :source-revn (:source-revn ctx)
                :target-revn (:target-revn ctx)
                :base-revn (:base-revn ctx)
                :preview-digest (:preview-digest ctx)}}))))))

(sv/defmethod ::resubmit-logos-branch-review
  "Resubmit a review request after changes. The server recomputes the
  authoritative preview, pins the new context, starts a new generation and
  clears any previous approval."
  {::doc/added "2.20"
   ::sm/params schema:review-id
   ::sm/result schema:review
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (resubmit-review cfg params))

;; --- Command: Approve

(defn- pinned-context
  [review]
  [(:source-revn review) (:target-revn review) (:base-revn review)
   (:base-kind review) (:merge-history-id review) (:base-snapshot-id review)])

(defn- current-context
  [ctx]
  [(:source-revn ctx) (:target-revn ctx) (:base-revn ctx)
   (:base-kind ctx) (:merge-history-id ctx) (:base-snapshot-id ctx)])

(defn- approve-review
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id review-id generation]}]
  (let [review (lock-review! conn review-id)]
    (check-read! cfg profile-id (:file-id review))
    (when (= "cancelled" (:status review))
      (review-failure! :review-cancelled "the review is cancelled"))
    (when-not (= "open" (:status review))
      (review-failure! :review-not-open
                       "only an open review request can be approved"
                       :status (:status review)))
    (when-not (= generation (:generation review))
      (review-failure! :review-generation-stale
                       "the review submission generation changed"
                       :generation (:generation review)))
    (when (nil? (:reviewer-id review))
      (review-failure! :review-reviewer-missing
                       "an eligible reviewer must be assigned"))
    (when (= (:reviewer-id review) (:requester-id review))
      (review-failure! :review-self-approval
                       "the requester cannot approve their own review"))
    (when-not (= profile-id (:reviewer-id review))
      (review-failure! :review-not-assigned-reviewer
                       "only the assigned reviewer can approve"))
    (when-not (manager? cfg profile-id (:file-id review))
      (review-failure! :review-reviewer-ineligible
                       "the reviewer no longer holds review authority"))

    ;; Serialize with `update-file` and Branch merges, then recheck the pinned
    ;; context and the authoritative preview under lock.
    (doseq [id (sort-by str [(:source-file-id review) (:target-file-id review)])]
      (db/xact-lock! conn id))

    ;; Project-grant writers lock this row before changing reviewer authority.
    ;; Take the matching shared lock after the file locks, then re-check so a
    ;; demotion committed while approval waited cannot authorize this decision.
    (logos/lock-merge-project-row! cfg conn (:file-id review))
    (when-not (manager? cfg profile-id (:file-id review))
      (review-failure! :review-reviewer-ineligible
                       "the reviewer no longer holds review authority"))

    (let [ctx (logos/get-pair-context conn (:source-branch-id review)
                                      (:target-branch-id review))]
      (when-not ctx
        (review-failure! :review-stale "the branch pair no longer exists"))
      (when-not (and (= "active" (:source-status ctx))
                     (= "active" (:target-status ctx)))
        (review-failure! :review-inactive "both branches must be active"))
      (when-not (= "ok" (:base-status ctx))
        (review-failure! (keyword (str "review-base-" (:base-status ctx)))
                         "the merge base cannot be proven"))
      (when-not (= (pinned-context review) (current-context ctx))
        (review-failure! :review-stale
                         "the branch pair advanced since the submission"
                         :pinned {:source-revn (:source-revn review)
                                  :target-revn (:target-revn review)
                                  :base-revn (:base-revn review)}
                         :current {:source-revn (:source-revn ctx)
                                   :target-revn (:target-revn ctx)
                                   :base-revn (:base-revn ctx)})))

    (let [preview (logos/preview-result cfg conn profile-id
                                        (:source-branch-id review)
                                        (:target-branch-id review))
          _       (check-preview-approvable! preview)
          ctx     (preview-context preview)]
      (when-not (= (conj (pinned-context review) (:preview-digest review))
                   (conj (current-context ctx) (:preview-digest ctx)))
        (review-failure! :review-stale
                         "the authoritative preview no longer matches the submission"))
      (let [timestamp (ct/now)
            updated   (db/exec-one! conn [sql:set-review-status
                                          "approved"
                                          timestamp
                                          profile-id
                                          timestamp
                                          review-id])]
        (record-event! conn {:review updated
                             :actor-id profile-id
                             :event-type :approved
                             :from-status (:status review)
                             :to-status "approved"
                             :generation (:generation updated)})
        (-> (review->summary cfg conn updated profile-id)
            (rph/with-meta
              {::audit/props
               {:review-id review-id
                :file-id (:file-id review)
                :generation (:generation updated)
                :source-revn (:source-revn ctx)
                :target-revn (:target-revn ctx)
                :base-revn (:base-revn ctx)
                :preview-digest (:preview-digest ctx)}}))))))

(sv/defmethod ::approve-logos-branch-review
  "Approve an open review request. Only the assigned reviewer, who must hold
  a current direct Project owner/admin grant and differ from the requester,
  may approve. The server recomputes the authoritative preview and verifies
  the pinned context, branch lifecycle, merge base and absence of conflicts,
  unsupported or truncated changes before recording the approval."
  {::doc/added "2.20"
   ::sm/params schema:approve-review
   ::sm/result schema:review
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (approve-review cfg params))

;; --- Command: Cancel

(defn- cancel-review
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id review-id]}]
  (let [review (lock-review! conn review-id)]
    (check-read! cfg profile-id (:file-id review))
    (if (= "cancelled" (:status review))
      ;; A repeated cancel is a successful no-op.
      (review->summary cfg conn review profile-id)
      (do
        (when-not (or (= profile-id (:requester-id review))
                      (manager? cfg profile-id (:file-id review)))
          (not-found!))
        (check-review-not-merged! review)
        (let [timestamp (ct/now)
              updated   (db/exec-one! conn [sql:set-review-status
                                            "cancelled"
                                            timestamp
                                            profile-id
                                            timestamp
                                            review-id])]
          (record-event! conn {:review updated
                               :actor-id profile-id
                               :event-type :cancelled
                               :from-status (:status review)
                               :to-status "cancelled"
                               :generation (:generation updated)})
          (-> (review->summary cfg conn updated profile-id)
              (rph/with-meta
                {::audit/props
                 {:review-id review-id
                  :file-id (:file-id review)
                  :generation (:generation updated)}})))))))

(sv/defmethod ::cancel-logos-branch-review
  "Cancel an outstanding review request. The requester or a direct Project
  owner/admin may cancel it. A repeated cancel succeeds without writing."
  {::doc/added "2.20"
   ::sm/params schema:review-id
   ::sm/result schema:review
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (cancel-review cfg params))

;; --- Command: Execute approved Main merge

(def ^:private schema:merge-approved-review
  [:map {:title "merge-approved-logos-branch-review" :closed true}
   [:review-id ::sm/uuid]
   [:generation ::sm/int]])

(def ^:private schema:merge-execution
  [:map {:title "LogosBranchReviewMerge"}
   [:status [:enum "ok" "no-op" "already-merged"]]
   [:review-id ::sm/uuid]
   [:generation ::sm/int]
   [:merge-id [:maybe ::sm/uuid]]
   [:source-branch-id ::sm/uuid]
   [:target-branch-id ::sm/uuid]
   [:source-revn ::sm/int]
   [:target-revn ::sm/int]
   [:base-revn ::sm/int]
   [:base-kind [:enum "fork" "merge"]]
   [:merge-history-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-base-snapshot-id {:optional true} [:maybe ::sm/uuid]]
   [:new-target-revn ::sm/int]
   [:applied [:map-of :keyword ::sm/int]]
   [:checkpoint-snapshot-id {:optional true} [:maybe ::sm/uuid]]
   [:merge-snapshot-id {:optional true} [:maybe ::sm/uuid]]
   [:merged-at ::ct/inst]
   [:merged-by [:maybe ::sm/uuid]]
   [:review schema:review]])

(defn- branch-state!
  [conn branch-id]
  (let [branch (logos/get-branch-state conn branch-id)]
    (when (or (nil? branch)
              (some? (:source-deleted-at branch))
              (some? (:working-deleted-at branch)))
      (not-found!))
    branch))

(defn- check-execution-target!
  "The review must still point at one active non-Main source and the original
   Main of the same lineage."
  [conn review]
  (let [s (branch-state! conn (:source-branch-id review))
        t (branch-state! conn (:target-branch-id review))]
    (when-not (:is-main t)
      (review-failure! :review-target-not-main
                       "the review target is not Main"))
    (when (= (:id s) (:id t))
      (review-failure! :review-same-branch
                       "the review source is Main"))
    (when (not= (:branch-file-id t) (:file-id t))
      (review-failure! :review-target-not-main
                       "the review target is not the original Main file"))
    (when (not= (:file-id s) (:file-id t))
      (review-failure! :review-unrelated
                       "the review branches belong to different lineages"))
    (when (or (not= "active" (:status s))
              (not= "active" (:status t)))
      (review-failure! :review-inactive
                       "both branches must be active to merge"))
    {:s s :t t}))

(defn- merged-result
  "Replay of a completed execution. It reads the durable outcome and writes
   nothing, so a retried request cannot apply the submission twice."
  [cfg conn review profile-id]
  (let [merge (when (:merged-merge-id review)
                (db/exec-one! conn ["SELECT result_snapshot_id
                                      FROM logos_branch_merge
                                     WHERE id = ?"
                                    (:merged-merge-id review)]))]
    {:status "already-merged"
     :review-id (:id review)
     :generation (:generation review)
     :merge-id (:merged-merge-id review)
     :source-branch-id (:source-branch-id review)
     :target-branch-id (:target-branch-id review)
     :source-revn (:source-revn review)
     :target-revn (:target-revn review)
     :base-revn (:base-revn review)
     :base-kind (:base-kind review)
     :merge-history-id (:merge-history-id review)
     :merge-base-snapshot-id (:base-snapshot-id review)
     :merge-snapshot-id (:result-snapshot-id merge)
     :new-target-revn (:merged-revn review)
     :applied {}
     :merged-at (:merged-at review)
     :merged-by (:merged-by review)
     :review (review->summary cfg conn review profile-id)}))

(defn- merge-approved-review
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id review-id generation]}]
  ;; Lock order is review row, then the two working files sorted by id. The
  ;; approve command uses the same order, so the two cannot deadlock.
  (let [review (lock-review! conn review-id)]
    (check-read! cfg profile-id (:file-id review))

    (when-not (= generation (:generation review))
      (review-failure! :review-generation-stale
                       "the review submission generation changed"
                       :generation (:generation review)))

    (if (= "merged" (:status review))
      (-> (merged-result cfg conn review profile-id)
          (rph/with-meta {::audit/props {:review-id review-id
                                         :merge-id (:merged-merge-id review)
                                         :generation (:generation review)
                                         :status "already-merged"}}))
      (do
        (when-not (= "approved" (:status review))
          (review-failure! :review-not-approved
                           "only an approved review can be merged"
                           :status (:status review)))

        ;; The executor needs current edit authority on the protected Main.
        ;; For an Organization Project that is the explicit Project grant.
        (files/check-main-merge-permissions! cfg profile-id (:target-file-id review))

        (when (nil? (:reviewer-id review))
          (review-failure! :review-reviewer-missing
                           "an eligible reviewer must be assigned"))
        (when (= (:reviewer-id review) (:requester-id review))
          (review-failure! :review-self-approval
                           "the requester cannot approve their own review"))
        (when-not (manager? cfg (:reviewer-id review) (:file-id review))
          (review-failure! :review-reviewer-ineligible
                           "the reviewer no longer holds review authority"))

        (let [blockers (review-blockers cfg conn review)]
          (when (seq blockers)
            (review-failure! :review-stale
                             "the approval no longer matches the branch state"
                             :blockers blockers)))

        (let [{:keys [s t]} (check-execution-target! conn review)]
          (doseq [id (sort-by str [(:branch-file-id s) (:branch-file-id t)])]
            (db/xact-lock! conn id))

          ;; Authorization TOCTOU guard (IR1 R1): take the shared Project row
          ;; lock (`FOR SHARE OF p`, see `logos/sql:lock-project-row-for-merge`)
          ;; so the grant writer's `FOR UPDATE OF p` waits until this merge
          ;; commits, then re-check the executor's edit authority and the
          ;; reviewer's management eligibility under it. A demotion that
          ;; committed during the file-lock wait is therefore observed and the
          ;; merge fails closed. The shared mode keeps the merge compatible
          ;; with Publishing's `FOR SHARE` Project lock. Lock order stays
          ;; review -> files -> project; the grant writer takes only the Project
          ;; row / grant-row locks, so the two orders do not invert.
          ;; P0-018B1-CF6: `lock-merge-project-row!` locks standalone Projects
          ;; too, because the Team cleanup revokes those grants and serializes
          ;; on the same Project row.
          (logos/lock-merge-project-row! cfg conn (:target-file-id review))
          (files/check-main-merge-permissions! cfg profile-id (:target-file-id review))
          (when-not (manager? cfg (:reviewer-id review) (:file-id review))
            (review-failure! :review-reviewer-ineligible
                             "the reviewer no longer holds review authority"))

          ;; If this review generation has a Handoff, only its current accepted
          ;; instance can satisfy the gate. The project lock is held before the
          ;; Handoff row lock, matching lifecycle mutations and grant revocation.
          (when-let [handoff (db/exec-one! conn
                                           [sql:current-handoff-for-review
                                            review-id])]
            (when (or (not= (:generation review) (:generation handoff))
                      (seq (handoff-blockers cfg conn handoff)))
              (review-failure! :handoff-stale
                               "the applicable handoff no longer matches the review context"))
            (when-not (= "accepted" (:status handoff))
              (review-failure! :handoff-not-accepted
                               "the applicable developer handoff is not accepted"
                               :status (:status handoff))))

          ;; Revalidate under lock: branch lifecycle, approval freshness and
          ;; the authoritative preview the approval was bound to.
          (let [{:keys [s t]} (check-execution-target! conn review)
                blockers       (review-blockers cfg conn review)]
            (when (seq blockers)
              (review-failure! :review-stale
                               "the approval no longer matches the branch state"
                               :blockers blockers))

            (let [preview (logos/preview-result cfg conn profile-id
                                                (:source-branch-id review)
                                                (:target-branch-id review))
                  _       (check-preview-approvable! preview)
                  ctx     (preview-context preview)]
              (when-not (= (conj (pinned-context review) (:preview-digest review))
                           (conj (current-context ctx) (:preview-digest ctx)))
                (review-failure! :review-stale
                                 "the authoritative preview no longer matches the approval"))

              (let [{:keys [project-id] :as result}
                    (logos/execute-merge! cfg conn profile-id
                                          {:s s :t t :preview preview
                                           :capability {:file-id (:target-file-id review)
                                                        :review-id review-id
                                                        :purpose :review-merge}})
                    ;; A true no-change execution creates no ledger row, so
                    ;; it has no durable merge identity to reference.
                    merge-id  (when (some? (:checkpoint-snapshot-id result))
                                (:merge-id result))
                    timestamp (ct/now)
                    updated   (db/exec-one! conn [sql:set-review-merged
                                                  timestamp
                                                  profile-id
                                                  (:new-target-revn result)
                                                  merge-id
                                                  timestamp
                                                  review-id])]
                (record-event! conn {:review updated
                                     :actor-id profile-id
                                     :event-type :merged
                                     :from-status (:status review)
                                     :to-status "merged"
                                     :generation (:generation updated)})
                (-> (assoc (dissoc result :project-id)
                           :status (:status result)
                           :review-id review-id
                           :generation (:generation review)
                           :merged-at timestamp
                           :merged-by profile-id
                           :merged-revn (:new-target-revn result)
                           :merge-id merge-id
                           :review (review->summary cfg conn updated profile-id))
                    (rph/with-meta
                      {::audit/props
                       {:review-id review-id
                        :merge-id merge-id
                        :project-id project-id
                        :source-branch-id (:source-branch-id result)
                        :target-branch-id (:target-branch-id result)
                        :source-revn (:source-revn result)
                        :target-revn (:target-revn result)
                        :base-revn (:base-revn result)
                        :base-kind (:base-kind result)
                        :new-target-revn (:new-target-revn result)
                        :generation (:generation review)
                        :checkpoint-snapshot-id (:checkpoint-snapshot-id result)
                        :merge-snapshot-id (:merge-snapshot-id result)}}))))))))))

(sv/defmethod ::merge-approved-logos-branch-review
  "Execute the approved Main merge for one Review Request.

  The command accepts only the review identity and the submission generation
  the caller saw; it never accepts File changes. Under one transaction it
  locks the review row and both working files, revalidates the approval
  against the live branch state and the authoritative preview, applies the
  supported source changes to Main through the native File engine, records
  the durable merge ledger and marks the review merged.

  An approval is not a permanent permission token: a stale, revoked or
  superseded approval is rejected before any write."
  {::doc/added "2.20"
   ::sm/params schema:merge-approved-review
   ::sm/result schema:merge-execution}
  [cfg params]
  (assert-feature-enabled)
  (let [result (db/tx-run! cfg #(merge-approved-review % params))]
    (logos/publish-merge-notification! cfg result)))

;; --- Handoff (R2): developer handoff bound to an approved revision

(def ^:private sql:get-handoff
  "SELECT * FROM logos_branch_handoff WHERE id = ?")

(def ^:private sql:lock-handoff
  "SELECT * FROM logos_branch_handoff WHERE id = ? FOR UPDATE")

(def ^:private sql:get-handoffs-by-review
  "SELECT * FROM logos_branch_handoff
    WHERE review_id = ?
    ORDER BY created_at DESC, id DESC")

(def ^:private sql:insert-handoff
  "INSERT INTO logos_branch_handoff
     (id, review_id, file_id, source_branch_id, generation, source_revn,
      base_snapshot_id, preview_digest, created_by, spec, artifact_status,
      artifact_reference, status, created_at, modified_at)
   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'draft', ?, ?)
   RETURNING *")

(def ^:private sql:set-handoff-developer
  "UPDATE logos_branch_handoff
      SET developer_id = ?,
          status = CASE WHEN developer_id IS DISTINCT FROM ? THEN 'requested'
                        WHEN status = 'draft' THEN 'requested' ELSE status END,
          acknowledged_at = CASE WHEN developer_id IS DISTINCT FROM ? THEN NULL
                                 ELSE acknowledged_at END,
          acknowledged_by = CASE WHEN developer_id IS DISTINCT FROM ? THEN NULL
                                 ELSE acknowledged_by END,
          modified_at = ?
    WHERE id = ?
    RETURNING *")

(def ^:private sql:set-handoff-acknowledged
  "UPDATE logos_branch_handoff
      SET status = 'acknowledged',
          acknowledged_at = ?,
          acknowledged_by = ?,
          modified_at = ?
    WHERE id = ?
    RETURNING *")

(def ^:private sql:set-handoff-accepted
  "UPDATE logos_branch_handoff
      SET status = 'accepted', accepted_at = ?, accepted_by = ?, modified_at = ?
    WHERE id = ?
    RETURNING *")

(def ^:private sql:set-handoff-cancelled
  "UPDATE logos_branch_handoff
      SET status = 'cancelled', cancelled_at = ?, cancelled_by = ?, modified_at = ?
    WHERE id = ?
    RETURNING *")

(def ^:private sql:get-handoff-events
  "SELECT * FROM logos_branch_handoff_event
    WHERE handoff_id = ? ORDER BY created_at ASC, id ASC")

(def ^:private sql:insert-handoff-event
  "INSERT INTO logos_branch_handoff_event
     (id, handoff_id, actor_id, event_type, from_status, to_status,
      from_developer_id, to_developer_id, generation, source_revn,
      base_snapshot_id, preview_digest, created_at)
   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")

(def ^:private sql:current-handoff-for-review
  "SELECT * FROM logos_branch_handoff
    WHERE review_id = ?
    ORDER BY generation DESC, created_at DESC, id DESC
    LIMIT 1 FOR UPDATE")

(def ^:private schema:handoff
  [:map {:title "LogosBranchHandoff"}
   [:id ::sm/uuid]
   [:review-id ::sm/uuid]
   [:file-id ::sm/uuid]
   [:source-branch-id ::sm/uuid]
   [:generation ::sm/int]
   [:source-revn ::sm/int]
   [:base-snapshot-id [:maybe ::sm/uuid]]
   [:preview-digest ::sm/text]
   [:created-by [:maybe ::sm/uuid]]
   [:developer-id [:maybe ::sm/uuid]]
   [:spec ::sm/text]
   [:artifact-status [:enum "not-verified" "verified" "missing"]]
   [:artifact-reference [:maybe ::sm/text]]
   [:status [:enum "draft" "requested" "acknowledged" "accepted" "cancelled"]]
   [:effective-status [:enum "draft" "requested" "acknowledged" "accepted"
                       "cancelled" "stale"]]
   [:stale? :boolean]
   [:blockers [:vector ::sm/text]]
   [:acknowledged-at [:maybe ct/schema:inst]]
   [:acknowledged-by [:maybe ::sm/uuid]]
   [:accepted-at [:maybe ct/schema:inst]]
   [:accepted-by [:maybe ::sm/uuid]]
   [:cancelled-at [:maybe ct/schema:inst]]
   [:cancelled-by [:maybe ::sm/uuid]]
   [:events {:optional true} [:vector ::sm/any]]
   [:created-at ct/schema:inst]
   [:modified-at ct/schema:inst]])

(def ^:private schema:create-handoff
  [:map {:title "create-logos-branch-handoff" :closed true}
   [:review-id ::sm/uuid]
   [:spec [:string {:max 8000 :min 1}]]
   [:artifact-status {:optional true}
    [:enum "not-verified" "missing" "verified"]]
   [:artifact-reference {:optional true} [:maybe [:string {:max 500}]]]])

(def ^:private schema:handoff-id
  [:map {:title "logos-branch-handoff-id" :closed true}
   [:handoff-id ::sm/uuid]])

(def ^:private schema:assign-handoff-developer
  [:map {:title "assign-logos-branch-handoff-developer" :closed true}
   [:handoff-id ::sm/uuid]
   [:email [:string {:max 254 :min 3}]]])

(declare record-handoff-event! lock-handoff-context!)

(defn- handoff-blockers
  "Derived reasons the handoff no longer points at the approved revision.
   Staleness is never persisted: it is recomputed from the live review."
  [cfg conn handoff]
  (let [review (db/exec-one! conn [sql:get-review (:review-id handoff)])]
    (cond-> []
      (nil? review)
      (conj "review-missing")

      (and review
           (not (or (= "approved" (:status review))
                    (and (= "merged" (:status review))
                         (= "accepted" (:status handoff))))))
      (conj "review-not-approved")

      (and review (not= (:file-id handoff) (:file-id review)))
      (conj "review-file-changed")

      (and review (not= (:source-branch-id handoff)
                        (:source-branch-id review)))
      (conj "review-source-changed")

      (and review (not= (:generation handoff) (:generation review)))
      (conj "review-generation-changed")

      (and review (not= (:source-revn handoff) (:source-revn review)))
      (conj "review-revision-changed")

      (and review (not= (:base-snapshot-id handoff)
                        (:base-snapshot-id review)))
      (conj "review-base-changed")

      (and review (not= (:preview-digest handoff) (:preview-digest review)))
      (conj "review-preview-changed")

      (and review (seq (review-blockers cfg conn review)))
      (conj "review-stale"))))

(defn- handoff->summary
  [cfg conn handoff]
  (let [blockers (handoff-blockers cfg conn handoff)
        events   (db/exec! conn [sql:get-handoff-events (:id handoff)])]
    (-> handoff
        (assoc :stale? (boolean (seq blockers)))
        (assoc :blockers blockers
               :events (mapv (fn [event]
                               (select-keys event
                                            [:id :actor-id :event-type
                                             :from-status :to-status
                                             :from-developer-id :to-developer-id
                                             :generation :source-revn
                                             :base-snapshot-id :preview-digest
                                             :created-at]))
                             events))
        (assoc :effective-status (if (seq blockers) "stale" (:status handoff))))))

(defn- record-handoff-event!
  [conn handoff {:keys [actor-id event-type from-status to-status
                        from-developer-id to-developer-id]}]
  (db/exec-one! conn [sql:insert-handoff-event
                      (uuid/next) (:id handoff) actor-id (name event-type)
                      from-status to-status from-developer-id to-developer-id
                      (:generation handoff) (:source-revn handoff)
                      (:base-snapshot-id handoff) (:preview-digest handoff)
                      (ct/now)]))

(defn- lock-handoff-context!
  "Lock in the shared review -> project -> handoff order. Authorization
  callers recheck their current grant only after these locks are held."
  [{:keys [::db/conn] :as cfg} handoff-id]
  (let [before (or (db/exec-one! conn [sql:get-handoff handoff-id]) (not-found!))
        review (lock-review! conn (:review-id before))]
    (logos/lock-merge-project-row! cfg conn (:file-id before))
    (let [handoff (or (db/exec-one! conn [sql:lock-handoff handoff-id])
                      (not-found!))]
      (when-not (and (= (:id review) (:review-id handoff))
                     (= (:file-id review) (:file-id handoff)))
        (not-found!))
      handoff)))

(defn- create-handoff
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id review-id spec artifact-status artifact-reference]}]
  (let [review (lock-review! conn review-id)]
    (logos/lock-merge-project-row! cfg conn (:file-id review))
    (check-read! cfg profile-id (:file-id review))
    (when-not (or (= profile-id (:requester-id review))
                  (manager? cfg profile-id (:file-id review)))
      (not-found!))
    (when-not (= "approved" (:status review))
      (review-failure! :handoff-review-not-approved
                       "a handoff requires an approved review"
                       :status (:status review)))
    (when (seq (review-blockers cfg conn review))
      (review-failure! :handoff-review-stale
                       "the review is stale; resubmit and approve before handoff"))
    (when (db/exec-one! conn
                        ["SELECT id FROM logos_branch_handoff
                           WHERE review_id = ? AND generation = ?
                             AND status <> 'cancelled'
                           LIMIT 1"
                         review-id (:generation review)])
      (review-failure! :handoff-exists
                       "cancel the current handoff before creating a replacement"))
    (when (and (= "verified" artifact-status)
               (str/blank? artifact-reference))
      (review-failure! :handoff-verified-needs-reference
                       "a verified artifact requires a reference"))
    (when (= "verified" artifact-status)
      (review-failure! :handoff-artifact-unverified
                       "artifact references are not independently verified"))
    (let [timestamp (ct/now)
          handoff   (db/exec-one! conn [sql:insert-handoff
                                        (uuid/next)
                                        review-id
                                        (:file-id review)
                                        (:source-branch-id review)
                                        (:generation review)
                                        (:source-revn review)
                                        (:base-snapshot-id review)
                                        (:preview-digest review)
                                        profile-id
                                        (str/trim spec)
                                        (or artifact-status "not-verified")
                                        artifact-reference
                                        timestamp
                                        timestamp])]
      (record-handoff-event! conn handoff
                             {:actor-id profile-id
                              :event-type :created
                              :to-status "draft"
                              :to-developer-id (:developer-id handoff)})
      (-> (handoff->summary cfg conn handoff)
          (rph/with-meta
            {::audit/props
             {:handoff-id (:id handoff)
              :review-id review-id
              :file-id (:file-id review)
              :generation (:generation handoff)}})))))

(sv/defmethod ::create-logos-branch-handoff
  "Create a developer handoff pinned to an approved, non-stale review. The
  server copies the review's pinned revision context; it never accepts a
  client-supplied revision. Only the review requester or a direct Project
  owner/admin may create it. A handoff grants no merge right."
  {::doc/added "2.20"
   ::sm/params schema:create-handoff
   ::sm/result schema:handoff
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (create-handoff cfg params))

(defn- resolve-developer!
  [cfg conn {:keys [email file-id]}]
  (let [email   (str/trim email)
        profile (when-not (str/blank? email)
                  (db/exec-one! conn [sql:active-profile-by-email email]))]
    (when (or (nil? profile) (= uuid/zero (:id profile)))
      (review-failure! :invalid-developer "developer profile not found"))
    (when-not (perms/get-file-content-permissions cfg (:id profile) file-id)
      (review-failure! :invalid-developer "developer must hold project access"))
    profile))

(defn- assign-handoff-developer
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id handoff-id email]}]
  (let [handoff (lock-handoff-context! cfg handoff-id)]
    (check-manager! cfg profile-id (:file-id handoff))
    (when (contains? #{"cancelled" "accepted"} (:status handoff))
      (review-failure! :handoff-not-assignable
                       "the handoff is closed"
                       :status (:status handoff)))
    (let [developer (resolve-developer! cfg conn {:email email
                                                  :file-id (:file-id handoff)})
          changed?  (not= (:developer-id handoff) (:id developer))
          updated   (if changed?
                      (db/exec-one! conn [sql:set-handoff-developer
                                          (:id developer)
                                          (:id developer)
                                          (:id developer)
                                          (:id developer)
                                          (ct/now)
                                          handoff-id])
                      handoff)]
      (when changed?
        (record-handoff-event! conn updated
                               {:actor-id profile-id
                                :event-type (if (:developer-id handoff)
                                              :developer-reassigned
                                              :developer-assigned)
                                :from-status (:status handoff)
                                :to-status (:status updated)
                                :from-developer-id (:developer-id handoff)
                                :to-developer-id (:developer-id updated)}))
      (-> (handoff->summary cfg conn updated)
          (rph/with-meta
            {::audit/props
             {:handoff-id handoff-id
              :developer-id (:id developer)
              :file-id (:file-id handoff)}})))))

(sv/defmethod ::assign-logos-branch-handoff-developer
  "Assign or change the developer of a handoff. Only a direct Project
  owner/admin may call it. The developer must be an active profile with
  project access. Assignment moves a draft handoff to requested."
  {::doc/added "2.20"
   ::sm/params schema:assign-handoff-developer
   ::sm/result schema:handoff
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (assign-handoff-developer cfg params))

(defn- acknowledge-handoff
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id handoff-id]}]
  (let [handoff (lock-handoff-context! cfg handoff-id)]
    (check-read! cfg profile-id (:file-id handoff))
    (when-not (= profile-id (:developer-id handoff))
      (not-found!))
    (when-not (contains? #{"requested" "acknowledged"} (:status handoff))
      (review-failure! :handoff-not-requested
                       "only a requested handoff can be acknowledged"
                       :status (:status handoff)))
    (when (seq (handoff-blockers cfg conn handoff))
      (review-failure! :handoff-stale
                       "the handoff no longer points at the approved revision"))
    (let [changed?  (= "requested" (:status handoff))
          timestamp (ct/now)
          updated   (if changed?
                      (db/exec-one! conn [sql:set-handoff-acknowledged
                                          timestamp
                                          profile-id
                                          timestamp
                                          handoff-id])
                      handoff)]
      (when changed?
        (record-handoff-event! conn updated
                               {:actor-id profile-id
                                :event-type :acknowledged
                                :from-status "requested"
                                :to-status "acknowledged"
                                :from-developer-id (:developer-id handoff)
                                :to-developer-id (:developer-id handoff)}))
      (-> (handoff->summary cfg conn updated)
          (rph/with-meta
            {::audit/props
             {:handoff-id handoff-id
              :file-id (:file-id handoff)
              :generation (:generation handoff)}})))))

(sv/defmethod ::acknowledge-logos-branch-handoff
  "Acknowledge a requested handoff. Only the assigned developer may call it,
  and only while the handoff still points at the approved revision.
  Acknowledgment is an explicit developer fact; it grants no merge right."
  {::doc/added "2.20"
   ::sm/params schema:handoff-id
   ::sm/result schema:handoff
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (acknowledge-handoff cfg params))

(defn- accept-handoff
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id handoff-id]}]
  (let [handoff (lock-handoff-context! cfg handoff-id)]
    (check-read! cfg profile-id (:file-id handoff))
    (when-not (= profile-id (:developer-id handoff))
      (not-found!))
    (when (seq (handoff-blockers cfg conn handoff))
      (review-failure! :handoff-stale
                       "the handoff no longer points at the approved revision"))
    (when-not (contains? #{"acknowledged" "accepted"} (:status handoff))
      (review-failure! :handoff-not-acknowledged
                       "the assigned developer must acknowledge before acceptance"
                       :status (:status handoff)))
    (let [changed? (= "acknowledged" (:status handoff))
          timestamp (ct/now)
          updated (if changed?
                    (db/exec-one! conn [sql:set-handoff-accepted timestamp
                                        profile-id timestamp handoff-id])
                    handoff)]
      (when changed?
        (record-handoff-event! conn updated
                               {:actor-id profile-id
                                :event-type :accepted
                                :from-status "acknowledged"
                                :to-status "accepted"
                                :from-developer-id (:developer-id handoff)
                                :to-developer-id (:developer-id handoff)}))
      (-> (handoff->summary cfg conn updated)
          (rph/with-meta
            {::audit/props {:handoff-id handoff-id
                            :file-id (:file-id handoff)
                            :generation (:generation handoff)}})))))

(sv/defmethod ::accept-logos-branch-handoff
  "Accept an acknowledged Handoff as its currently assigned Developer.
  This acceptance records receipt and never grants merge permission."
  {::doc/added "2.20"
   ::sm/params schema:handoff-id
   ::sm/result schema:handoff
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (accept-handoff cfg params))

(defn- cancel-handoff
  [{:keys [::db/conn] :as cfg}
   {:keys [::rpc/profile-id handoff-id]}]
  (let [handoff (lock-handoff-context! cfg handoff-id)
        authorized? (or (manager? cfg profile-id (:file-id handoff))
                        (and (= profile-id (:created-by handoff))
                             (files/has-edit-permissions?
                              cfg profile-id (:file-id handoff))))]
    (when-not authorized? (not-found!))
    (cond
      (= "cancelled" (:status handoff))
      (handoff->summary cfg conn handoff)

      (= "accepted" (:status handoff))
      (review-failure! :handoff-terminal
                       "an accepted handoff cannot be cancelled")

      :else
      (let [timestamp (ct/now)
            updated (db/exec-one! conn [sql:set-handoff-cancelled timestamp
                                        profile-id timestamp handoff-id])]
        (record-handoff-event! conn updated
                               {:actor-id profile-id
                                :event-type :cancelled
                                :from-status (:status handoff)
                                :to-status "cancelled"
                                :from-developer-id (:developer-id handoff)
                                :to-developer-id (:developer-id handoff)})
        (handoff->summary cfg conn updated)))))

(sv/defmethod ::cancel-logos-branch-handoff
  "Cancel a non-accepted Handoff as its creator with current Project edit
  access, or as a current direct Project owner/admin."
  {::doc/added "2.20"
   ::sm/params schema:handoff-id
   ::sm/result schema:handoff
   ::db/transaction true}
  [cfg params]
  (assert-feature-enabled)
  (cancel-handoff cfg params))

(sv/defmethod ::get-logos-branch-handoff
  "Read one handoff with its derived staleness. A handoff the caller cannot
  read resolves to not-found."
  {::doc/added "2.20"
   ::sm/params schema:handoff-id
   ::sm/result schema:handoff}
  [cfg {:keys [::rpc/profile-id handoff-id]}]
  (assert-feature-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (let [handoff (or (db/exec-one! conn [sql:get-handoff handoff-id])
                               (not-found!))]
               (check-read! cfg profile-id (:file-id handoff))
               (handoff->summary cfg conn handoff)))))

(def ^:private schema:get-handoffs
  [:map {:title "get-logos-branch-handoffs" :closed true}
   [:review-id ::sm/uuid]])

(sv/defmethod ::get-logos-branch-handoffs
  "List the handoffs of a review the caller can read, newest first, each with
  its derived staleness."
  {::doc/added "2.20"
   ::sm/params schema:get-handoffs
   ::sm/result [:vector schema:handoff]}
  [cfg {:keys [::rpc/profile-id review-id]}]
  (assert-feature-enabled)
  (db/run! cfg
           (fn [{:keys [::db/conn]}]
             (let [review (get-review! conn review-id)]
               (check-read! cfg profile-id (:file-id review))
               (->> (db/exec! conn [sql:get-handoffs-by-review review-id])
                    (mapv #(handoff->summary cfg conn %)))))))
