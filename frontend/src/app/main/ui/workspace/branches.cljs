;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.main.ui.workspace.branches
  "Logos Branch selector, creation and non-Main merge workflow (P0-012E).

   The bar lives inside the native Workspace and calls only the existing
   Branch RPCs. Switching a branch is a normal Workspace navigation keyed by
   the branch working file id, so the native File load, persistence and
   websocket lifecycle run unchanged. The merge surface submits only the
   preview context and digest the server returned; it never builds a plan.
   Everything is gated by `:logos-branches`."
  (:require-macros [app.main.style :as stl])
  (:require
   [app.common.data.macros :as dm]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.config :as cf]
   [app.main.data.persistence :as dps]
   [app.main.data.workspace :as dw]
   [app.main.refs :as refs]
   [app.main.repo :as rp]
   [app.main.router :as rt]
   [app.main.store :as st]
   [app.util.i18n :refer [tr]]
   [beicon.v2.core :as rx]
   [cuerdas.core :as str]
   [potok.v2.core :as ptk]
   [rumext.v2 :as mf]))

(def ^:private max-name-length 120)

(defn- branch-label
  [branch]
  (if (:is-main branch)
    (tr "logos.branches.main")
    (:name branch)))

(defn- branch-ancestry
  [branches current]
  (loop [branch  current
         visited #{}
         labels  []]
    (if (or (nil? branch) (contains? visited (:id branch)))
      (str/join " / " (reverse labels))
      (recur (some (fn [candidate]
                     (when (= (:id candidate) (:source-branch-id branch))
                       candidate))
                   branches)
             (conj visited (:id branch))
             (conj labels (branch-label branch))))))

(defn- branch-status-label
  [status]
  (case status
    "active" (tr "labels.active")
    status))

(defn- nav-to-branch!
  "Switch the Workspace to a branch working file. `source-file-id` stays the
   lineage root so the selector can always list the branches again after a
   reload or a direct link."
  [team-id project-id source-file-id branch-file-id]
  (st/emit! (rt/nav :workspace
                    {:team-id team-id
                     :project-id project-id
                     :source-file-id source-file-id
                     :file-id branch-file-id})))

(defn- create-error-message
  [cause]
  (let [{:keys [type code]} (ex-data cause)]
    (cond
      (= code :branch-name-conflict)     (tr "logos.branches.error-name-conflict")
      (= code :branch-archived)          (tr "logos.branches.error-archived")
      (= code :invalid-name)             (tr "logos.branches.error-invalid")
      (= code :feature-disabled)         (tr "logos.branches.error-feature-disabled")
      (= code :branch-unsaved-changes)   (tr "logos.branches.error-unsaved-changes")
      (= type :not-found)                (tr "logos.branches.error-not-authorized")
      (= type :insufficient-permissions) (tr "logos.branches.error-not-authorized")
      :else                              (tr "logos.branches.error-generic"))))

(defn- merge-error-message
  [cause]
  (let [{:keys [type code]} (ex-data cause)]
    (cond
      (= code :merge-preview-stale)       (tr "logos.branches.merge-stale")
      (= code :merge-preview-conflict)    (tr "logos.branches.preview-conflict")
      (= code :merge-preview-unsupported) (tr "logos.branches.preview-unsupported")
      (= code :merge-preview-truncated)   (tr "logos.branches.preview-truncated")
      (= code :merge-target-is-main)      (tr "logos.branches.target-main-blocked")
      (= code :merge-unsafe-base)         (tr "logos.branches.merge-unsafe-base")
      (= type :not-found)                 (tr "logos.branches.merge-not-authorized")
      (= type :insufficient-permissions)  (tr "logos.branches.merge-not-authorized")
      :else                               (tr "logos.branches.merge-error"))))

(defn- preview-status-message
  [status]
  (case status
    "ok"              nil
    "same-branch"     (tr "logos.branches.preview-same-branch")
    "unrelated"       (tr "logos.branches.preview-unrelated")
    "missing-history" (tr "logos.branches.preview-missing-history")
    "unsafe-base"     (tr "logos.branches.preview-unsafe-base")
    "inactive"        (tr "logos.branches.preview-inactive")
    "unavailable"     (tr "logos.branches.preview-error")
    nil))

(def ^:private summary-rows
  [[:source-only "logos.branches.summary-source-only"]
   [:compatible  "logos.branches.summary-compatible"]
   [:identical   "logos.branches.summary-identical"]
   [:target-only "logos.branches.summary-target-only"]
   [:conflict    "logos.branches.summary-conflict"]
   [:unsupported "logos.branches.summary-unsupported"]])

(defn- preview-blockers
  "Human-readable reasons the current preview cannot be merged."
  [preview]
  (let [summary (:summary preview)]
    (cond-> []
      (not= "ok" (:status preview))        (conj (preview-status-message (:status preview)))
      (:truncated? preview)                (conj (tr "logos.branches.preview-truncated"))
      (pos? (get summary :conflict 0))     (conj (tr "logos.branches.preview-conflict"))
      (pos? (get summary :unsupported 0))  (conj (tr "logos.branches.preview-unsupported")))))

(mf/defc change-row*
  [{:keys [change]}]
  (let [scope  (:scope change)
        kind   (:kind change)
        op     (:op change)
        page   (some-> (:page-id change) dm/str (subs 0 8))
        object (some-> (:object-id change) dm/str (subs 0 8))
        key    (some-> (:key change) name)]
    [:li {:class (stl/css :change-row)
          :data-testid "branch-change-row"}
     [:span {:class (stl/css :change-kind)} kind]
     [:span {:class (stl/css :change-detail)}
      (str scope " · " op
           (when page (str " · page " page))
           (when object (str " · object " object))
           (when key (str " · " key)))]]))

(mf/defc create-branch-modal*
  {::mf/private true}
  [{:keys [source-file-id current-branch-id is-main on-close on-created]}]
  (let [name*       (mf/use-state "")
        error*      (mf/use-state nil)
        submitting* (mf/use-state false)
        sub*        (mf/use-memo #(atom nil))

        ;; A plain function, recreated on each render, so it always reads the
        ;; live `name*` value. `mf/use-state` returns a per-render snapshot,
        ;; so a memoized handler would keep the blank initial value.
        submit!
        (fn [event]
          (.preventDefault event)
          (let [name (str/trim @name*)]
            (cond
              (str/blank? name)
              (reset! error* (tr "logos.branches.name-required"))

              (> (count name) max-name-length)
              (reset! error* (tr "logos.branches.name-too-long"))

              :else
              (do
                (reset! submitting* true)
                (reset! error* nil)
                (when-let [old @sub*] (rx/dispose! old))
                (reset! sub*
                        (->> (rx/concat
                              (dps/force-persist-files-and-wait
                               #{source-file-id} 120000)
                              (rx/of :branch-create-ready))
                             (rx/mapcat
                              (fn [_]
                                (if (dps/unsaved-changes? @refs/persistence
                                                          #{source-file-id})
                                  (rx/throw (ex-info "Save File changes before creating a Branch"
                                                     {:type :persistence
                                                      :code :branch-unsaved-changes}))
                                  (rp/cmd! :create-logos-branch
                                           (cond-> {:file-id source-file-id
                                                    :name name}
                                             (not is-main)
                                             (assoc :source-branch-id current-branch-id))))))
                             (rx/subs!
                              (fn [branch]
                                (reset! submitting* false)
                                (on-created branch))
                              (fn [cause]
                                (reset! submitting* false)
                                (reset! error* (create-error-message cause))))))))))]
    (mf/with-effect []
      (fn [] (when-let [s @sub*] (rx/dispose! s))))

    [:div {:class (stl/css :overlay)
           :data-testid "branch-create-modal"}
     [:form {:class (stl/css :dialog)
             :on-submit submit!
             :on-key-down (fn [event]
                            (when (= "Escape" (.-key event)) (on-close)))}
      [:h2 {:class (stl/css :dialog-title)} (tr "logos.branches.create-title")]
      [:label {:class (stl/css :field)}
       [:span {:class (stl/css :field-label)} (tr "logos.branches.name")]
       [:input {:class (stl/css :field-input)
                :type "text"
                :name "branch-name"
                :value @name*
                :max-length max-name-length
                :auto-focus true
                :disabled @submitting*
                :data-testid "branch-create-name-input"
                :on-change #(do (reset! name* (.. % -target -value))
                                (reset! error* nil))}]]
      (when (some? @error*)
        [:div {:class (stl/css :field-error)
               :role "alert"
               :data-testid "branch-create-error"}
         @error*])
      [:div {:class (stl/css :dialog-actions)}
       [:button {:type "submit"
                 :class (stl/css :primary-button)
                 :disabled (or @submitting* (str/blank? @name*))
                 :data-testid "branch-create-submit"}
        (tr "logos.branches.create-submit")]
       [:button {:type "button"
                 :class (stl/css :secondary-button)
                 :disabled @submitting*
                 :data-testid "branch-create-cancel"
                 :on-click on-close}
        (tr "labels.cancel")]]]]))

(mf/defc merge-modal*
  {::mf/private true}
  [{:keys [branches current-branch-id current-file-id read-only? on-close]}]
  (let [candidates   (remove :is-main branches)
        initial-src  (or (some (fn [b] (when (= (:id b) current-branch-id) (:id b)))
                               candidates)
                         (:id (first candidates)))
        source*      (mf/use-state initial-src)
        target*      (mf/use-state (some (fn [b] (when (not= (:id b) initial-src) (:id b)))
                                         candidates))
        preview*     (mf/use-state nil)
        loading*     (mf/use-state false)
        error*       (mf/use-state nil)
        stale*       (mf/use-state false)
        merging*     (mf/use-state false)
        result*      (mf/use-state nil)
        preview-sub* (mf/use-memo #(atom nil))
        merge-sub*   (mf/use-memo #(atom nil))

        ;; These handlers are plain functions, recreated on each render, so
        ;; they read the live `source*`/`target*`/`preview*` snapshots instead
        ;; of the frozen values captured by a memoized callback.
        load-preview!
        (fn []
          (let [src @source* target @target*]
            (when (and (some? src) (some? target) (not= src target))
              (when-let [old @preview-sub*] (rx/dispose! old))
              (reset! loading* true)
              (reset! error* nil)
              (reset! result* nil)
              (reset! preview-sub*
                      (->> (rp/cmd! :get-logos-branch-merge-preview
                                    {:source-branch-id src
                                     :target-branch-id target})
                           (rx/subs!
                            (fn [preview]
                              (reset! loading* false)
                              (reset! preview* preview))
                            (fn [cause]
                              (reset! loading* false)
                              (reset! preview* nil)
                              (reset! error* (merge-error-message cause)))))))))

        on-source-change
        (fn [event]
          (reset! stale* false)
          (let [src (uuid/parse* (.. event -target -value))]
            (reset! source* src)
            ;; The target select excludes the source. If the new source equals
            ;; the current target, the target would keep a stale value that no
            ;; longer matches any option, so pick another valid candidate.
            (when (= src @target*)
              (reset! target*
                      (some (fn [b] (when (not= (:id b) src) (:id b)))
                            candidates)))
            (load-preview!)))

        on-target-change
        (fn [event]
          (reset! stale* false)
          (reset! target* (uuid/parse* (.. event -target -value)))
          (load-preview!))

        apply-merge!
        (fn []
          (let [preview @preview*]
            (when (and preview (empty? (preview-blockers preview)))
              (when-let [old @merge-sub*] (rx/dispose! old))
              (reset! merging* true)
              (reset! stale* false)
              (reset! error* nil)
              (reset! merge-sub*
                      (->> (rp/cmd! :merge-logos-branch
                                    {:source-branch-id (:source-branch-id preview)
                                     :target-branch-id (:target-branch-id preview)
                                     :source-revn (:source-revn preview)
                                     :target-revn (:target-revn preview)
                                     :base-revn (:base-revn preview)
                                     :preview-digest (:digest preview)})
                           (rx/subs!
                            (fn [result]
                              (reset! merging* false)
                              (reset! result* result)
                              (when (= (:target-file-id preview) current-file-id)
                                (st/emit! (ptk/event ::dw/reload-current-file))))
                            (fn [cause]
                              (reset! merging* false)
                              (reset! error* (merge-error-message cause))
                              (when (= :merge-preview-stale (-> cause ex-data :code))
                                (reset! stale* true)
                                (load-preview!)))))))))]

    (mf/with-effect []
      (load-preview!)
      (fn []
        (when-let [s @preview-sub*] (rx/dispose! s))
        (when-let [s @merge-sub*] (rx/dispose! s))))

    (let [preview    @preview*
          blockers   (when preview (remove nil? (preview-blockers preview)))
          can-merge? (and (some? preview)
                          (empty? blockers)
                          (not read-only?)
                          (not @merging*)
                          (nil? @result*))]
      [:div {:class (stl/css :overlay)
             :data-testid "branch-merge-modal"}
       [:div {:class (stl/css :dialog :merge-dialog)}
        [:h2 {:class (stl/css :dialog-title)} (tr "logos.branches.merge-title")]

        (if (empty? candidates)
          [:p {:class (stl/css :state) :data-testid "branch-merge-no-target"}
           (tr "logos.branches.merge-no-target")]
          [:*
           [:div {:class (stl/css :select-row)}
            [:label {:class (stl/css :field)}
             [:span {:class (stl/css :field-label)} (tr "logos.branches.source")]
             [:select {:class (stl/css :field-input)
                       :value (some-> @source* dm/str)
                       :data-testid "branch-merge-source-select"
                       :on-change on-source-change}
              (for [b candidates]
                [:option {:key (dm/str (:id b)) :value (dm/str (:id b))}
                 (:name b)])]]
            [:label {:class (stl/css :field)}
             [:span {:class (stl/css :field-label)} (tr "logos.branches.target")]
             [:select {:class (stl/css :field-input)
                       :value (some-> @target* dm/str)
                       :data-testid "branch-merge-target-select"
                       :on-change on-target-change}
              (for [b candidates :when (not= (:id b) @source*)]
                [:option {:key (dm/str (:id b)) :value (dm/str (:id b))}
                 (:name b)])]]]

           [:p {:class (stl/css :hint)} (tr "logos.branches.target-main-blocked")]

           (when @stale*
             [:p {:class (stl/css :hint)
                  :role "status"
                  :data-testid "branch-merge-stale-notice"}
              (tr "logos.branches.merge-stale")])

           (cond
             @loading*
             [:p {:class (stl/css :state) :data-testid "branch-merge-loading"}
              (tr "logos.branches.preview-loading")]

             (some? @error*)
             [:p {:class (stl/css :field-error) :role "alert"
                  :data-testid "branch-merge-error"}
              @error*]

             (some? preview)
             [:*
              [:p {:class (stl/css :revisions)
                   :data-testid "branch-merge-revisions"}
               (tr "logos.branches.revisions-value"
                   (str (:source-revn preview))
                   (str (:target-revn preview))
                   (str (:base-revn preview)))]
              [:p {:class (stl/css :hint)
                   :data-testid "branch-merge-base-kind"}
               (tr (if (= "merge" (:base-kind preview))
                     "logos.branches.base-merge"
                     "logos.branches.base-fork"))]
              [:ul {:class (stl/css :summary-list)
                    :data-testid "branch-merge-summary"}
               (for [[k key] summary-rows
                     :let [n (get (:summary preview) k 0)]
                     :when (pos? n)]
                 [:li {:key (name k)
                       :class (stl/css :summary-item)
                       :data-testid (str "branch-merge-summary-" (name k))}
                  [:span {:class (stl/css :summary-kind)} (tr key)]
                  [:span {:class (stl/css :summary-count)} (str n)]])]
              (when (seq (:changes preview))
                [:ul {:class (stl/css :change-list)
                      :data-testid "branch-merge-changes"}
                 (for [change (take 25 (:changes preview))]
                   [:> change-row* {:key (dm/str (hash change)) :change change}])])
              (when (seq blockers)
                [:ul {:class (stl/css :blocker-list)
                      :data-testid "branch-merge-blockers"}
                 (for [b blockers]
                   [:li {:key b :class (stl/css :blocker)} b])])
              (when @result*
                [:p {:class (stl/css :success)
                     :role "status"
                     :data-testid "branch-merge-result"}
                 (if (= "no-op" (:status @result*))
                   (tr "logos.branches.merge-noop")
                   (tr "logos.branches.merge-success"))])
              (when (and (empty? (:changes preview)) (nil? @result*))
                [:p {:class (stl/css :state) :data-testid "branch-merge-empty"}
                 (tr "logos.branches.empty-changes")])]

             :else nil)

           [:div {:class (stl/css :dialog-actions)}
            [:button {:type "button"
                      :class (stl/css :secondary-button)
                      :data-testid "branch-merge-refresh"
                      :disabled @loading*
                      :on-click load-preview!}
             (tr "logos.branches.refresh")]
            [:button {:type "button"
                      :class (stl/css :primary-button)
                      :data-testid "branch-merge-apply"
                      :disabled (not can-merge?)
                      :on-click apply-merge!}
             (tr "logos.branches.merge")]]])

        [:div {:class (stl/css :dialog-actions)}
         [:button {:type "button"
                   :class (stl/css :secondary-button)
                   :data-testid "branch-merge-close"
                   :on-click on-close}
          (tr "logos.branches.close")]]]])))


;; --- Review & Approval (P0-013B)

(defn- review-error-message
  [cause]
  (let [{:keys [type code]} (ex-data cause)]
    (cond
      (= code :review-exists)                 (tr "logos.reviews.error-exists")
      (= code :review-target-not-main)        (tr "logos.reviews.error-target-main")
      (= code :review-unrelated)              (tr "logos.reviews.error-unrelated")
      (= code :review-inactive)               (tr "logos.reviews.error-inactive")
      (= code :review-preview-conflict)       (tr "logos.branches.preview-conflict")
      (= code :review-preview-unsupported)    (tr "logos.branches.preview-unsupported")
      (= code :review-preview-truncated)      (tr "logos.branches.preview-truncated")
      (= code :review-preview-missing-history) (tr "logos.branches.preview-missing-history")
      (= code :review-preview-unsafe-base)    (tr "logos.branches.preview-unsafe-base")
      (= code :review-stale)                  (tr "logos.reviews.error-stale")
      (= code :review-not-open)               (tr "logos.reviews.error-not-open")
      (= code :review-generation-stale)       (tr "logos.reviews.error-stale")
      (= code :review-reviewer-missing)       (tr "logos.reviews.error-reviewer-missing")
      (= code :review-self-approval)          (tr "logos.reviews.error-self-approval")
      (= code :review-self-assignment)        (tr "logos.reviews.error-self-assignment")
      (= code :review-not-assigned-reviewer)  (tr "logos.reviews.error-not-reviewer")
      (= code :review-reviewer-ineligible)    (tr "logos.reviews.error-reviewer-ineligible")
      (= code :invalid-reviewer)              (tr "logos.reviews.error-reviewer-ineligible")
      (= code :review-cancelled)              (tr "logos.reviews.error-cancelled")
      (= code :feature-disabled)              (tr "logos.branches.error-feature-disabled")
      (= type :not-found)                     (tr "logos.reviews.error-not-authorized")
      (= type :insufficient-permissions)      (tr "logos.reviews.error-not-authorized")
      :else                                   (tr "logos.reviews.error-generic"))))

(defn- review-status-label
  [status]
  (case status
    "open"              (tr "logos.reviews.status-open")
    "changes-requested" (tr "logos.reviews.status-changes-requested")
    "approved"          (tr "logos.reviews.status-approved")
    "cancelled"         (tr "logos.reviews.status-cancelled")
    "merged"            (tr "logos.reviews.status-merged")
    "stale"             (tr "logos.reviews.status-stale")
    status))

(defn- review-blocker-label
  [blocker]
  (case blocker
    "source-advanced"       (tr "logos.reviews.blocker-source-advanced")
    "target-advanced"       (tr "logos.reviews.blocker-target-advanced")
    "base-advanced"         (tr "logos.reviews.blocker-base-advanced")
    "base-kind-changed"     (tr "logos.reviews.blocker-base-changed")
    "merge-history-changed" (tr "logos.reviews.blocker-history-changed")
    "base-snapshot-changed" (tr "logos.reviews.blocker-base-changed")
    "base-missing-history"  (tr "logos.branches.preview-missing-history")
    "base-unsafe-base"      (tr "logos.branches.preview-unsafe-base")
    "source-inactive"       (tr "logos.reviews.blocker-branch-inactive")
    "target-inactive"       (tr "logos.reviews.blocker-branch-inactive")
    "branch-missing"        (tr "logos.reviews.blocker-branch-inactive")
    "reviewer-missing"      (tr "logos.reviews.error-reviewer-missing")
    "reviewer-ineligible"   (tr "logos.reviews.error-reviewer-ineligible")
    blocker))

(defn- event-label
  [event-type]
  (case event-type
    "created"           (tr "logos.reviews.event-created")
    "reviewer-assigned" (tr "logos.reviews.event-reviewer-assigned")
    "reviewer-changed"  (tr "logos.reviews.event-reviewer-changed")
    "changes-requested" (tr "logos.reviews.event-changes-requested")
    "resubmitted"       (tr "logos.reviews.event-resubmitted")
    "approved"          (tr "logos.reviews.event-approved")
    "cancelled"         (tr "logos.reviews.event-cancelled")
    "merged"            (tr "logos.reviews.event-merged")
    event-type))

(mf/defc review-modal*
  {::mf/private true}
  [{:keys [source-branch-id target-branch-id current-profile-id read-only? on-close]}]
  (let [reviews*    (mf/use-state nil)
        preview*    (mf/use-state nil)
        loading*    (mf/use-state true)
        error*      (mf/use-state nil)
        busy*       (mf/use-state false)
        email*      (mf/use-state "")
        reason*     (mf/use-state "")
        detail*     (mf/use-state nil)
        merge-result* (mf/use-state nil)
        list-sub*   (mf/use-memo #(atom nil))
        cmd-sub*    (mf/use-memo #(atom nil))
        preview-sub* (mf/use-memo #(atom nil))

        load-preview!
        (fn []
          (when target-branch-id
            (when-let [old @preview-sub*] (rx/dispose! old))
            (reset! preview-sub*
                    (->> (rp/cmd! :get-logos-branch-merge-preview
                                  {:source-branch-id source-branch-id
                                   :target-branch-id target-branch-id})
                         (rx/subs!
                          (fn [preview] (reset! preview* preview))
                          (fn [_] (reset! preview* nil)))))))

        load-detail!
        (fn [review-id]
          (when review-id
            (->> (rp/cmd! :get-logos-branch-review {:review-id review-id})
                 (rx/subs! #(reset! detail* %)
                           (fn [_] (reset! detail* nil))))))

        load!
        (fn []
          (reset! loading* true)
          (reset! error* nil)
          (when-let [old @list-sub*] (rx/dispose! old))
          (reset! list-sub*
                  (->> (rp/cmd! :get-logos-branch-reviews
                                {:source-branch-id source-branch-id})
                       (rx/subs!
                        (fn [items]
                          (reset! reviews* (vec items))
                          (reset! loading* false)
                          (load-preview!)
                          (load-detail! (:id (first items))))
                        (fn [cause]
                          (reset! loading* false)
                          (reset! error* (review-error-message cause)))))))

        call!
        (fn [command params]
          (reset! busy* true)
          (reset! error* nil)
          (when-let [old @cmd-sub*] (rx/dispose! old))
          (reset! cmd-sub*
                  (->> (rp/cmd! command params)
                       (rx/subs!
                        (fn [_]
                          (reset! busy* false)
                          (load!))
                        (fn [cause]
                          (reset! busy* false)
                          (reset! error* (review-error-message cause)))))))

        ;; Executing an approved Main merge is the only way to write a
        ;; protected Main. The server revalidates the approval inside its
        ;; transaction, so this only submits the review identity and the
        ;; generation the caller saw; it never sends File changes.
        merge-main!
        (fn [review]
          (reset! busy* true)
          (reset! error* nil)
          (reset! merge-result* nil)
          (when-let [old @cmd-sub*] (rx/dispose! old))
          (reset! cmd-sub*
                  (->> (rp/cmd! :merge-approved-logos-branch-review
                                {:review-id (:id review)
                                 :generation (:generation review)})
                       (rx/subs!
                        (fn [result]
                          (reset! busy* false)
                          (reset! merge-result* result)
                          (load!))
                        (fn [cause]
                          (reset! busy* false)
                          (reset! error* (review-error-message cause))
                          ;; A stale or revoked approval must be re-read so
                          ;; the panel shows the current blockers instead of
                          ;; a dead Merge button.
                          (load!))))))]

    (mf/with-effect [source-branch-id target-branch-id]
      (load!)
      (fn []
        (when-let [s @list-sub*] (rx/dispose! s))
        (when-let [s @cmd-sub*] (rx/dispose! s))
        (when-let [s @preview-sub*] (rx/dispose! s))))

    (let [reviews    @reviews*
          latest     (first reviews)
          active     (some (fn [r] (when (contains? #{"open" "changes-requested" "approved"}
                                                    (:status r))
                                     r))
                           reviews)
          status     (:effective-status latest)
          reviewer?  (and latest (= (:reviewer-id latest) current-profile-id))
          can-approve? (and reviewer? (= "open" (:status latest)))
          can-request? (and reviewer?
                            (contains? #{"open" "approved"} (:status latest)))
          can-resubmit? (and latest (= "changes-requested" (:status latest)))
          can-cancel? (and latest (not= "cancelled" (:status latest)))
          ;; The server decides executability: an effective approval plus the
          ;; caller's current edit authority on the protected Main. The button
          ;; never appears on approval alone.
          can-execute? (true? (:can-execute? latest))
          blockers   (:blockers latest)
          preview-blockers* (when @preview*
                              (remove nil? (preview-blockers @preview*)))]
      [:div {:class (stl/css :overlay)
             :data-testid "review-modal"}
       [:div {:class (stl/css :dialog :merge-dialog)}
        [:h2 {:class (stl/css :dialog-title)} (tr "logos.reviews.title")]

        (cond
          @loading*
          [:p {:class (stl/css :state) :data-testid "review-loading"}
           (tr "logos.reviews.loading")]

          :else
          [:*
           (when (some? @error*)
             [:p {:class (stl/css :field-error) :role "alert"
                  :data-testid "review-error"}
              @error*])

           (if (nil? latest)
             [:p {:class (stl/css :state) :data-testid "review-empty"}
              (tr "logos.reviews.empty")]
             [:*
              [:p {:class (stl/css :revisions) :data-testid "review-status"}
               (tr "logos.reviews.status-line"
                   (review-status-label status)
                   (str (:generation latest)))]
              [:p {:class (stl/css :revisions) :data-testid "review-revisions"}
               (tr "logos.branches.revisions-value"
                   (str (:source-revn latest))
                   (str (:target-revn latest))
                   (str (:base-revn latest)))]
              [:p {:class (stl/css :hint) :data-testid "review-reviewer"}
               (if-let [rid (:reviewer-id latest)]
                 (tr "logos.reviews.reviewer-value" (str rid))
                 (tr "logos.reviews.reviewer-none"))]

              (when (seq blockers)
                [:ul {:class (stl/css :blocker-list)
                      :data-testid "review-blockers"}
                 (for [b blockers]
                   [:li {:key b :class (stl/css :blocker)}
                    (review-blocker-label b)])])

              (when (seq preview-blockers*)
                [:ul {:class (stl/css :blocker-list)
                      :data-testid "review-preview-blockers"}
                 (for [b preview-blockers*]
                   [:li {:key b :class (stl/css :blocker)} b])])

              (when (some? @preview*)
                [:*
                 [:ul {:class (stl/css :summary-list)
                       :data-testid "review-preview-summary"}
                  (for [[k key] summary-rows
                        :let [n (get (:summary @preview*) k 0)]
                        :when (pos? n)]
                    [:li {:key (name k)
                          :class (stl/css :summary-item)
                          :data-testid (str "review-summary-" (name k))}
                     [:span {:class (stl/css :summary-kind)} (tr key)]
                     [:span {:class (stl/css :summary-count)} (str n)]])]])

              ;; The execution outcome, distinct from the approval. Only the
              ;; merge command can set this, so success is never inferred from
              ;; an approval response.
              (when-let [result @merge-result*]
                [:p {:class (stl/css :merge-result)
                     :role "status"
                     :data-testid "review-merge-result"}
                 (case (:status result)
                   "ok"             (tr "logos.reviews.merge-result-ok"
                                        (str (:new-target-revn result)))
                   "no-op"          (tr "logos.reviews.merge-result-noop")
                   "already-merged" (tr "logos.reviews.merge-result-already")
                   (tr "logos.reviews.merge-result-generic"))])

              (when (and (seq (:events @detail*)))
                [:div {:data-testid "review-history"}
                 [:span {:class (stl/css :field-label)} (tr "logos.reviews.history")]
                 [:ul {:class (stl/css :change-list)}
                  (for [ev (:events @detail*)]
                    [:li {:key (dm/str (:id ev))
                          :class (stl/css :change-row)
                          :data-testid "review-history-row"}
                     [:span {:class (stl/css :change-kind)}
                      (event-label (:event-type ev))]
                     [:span {:class (stl/css :change-detail)}
                      (str "gen " (:generation ev)
                           (when-let [r (:reason ev)] (str " · " r)))]])]])])])

        [:div {:class (stl/css :select-row)}
         [:label {:class (stl/css :field)}
          [:span {:class (stl/css :field-label)} (tr "logos.reviews.reviewer-email")]
          [:input {:class (stl/css :field-input)
                   :type "email"
                   :value @email*
                   :disabled @busy*
                   :data-testid "review-email-input"
                   :on-change #(reset! email* (.. % -target -value))}]]
         [:button {:type "button"
                   :class (stl/css :secondary-button)
                   :disabled (or @busy* (str/blank? @email*) (nil? latest))
                   :data-testid "review-assign"
                   :on-click #(call! :assign-logos-branch-review-reviewer
                                     {:review-id (:id latest)
                                      :email (str/trim @email*)})}
          (tr "logos.reviews.assign")]]

        [:div {:class (stl/css :select-row)}
         [:label {:class (stl/css :field)}
          [:span {:class (stl/css :field-label)} (tr "logos.reviews.reason")]
          [:input {:class (stl/css :field-input)
                   :type "text"
                   :value @reason*
                   :disabled @busy*
                   :data-testid "review-reason-input"
                   :on-change #(reset! reason* (.. % -target -value))}]]
         [:button {:type "button"
                   :class (stl/css :secondary-button)
                   :disabled (or @busy* (str/blank? @reason*) (not can-request?))
                   :data-testid "review-request-changes"
                   :on-click #(call! :request-logos-branch-review-changes
                                     {:review-id (:id latest)
                                      :reason (str/trim @reason*)})}
          (tr "logos.reviews.request-changes")]]

        [:div {:class (stl/css :dialog-actions)}
         (when (nil? active)
           [:button {:type "button"
                     :class (stl/css :primary-button)
                     :disabled (or @busy* (nil? target-branch-id) read-only?)
                     :data-testid "review-create"
                     :on-click #(call! :create-logos-branch-review
                                       {:source-branch-id source-branch-id
                                        :target-branch-id target-branch-id})}
            (tr "logos.reviews.create")])
         (when can-resubmit?
           [:button {:type "button"
                     :class (stl/css :secondary-button)
                     :disabled @busy*
                     :data-testid "review-resubmit"
                     :on-click #(call! :resubmit-logos-branch-review
                                       {:review-id (:id latest)})}
            (tr "logos.reviews.resubmit")])
         (when can-cancel?
           [:button {:type "button"
                     :class (stl/css :secondary-button)
                     :disabled @busy*
                     :data-testid "review-cancel"
                     :on-click #(call! :cancel-logos-branch-review
                                       {:review-id (:id latest)})}
            (tr "logos.reviews.cancel")])
         [:button {:type "button"
                   :class (stl/css :primary-button)
                   :disabled (or @busy* (not can-approve?))
                   :data-testid "review-approve"
                   :on-click #(call! :approve-logos-branch-review
                                     {:review-id (:id latest)
                                      :generation (:generation latest)})}
          (tr "logos.reviews.approve")]
         ;; The only path that writes a protected Main. Shown only when the
         ;; server reports an effective approval and current edit authority.
         (when can-execute?
           [:button {:type "button"
                     :class (stl/css :primary-button)
                     :disabled @busy*
                     :data-testid "review-merge-main"
                     :on-click #(merge-main! latest)}
            (tr "logos.reviews.merge-main")])]

        [:div {:class (stl/css :dialog-actions)}
         [:button {:type "button"
                   :class (stl/css :secondary-button)
                   :data-testid "review-close"
                   :on-click on-close}
          (tr "logos.branches.close")]]]])))

(mf/defc branch-bar*
  {::mf/private true}
  [{:keys [file-id source-file-id team-id project-id read-only?]}]
  (let [branches* (mf/use-state nil)
        error*    (mf/use-state false)
        create*   (mf/use-state false)
        merge*    (mf/use-state false)
        review*   (mf/use-state false)
        profile   (mf/deref refs/profile)
        sub*      (mf/use-memo #(atom nil))

        load!
        (mf/use-fn
         (mf/deps source-file-id)
         (fn []
           (when-let [old @sub*] (rx/dispose! old))
           (reset! error* false)
           (reset! sub*
                   (->> (rp/cmd! :get-logos-branches {:file-id source-file-id})
                        (rx/subs!
                         (fn [items] (reset! branches* (vec items)))
                         (fn [_] (reset! error* true)))))))

        current
        (some (fn [b] (when (= (:branch-file-id b) file-id) b)) @branches*)

        ;; Plain function so it reads the live `branches*` list rather than the
        ;; nil snapshot captured on the first render.
        on-switch
        (fn [event]
          (let [branch-id (.. event -target -value)
                branch    (some (fn [b] (when (= (dm/str (:id b)) branch-id) b)) @branches*)]
            (when (and branch (not= (:branch-file-id branch) file-id))
              (nav-to-branch! team-id project-id source-file-id (:branch-file-id branch)))))

        on-created
        (mf/use-fn
         (fn [branch]
           (reset! create* false)
           (nav-to-branch! team-id project-id source-file-id (:branch-file-id branch))))

        open-create! (mf/use-fn #(reset! create* true))
        open-merge!  (mf/use-fn #(reset! merge* true))
        open-review! (mf/use-fn #(reset! review* true))
        close-create! (mf/use-fn #(reset! create* false))
        close-merge!  (mf/use-fn #(do (reset! merge* false) (load!)))
        close-review! (mf/use-fn #(do (reset! review* false) (load!)))
        main-branch   (some (fn [b] (when (:is-main b) b)) @branches*)]

    (mf/with-effect [source-file-id]
      (load!)
      (fn [] (when-let [s @sub*] (rx/dispose! s))))

    [:div {:class (stl/css :branch-bar)
           :data-testid "branches-bar"}
     [:span {:class (stl/css :bar-label)} (tr "logos.branches.current")]
     (if @error*
       [:span {:class (stl/css :bar-error) :data-testid "branches-error"}
        (tr "logos.branches.load-error")]
       [:select {:class (stl/css :branch-select)
                 :value (some-> current :id dm/str)
                 :data-testid "branch-select"
                 :on-change on-switch}
        (for [b @branches*]
          [:option {:key (dm/str (:id b)) :value (dm/str (:id b))}
           (branch-label b)])])
     [:span {:class (stl/css :current-name) :data-testid "branch-current-name"}
      (if current (branch-label current) "")]
     (when current
       [:details {:class (stl/css :branch-details)
                  :data-testid "branch-details"}
        [:summary (tr "logos.branches.details")]
        [:div {:class (stl/css :branch-details-content)}
         [:dl {:class (stl/css :branch-metadata-list)}
          [:dt (tr "logos.branches.ancestry")]
          [:dd {:data-testid "branch-ancestry"}
           (branch-ancestry @branches* current)]
          [:dt (tr "labels.status")]
          [:dd {:data-testid "branch-status"}
           (branch-status-label (:status current))]
          [:dt (tr "logos.branches.created")]
          [:dd
           [:time {:data-testid "branch-created-at"
                   :date-time (ct/format-inst (:created-at current) :iso)}
            (ct/format-inst (:created-at current) :localized-date-time)]]
          [:dt (tr "logos.branches.modified")]
          [:dd
           [:time {:data-testid "branch-modified-at"
                   :date-time (ct/format-inst (:modified-at current) :iso)}
            (ct/format-inst (:modified-at current) :localized-date-time)]]
          [:dt (tr "logos.branches.source-revision")]
          [:dd {:data-testid "branch-source-revn"}
           (:source-revn current)]
          [:dt (tr "logos.branches.working-revision")]
          [:dd {:data-testid "branch-working-revn"}
           (:working-revn current)]]]])
     (when (and (not read-only?) (not @error*))
       [:button {:type "button"
                 :class (stl/css :bar-button)
                 :data-testid "branch-create-button"
                 :on-click open-create!}
        (tr "logos.branches.create")])
     [:button {:type "button"
               :class (stl/css :bar-button)
               :data-testid "branch-compare-button"
               :disabled (or @error* (nil? @branches*))
               :on-click open-merge!}
      (tr "logos.branches.compare")]
     (when (and (contains? cf/flags :logos-branch-reviews)
                current (not (:is-main current)))
       [:button {:type "button"
                 :class (stl/css :bar-button)
                 :data-testid "branch-review-button"
                 :on-click open-review!}
        (tr "logos.reviews.open")])

     (when @create*
       [:> create-branch-modal* {:source-file-id source-file-id
                                 :current-branch-id (:id current)
                                 :is-main (boolean (:is-main current))
                                 :on-close close-create!
                                 :on-created on-created}])
     (when @merge*
       [:> merge-modal* {:branches @branches*
                         :current-branch-id (:id current)
                         :current-file-id file-id
                         :read-only? read-only?
                         :on-close close-merge!}])
     (when (and @review* current (not (:is-main current)))
       [:> review-modal* {:source-branch-id (:id current)
                          :target-branch-id (:id main-branch)
                          :current-profile-id (:id profile)
                          :read-only? read-only?
                          :on-close close-review!}])]))
