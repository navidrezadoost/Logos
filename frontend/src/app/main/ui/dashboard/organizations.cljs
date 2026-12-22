;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.main.ui.dashboard.organizations
  "Logos Organizations dashboard section (P0-010B1 / P0-011C).

   Lists the authenticated profile's organizations, the Organization Projects
   reachable through explicit Project grants, and offers Create Organization
   and Create Organization Project forms. Every value comes from the server:
   the lists are fetched on mount and the forms submit the same values the
   backend validates. Nothing is stored in localStorage."
  (:require-macros [app.main.style :as stl])
  (:require
   [app.common.data.macros :as dm]
   [app.config :as cf]
   [app.main.data.common :as dcm]
   [app.main.data.project :as dpj]
   [app.main.refs :as refs]
   [app.main.repo :as rp]
   [app.main.store :as st]
   [app.util.dom :as dom]
   [app.util.i18n :refer [tr]]
   [beicon.v2.core :as rx]
   [cuerdas.core :as str]
   [rumext.v2 :as mf]))

(def ^:private max-name-length 160)
(def ^:private max-description-length 2000)
(def ^:private max-project-name-length 250)

(def ^:private owner-roles
  #{"organization-owner" "organization-admin"})

(def ^:private all-organization-roles
  ["organization-owner" "organization-admin" "organization-member"])

(def ^:private admin-organization-roles
  ["organization-member"])

(defn- organization-role-options
  [owner?]
  (if owner? all-organization-roles admin-organization-roles))

(defn- validate
  "Mirror the server-side limits so the user gets a message before the round
   trip. Returns a translated string or nil."
  [name description]
  (cond
    (str/blank? name)
    (tr "logos.organizations.name-required")

    (> (count name) max-name-length)
    (tr "logos.organizations.name-too-long")

    (> (count description) max-description-length)
    (tr "logos.organizations.description-too-long")

    :else nil))

(defn- validate-project
  [name]
  (cond
    (str/blank? name)
    (tr "logos.organizations.projects.name-required")

    (> (count name) max-project-name-length)
    (tr "logos.organizations.projects.name-too-long")

    :else nil))

(defn- project-error-message
  "Translate the backend error for project creation. Unknown errors fall back
   to a generic message; we never show a raw server payload."
  [cause]
  (let [{:keys [type code]} (ex-data cause)]
    (cond
      (= code :feature-disabled)
      (tr "logos.organizations.projects.feature-disabled")

      (= type :not-found)
      (tr "logos.organizations.projects.not-authorized")

      (= type :insufficient-permissions)
      (tr "logos.organizations.projects.not-authorized")

      (= type :validation)
      (tr "logos.organizations.projects.invalid")

      :else
      (tr "logos.organizations.projects.create-error"))))

(defn- role-label
  [role]
  ;; Branch outside `tr`: the translation extractor only sees literal
  ;; `(tr "key")` call sites, so each role must be translated literally.
  (case role
    "organization-owner"  (tr "logos.organizations.owner")
    "organization-admin"  (tr "logos.organizations.admin")
    "organization-member" (tr "logos.organizations.member")
    (tr "logos.organizations.member")))

(defn- project-role-label
  [project]
  (cond
    (:is-owner project) (tr "logos.organizations.projects.role-owner")
    (:is-admin project) (tr "logos.organizations.projects.role-admin")
    (:can-edit project) (tr "logos.organizations.projects.role-editor")
    :else               (tr "logos.organizations.projects.role-viewer")))

(def ^:private all-project-roles
  ["project-owner" "project-admin" "project-editor" "project-viewer"])

(def ^:private admin-project-roles
  ["project-editor" "project-viewer"])

(defn- project-role-options
  [owner?]
  (if owner? all-project-roles admin-project-roles))

(defn- role-label-for
  [role]
  (case role
    "project-owner"  (tr "logos.organizations.projects.role-owner")
    "project-admin"  (tr "logos.organizations.projects.role-admin")
    "project-editor" (tr "logos.organizations.projects.role-editor")
    (tr "logos.organizations.projects.role-viewer")))

(defn- grant-error-message
  "Translate a grant or revoke failure. Unknown errors get a generic message;
  the raw server payload is never shown."
  [cause]
  (let [{:keys [type code]} (ex-data cause)]
    (cond
      (= code :feature-disabled)
      (tr "logos.organizations.projects.feature-disabled")

      (= code :invalid-profile)
      (tr "logos.organizations.projects.grant-invalid-profile")

      (= code :insufficient-permissions)
      (tr "logos.organizations.projects.grant-role-not-allowed")

      (= code :last-owner)
      (tr "logos.organizations.projects.grant-last-owner")

      (= type :not-found)
      (tr "logos.organizations.projects.grant-not-authorized")

      (= type :validation)
      (tr "logos.organizations.projects.grant-invalid")

      :else
      (tr "logos.organizations.projects.grant-error"))))

(defn- member-error-message
  "Translate a membership failure. Unknown errors get a generic message; the
  raw server payload is never shown."
  [cause]
  (let [{:keys [type code]} (ex-data cause)]
    (cond
      (= code :feature-disabled)
      (tr "logos.organizations.projects.feature-disabled")

      (= code :invalid-profile)
      (tr "logos.organizations.members.error-invalid-profile")

      (= code :insufficient-permissions)
      (tr "logos.organizations.members.error-role-not-allowed")

      (= code :last-owner)
      (tr "logos.organizations.members.error-last-owner")

      (= code :organization-owner-exists)
      (tr "logos.organizations.members.error-owner-exists")

      (= code :cant-remove-yourself)
      (tr "logos.organizations.members.error-self")

      (= type :not-found)
      (tr "logos.organizations.members.error-not-authorized")

      :else
      (tr "logos.organizations.members.error-generic"))))

(mf/defc organization-item*
  {::mf/private true}
  [{:keys [organization current-profile-id members members-loading?
           members-error? members-open? member-error member-pending?
           member-email member-role
           on-toggle-members on-add-member on-member-role-change
           on-member-remove on-member-email-change
           on-member-role-select-change]}]
  (let [description (:description organization)
        role        (:membership-role organization)
        org-id      (dm/str (:id organization))
        owner?      (= "organization-owner" role)
        admin?      (contains? owner-roles role)
        roles       (organization-role-options owner?)
        can-manage? (boolean admin?)]
    [:li {:class (stl/css :organization-item)
          :data-testid "organization-item"
          :data-organization-id org-id}
     [:div {:class (stl/css :organization-body)}
      [:span {:class (stl/css :organization-name)} (:name organization)]
      (when-not (str/blank? description)
        [:span {:class (stl/css :organization-description)} description])]
     ;; The role shown is whatever the server returned for this membership,
     ;; never a hardcoded "Owner".
     [:span {:class (stl/css :organization-role)
             :data-testid "organization-role"
             :data-role role}
      (role-label role)]
     (when admin?
       [:button {:type "button"
                 :class (stl/css :members-toggle)
                 :data-testid "organization-members-toggle"
                 :on-click #(on-toggle-members organization)}
        (tr "logos.organizations.members.open")])
     (when members-open?
       [:div {:class (stl/css :members-panel)
              :data-testid "organization-members-panel"}
        (if members-loading?
          [:span (tr "labels.loading")]
          [:*
           (when members-error?
             [:div {:class (stl/css :field-error)
                    :role "alert"
                    :data-testid "organization-members-load-error"}
              (tr "errors.generic")])
           (when-not members-error?
             (if (empty? members)
               [:div {:class (stl/css :state)
                      :data-testid "organization-members-empty"}
                (tr "logos.organizations.members.empty")]
               [:ul {:class (stl/css :member-list)
                     :data-testid "organization-members-list"}
                (for [{:keys [profile-id fullname email role status]} members]
                  (let [self?         (= (dm/str profile-id) (dm/str current-profile-id))
                        active?       (= "active" status)
                        row-editable? (and admin?
                                           active?
                                           (or owner?
                                               (= "organization-member" role)))]
                    [:li {:class (stl/css :member-item)
                          :key (dm/str profile-id)
                          :data-testid "organization-member"
                          :data-role role
                          :data-status status
                          :data-email email}
                     [:span {:class (stl/css :member-name)}
                      (or fullname email (dm/str profile-id))
                      (when self?
                        [:span {:class (stl/css :member-self)}
                         (tr "logos.organizations.members.you")])
                      (when-not active?
                        [:span {:class (stl/css :member-self)}
                         (tr "logos.organizations.members.removed")])]
                     (if row-editable?
                       [:select {:class (stl/css :member-role-select)
                                 :value role
                                 :disabled member-pending?
                                 :aria-label (tr "logos.organizations.members.role")
                                 :data-testid "organization-member-role"
                                 :on-change #(on-member-role-change
                                              organization profile-id
                                              (.. % -target -value))}
                        (for [r roles]
                          [:option {:key r :value r}
                           (role-label r)])]
                       [:span {:class (stl/css :member-role-static)
                               :data-testid "organization-member-role-static"}
                        (role-label role)])
                     (when (and row-editable? (not self?))
                       [:button {:type "button"
                                 :class (stl/css :member-remove-button)
                                 :disabled member-pending?
                                 :data-testid "organization-member-remove"
                                 :on-click #(on-member-remove organization profile-id)}
                        (tr "logos.organizations.members.remove")])]))]))

           (when can-manage?
             [:form {:class (stl/css :member-form)
                     :data-testid "organization-member-form"
                     :on-submit (fn [event]
                                  (dom/prevent-default event)
                                  (on-add-member organization
                                                 (get member-email org-id "")
                                                 (get member-role org-id (first roles))))}
              [:label {:class (stl/css :field)}
               [:span {:class (stl/css :field-label)}
                (tr "logos.organizations.members.email")]
               [:input {:class (stl/css :field-input)
                        :type "email"
                        :name "email"
                        :value (get member-email org-id "")
                        :placeholder "name@example.com"
                        :disabled member-pending?
                        :data-testid "organization-member-email"
                        :on-change #(on-member-email-change
                                     org-id (.. % -target -value))}]]
              [:label {:class (stl/css :field)}
               [:span {:class (stl/css :field-label)}
                (tr "logos.organizations.members.role")]
               [:select {:class (stl/css :field-input)
                         :name "role"
                         :value (get member-role org-id (first roles))
                         :disabled member-pending?
                         :data-testid "organization-member-role-select"
                         :on-change #(on-member-role-select-change
                                      org-id (.. % -target -value))}
                (for [r roles]
                  [:option {:key r :value r}
                   (role-label r)])]]
              [:button {:type "submit"
                        :class (stl/css :submit-button)
                        :disabled (or member-pending?
                                      (str/blank? (get member-email org-id "")))
                        :data-testid "organization-member-add"}
               (tr "logos.organizations.members.add")]])

           (when (some? member-error)
             [:div {:class (stl/css :field-error)
                    :role "alert"
                    :data-testid "organization-member-error"}
              member-error])])])]))


(mf/defc organization-project-item*
  {::mf/private true}
  [{:keys [project grants grants-loading? grant-error grant-pending?
           grant-email grant-role members
           on-open on-toggle-grants on-grant on-role-change on-revoke
           on-grant-email-change on-grant-role-change]}]
  (let [project-id (dm/str (:id project))
        owner?     (boolean (:is-owner project))
        admin?     (boolean (or (:is-owner project) (:is-admin project)))
        roles      (project-role-options owner?)
        grant-list (get grants project-id)]
    [:li {:class (stl/css :organization-project-item)
          :data-testid "organization-project-item"
          :data-organization-project-id project-id
          :data-organization-id (dm/str (:organization-id project))}
     [:div {:class (stl/css :organization-project-body)}
      [:span {:class (stl/css :organization-project-name)} (:name project)]
      [:span {:class (stl/css :organization-project-context)}
       (:organization-name project)
       " · "
       (dm/str (:file-count project))
       " "
       (tr "logos.organizations.projects.files")]
      [:span {:class (stl/css :organization-project-role)
              :data-testid "organization-project-role"}
       (project-role-label project)]]
     [:div {:class (stl/css :organization-project-actions)}
      [:button {:type "button"
                :class (stl/css :open-button)
                :data-testid "organization-project-open"
                :on-click #(on-open project)}
       (tr "logos.organizations.projects.open")]
      (when admin?
        [:button {:type "button"
                  :class (stl/css :access-button)
                  :data-testid "organization-project-access-toggle"
                  :on-click #(on-toggle-grants project)}
         (tr "logos.organizations.projects.access")])]
     (when (contains? grants project-id)
       [:div {:class (stl/css :access-panel)
              :data-testid "organization-project-access-panel"}
        (if grants-loading?
          [:span (tr "labels.loading")]
          [:*
           [:ul {:class (stl/css :grant-list)
                 :data-testid "organization-project-grant-list"}
            (for [{:keys [profile-id fullname email role]} grant-list]
              (let [row-editable? (or owner?
                                      (contains? #{"project-editor" "project-viewer"}
                                                 role))]
                [:li {:class (stl/css :grant-item)
                      :key (dm/str profile-id)
                      :data-testid "organization-project-grant"
                      :data-role role
                      :data-email email}
                 [:span {:class (stl/css :grant-name)}
                  (or fullname email (dm/str profile-id))]
                 (if row-editable?
                   [:select {:class (stl/css :grant-role-select)
                             :value role
                             :disabled (or grant-pending? (not row-editable?))
                             :aria-label (tr "logos.organizations.projects.grant-role")
                             :data-testid "organization-project-grant-role"
                             :on-change #(on-role-change project email
                                                         (.. % -target -value))}
                    (for [role roles]
                      [:option {:key role :value role}
                       (role-label-for role)])]
                   [:span {:class (stl/css :grant-role-static)
                           :data-testid "organization-project-grant-role-static"}
                    (role-label-for role)])
                 (when row-editable?
                   [:button {:type "button"
                             :class (stl/css :grant-remove-button)
                             :disabled grant-pending?
                             :data-testid "organization-project-grant-remove"
                             :on-click #(on-revoke project email)}
                    (tr "logos.organizations.projects.grant-remove")])]))]

           [:form {:class (stl/css :grant-form)
                   :data-testid "organization-project-grant-form"
                   :on-submit (fn [event]
                                (dom/prevent-default event)
                                (on-grant project
                                          (get grant-email project-id "")
                                          (get grant-role project-id (first roles))))}
            (when (seq members)
              [:label {:class (stl/css :field)}
               [:span {:class (stl/css :field-label)}
                (tr "logos.organizations.projects.grant-member")]
               [:select {:class (stl/css :field-input)
                         :name "member"
                         :value (get grant-email project-id "")
                         :disabled grant-pending?
                         :data-testid "organization-project-grant-member-select"
                         :on-change #(on-grant-email-change
                                      project-id (.. % -target -value))}
                [:option {:value ""}
                 (tr "logos.organizations.projects.grant-member-placeholder")]
                (for [{:keys [profile-id email role status]} members]
                  (when (and (= "active" status)
                             (not (str/blank? email)))
                    [:option {:key (dm/str profile-id) :value email}
                     (str email " · " (role-label role))]))]])
            [:label {:class (stl/css :field)}
             [:span {:class (stl/css :field-label)}
              (tr "logos.organizations.projects.grant-email")]
             [:input {:class (stl/css :field-input)
                      :type "email"
                      :name "email"
                      :value (get grant-email project-id "")
                      :placeholder "name@example.com"
                      :disabled grant-pending?
                      :data-testid "organization-project-grant-email"
                      :on-change #(on-grant-email-change project-id
                                                         (.. % -target -value))}]]
            [:label {:class (stl/css :field)}
             [:span {:class (stl/css :field-label)}
              (tr "logos.organizations.projects.grant-role")]
             [:select {:class (stl/css :field-input)
                       :name "role"
                       :value (get grant-role project-id (first roles))
                       :disabled grant-pending?
                       :data-testid "organization-project-grant-role-select"
                       :on-change #(on-grant-role-change project-id
                                                         (.. % -target -value))}
              (for [role roles]
                [:option {:key role :value role}
                 (role-label-for role)])]]
            [:button {:type "submit"
                      :class (stl/css :submit-button)
                      :disabled (or grant-pending?
                                    (str/blank? (get grant-email project-id "")))
                      :data-testid "organization-project-grant-add"}
             (tr "logos.organizations.projects.grant-add")]]

           (when (some? grant-error)
             [:div {:class (stl/css :field-error)
                    :role "alert"
                    :data-testid "organization-project-grant-error"}
              grant-error])])])]))

(mf/defc organizations-section*
  {::mf/private false}
  [{:keys [team]}]
  (let [profile           (mf/deref refs/profile)
        current-profile-id (:id profile)
        items*            (mf/use-state nil)
        load-error*       (mf/use-state false)
        projects*         (mf/use-state nil)
        projects-error*   (mf/use-state false)
        grants*           (mf/use-state {})
        grants-loading*   (mf/use-state false)
        grant-error*      (mf/use-state {})
        grant-pending*    (mf/use-state #{})
        grant-email*      (mf/use-state {})
        grant-role*       (mf/use-state {})
        members*          (mf/use-state {})
        members-loading*  (mf/use-state #{})
        members-error*    (mf/use-state {})
        members-open*     (mf/use-state #{})
        member-error*     (mf/use-state {})
        member-pending*   (mf/use-state #{})
        member-email*     (mf/use-state {})
        member-role*      (mf/use-state {})
        form-open*        (mf/use-state false)
        name*             (mf/use-state "")
        description*      (mf/use-state "")
        field-error*      (mf/use-state nil)
        submitting*       (mf/use-state false)
        created*          (mf/use-state false)
        project-form*     (mf/use-state false)
        project-name*     (mf/use-state "")
        project-org*      (mf/use-state nil)
        project-error*    (mf/use-state nil)
        project-submitting* (mf/use-state false)

        projects-enabled? (and (contains? cf/flags :logos-organizations)
                               (contains? cf/flags :logos-organization-projects))

        team-id           (:id team)
        can-edit-team?    (boolean (:can-edit (:permissions team)))

        ;; Async bookkeeping: `epoch*` invalidates responses from a previous
        ;; load, and the atoms hold the live subscriptions so they can be
        ;; disposed on a new request, on unmount or after a navigation.
        epoch*       (mf/use-memo #(atom 0))
        load-sub*    (mf/use-memo #(atom nil))
        create-sub*  (mf/use-memo #(atom nil))
        projects-sub* (mf/use-memo #(atom nil))
        project-create-sub* (mf/use-memo #(atom nil))
        grants-sub*  (mf/use-memo #(atom nil))
        grant-sub*   (mf/use-memo #(atom nil))
        members-subs* (mf/use-memo #(atom {}))
        members-request-ids* (mf/use-memo #(atom {}))
        member-subs* (mf/use-memo #(atom {}))

        dispose!
        (mf/use-fn
         (fn [sub*]
           (when-let [sub @sub*]
             (rx/dispose! sub)
             (reset! sub* nil))))

        dispose-member-subscriptions
        (mf/use-fn
         (fn []
           (doseq [sub* (vals @members-subs*)]
             (dispose! sub*))
           (reset! members-subs* {})
           (reset! members-request-ids* {})))

        dispose-member-mutation-subscriptions
        (mf/use-fn
         (fn []
           (doseq [sub* (vals @member-subs*)]
             (dispose! sub*))
           (reset! member-subs* {})))

        focus-title!
        (mf/use-fn
         (fn []
           (js/setTimeout
            #(dom/focus! (dom/get-element "dashboard-organizations-title"))
            0)))

        load-projects!
        (mf/use-fn
         (fn []
           (when projects-enabled?
             (dispose! projects-sub*)
             (reset! projects-error* false)
             (reset! projects* nil)
             (reset! projects-sub*
                     (->> (rp/cmd! :get-logos-organization-projects {})
                          (rx/subs! (fn [items]
                                      (reset! projects* (vec items)))
                                    (fn [_]
                                      (reset! projects-error* true))))))))

        load-members!
        (mf/use-fn
         (fn [organization]
           (let [org-id (dm/str (:id organization))
                 request-id (inc (get @members-request-ids* org-id 0))
                 sub*   (or (get @members-subs* org-id) (atom nil))
                 current-request? #(= request-id
                                      (get @members-request-ids* org-id))]
             (when-let [sub (get @members-subs* org-id)]
               (dispose! sub))
             (swap! members-request-ids* assoc org-id request-id)
             (swap! members-subs* assoc org-id sub*)
             (swap! members* dissoc org-id)
             (swap! members-error* dissoc org-id)
             (swap! members-loading* conj org-id)
             (reset! sub*
                     (->> (rp/cmd! :get-logos-organization-members
                                   {:organization-id (:id organization)})
                          (rx/subs! (fn [items]
                                      (when (current-request?)
                                        (swap! members-loading* disj org-id)
                                        (swap! members* assoc org-id (vec items))))
                                    (fn [_]
                                      (when (current-request?)
                                        (swap! members-loading* disj org-id)
                                        (swap! members* dissoc org-id)
                                        (swap! members-error* assoc org-id true)))))))))

        run-member-mutation!
        (mf/use-fn
         (fn [organization command params on-success]
           (let [org-id (dm/str (:id organization))
                 sub*   (or (get @member-subs* org-id) (atom nil))]
             (when-let [sub (get @member-subs* org-id)]
               (dispose! sub))
             (swap! member-subs* assoc org-id sub*)
             (swap! member-pending* conj org-id)
             (reset! sub*
                     (->> (rp/cmd! command params)
                          (rx/subs! (fn [_]
                                      (swap! member-pending* disj org-id)
                                      (on-success))
                                    (fn [cause]
                                      (swap! member-pending* disj org-id)
                                      (swap! member-error* assoc
                                             org-id
                                             (member-error-message cause)))))))))

        load!
        (mf/use-fn
         (fn []
           (let [epoch (swap! epoch* inc)]
             (dispose! load-sub*)
             (reset! load-error* false)
             (reset! items* nil)
             (reset! load-sub*
                     (->> (rp/cmd! :get-logos-organizations {})
                          (rx/subs! (fn [items]
                                      (when (= epoch @epoch*)
                                        (reset! items* (vec items))
                                        (doseq [organization items]
                                          (load-members! organization))))
                                    (fn [_]
                                      (when (= epoch @epoch*)
                                        (reset! load-error* true)))))))))

        open-form!
        (mf/use-fn
         (fn []
           (reset! created* false)
           (reset! field-error* nil)
           (reset! form-open* true)))

        close-form!
        (mf/use-fn
         (fn []
           (reset! form-open* false)
           (reset! field-error* nil)
           (focus-title!)))

        on-submit
        (mf/use-fn
         (mf/deps @name* @description*)
         (fn [event]
           (dom/prevent-default event)
           (when-not @submitting*
             (let [name        (str/trim @name*)
                   description (str/trim @description*)
                   error       (validate name description)]
               (if (some? error)
                 (reset! field-error* error)
                 (do
                   (reset! submitting* true)
                   (reset! field-error* nil)
                   (dispose! create-sub*)
                   (reset! create-sub*
                           (->> (rp/cmd! :create-logos-organization
                                         (cond-> {:name name}
                                           (not (str/blank? description))
                                           (assoc :description description)))
                                (rx/subs! (fn [_]
                                            (reset! submitting* false)
                                            (reset! created* true)
                                            (reset! name* "")
                                            (reset! description* "")
                                            (reset! form-open* false)
                                            (focus-title!)
                                            (load!)
                                            (load-projects!))
                                          (fn [_]
                                            (reset! submitting* false)
                                            (reset! field-error*
                                                    (tr "logos.organizations.create-error"))))))))))))

        on-key-down
        (mf/use-fn
         (fn [event]
           (when (and (= "Escape" (.-key event)) (not @submitting*))
             (close-form!))))

        creatable-orgs
        (mf/with-memo [@items*]
          (->> @items*
               (filter #(contains? owner-roles (:membership-role %)))
               (vec)))

        can-create-project?
        (and projects-enabled?
             can-edit-team?
             (some? team-id)
             (seq creatable-orgs))

        default-project-org
        (first creatable-orgs)

        open-project-form!
        (mf/use-fn
         (mf/deps default-project-org)
         (fn []
           (reset! project-error* nil)
           (reset! project-name* "")
           (reset! project-org* (:id default-project-org))
           (reset! project-form* true)))

        close-project-form!
        (mf/use-fn
         (fn []
           (reset! project-form* false)
           (reset! project-error* nil)))

        on-project-submit
        (mf/use-fn
         (mf/deps @project-name* @project-org* team-id)
         (fn [event]
           (dom/prevent-default event)
           (when-not @project-submitting*
             (let [name   (str/trim @project-name*)
                   org-id @project-org*
                   error  (validate-project name)]
               (cond
                 (some? error)
                 (reset! project-error* error)

                 (nil? org-id)
                 (reset! project-error* (tr "logos.organizations.projects.choose-organization"))

                 :else
                 (do
                   (reset! project-submitting* true)
                   (reset! project-error* nil)
                   (dispose! project-create-sub*)
                   (reset! project-create-sub*
                           (->> (rp/cmd! :create-logos-organization-project
                                         {:organization-id org-id
                                          :team-id team-id
                                          :name name})
                                (rx/subs! (fn [project]
                                            (reset! project-submitting* false)
                                            (reset! project-form* false)
                                            (load-projects!)
                                            ;; The files view reads the Project
                                            ;; from the dashboard state, so the
                                            ;; new row must be fetched before
                                            ;; navigating to it.
                                            (st/emit! (dpj/fetch-project (:id project))
                                                      (dcm/go-to-dashboard-files
                                                       :project-id (:id project)
                                                       :team-id team-id)))
                                          (fn [cause]
                                            (reset! project-submitting* false)
                                            (reset! project-error*
                                                    (project-error-message cause))))))))))))

        on-project-key-down
        (mf/use-fn
         (fn [event]
           (when (and (= "Escape" (.-key event)) (not @project-submitting*))
             (close-project-form!))))

        open-project!
        (mf/use-fn
         (mf/deps team-id)
         (fn [project]
           ;; A direct grantee may not be a Team member, so the Team-scoped
           ;; project list is unavailable. Fetch the single Project the grant
           ;; authorizes, then navigate.
           (st/emit! (dpj/fetch-project (:id project))
                     (dcm/go-to-dashboard-files
                      :project-id (:id project)
                      :team-id (:team-id project)))))

        load-grants!
        (mf/use-fn
         (fn [project]
           (let [project-id (dm/str (:id project))]
             (reset! grants-loading* true)
             (dispose! grants-sub*)
             (reset! grants-sub*
                     (->> (rp/cmd! :get-logos-organization-project-grants
                                   {:project-id (:id project)})
                          (rx/subs! (fn [items]
                                      (reset! grants-loading* false)
                                      (swap! grants* assoc project-id (vec items)))
                                    (fn [_]
                                      (reset! grants-loading* false)
                                      (swap! grants* assoc project-id []))))))))

        toggle-grants!
        (mf/use-fn
         (mf/deps @grants*)
         (fn [project]
           (let [project-id (dm/str (:id project))]
             (if (contains? @grants* project-id)
               (do
                 (swap! grants* dissoc project-id)
                 (swap! grant-error* dissoc project-id))
               (do
                 (swap! grants* assoc project-id [])
                 (swap! grant-error* dissoc project-id)
                 (load-grants! project))))))

        set-grant-error!
        (mf/use-fn
         (fn [project-id message]
           (swap! grant-error* assoc project-id message)))

        clear-grant-error!
        (mf/use-fn
         (fn [project-id]
           (swap! grant-error* dissoc project-id)))

        on-grant
        (mf/use-fn
         (fn [project email role]
           (let [project-id (dm/str (:id project))
                 email      (str/trim email)]
             (if (str/blank? email)
               (set-grant-error! project-id
                                 (tr "logos.organizations.projects.grant-email-required"))
               (do
                 (clear-grant-error! project-id)
                 (swap! grant-pending* conj project-id)
                 (dispose! grant-sub*)
                 (reset! grant-sub*
                         (->> (rp/cmd! :update-logos-organization-project-grant
                                       {:project-id (:id project)
                                        :email email
                                        :role role})
                              (rx/subs! (fn [_]
                                          (swap! grant-pending* disj project-id)
                                          (swap! grant-email* dissoc project-id)
                                          (load-grants! project))
                                        (fn [cause]
                                          (swap! grant-pending* disj project-id)
                                          (set-grant-error!
                                           project-id
                                           (grant-error-message cause)))))))))))

        on-role-change
        (mf/use-fn
         (fn [project email role]
           (let [project-id (dm/str (:id project))]
             (clear-grant-error! project-id)
             (swap! grant-pending* conj project-id)
             (dispose! grant-sub*)
             (reset! grant-sub*
                     (->> (rp/cmd! :update-logos-organization-project-grant
                                   {:project-id (:id project)
                                    :email email
                                    :role role})
                          (rx/subs! (fn [_]
                                      (swap! grant-pending* disj project-id)
                                      (load-grants! project))
                                    (fn [cause]
                                      (swap! grant-pending* disj project-id)
                                      (set-grant-error!
                                       project-id
                                       (grant-error-message cause)))))))))

        on-revoke
        (mf/use-fn
         (fn [project email]
           (let [project-id (dm/str (:id project))]
             (clear-grant-error! project-id)
             (swap! grant-pending* conj project-id)
             (dispose! grant-sub*)
             (reset! grant-sub*
                     (->> (rp/cmd! :delete-logos-organization-project-grant
                                   {:project-id (:id project)
                                    :email email})
                          (rx/subs! (fn [_]
                                      (swap! grant-pending* disj project-id)
                                      (load-grants! project))
                                    (fn [cause]
                                      (swap! grant-pending* disj project-id)
                                      (set-grant-error!
                                       project-id
                                       (grant-error-message cause)))))))))

        on-grant-email-change
        (mf/use-fn
         (fn [project-id value]
           (swap! grant-email* assoc project-id value)))

        on-grant-role-change
        (mf/use-fn
         (fn [project-id value]
           (swap! grant-role* assoc project-id value)))

        set-member-error!
        (mf/use-fn
         (fn [org-id message]
           (swap! member-error* assoc org-id message)))

        clear-member-error!
        (mf/use-fn
         (fn [org-id]
           (swap! member-error* dissoc org-id)))

        toggle-members!
        (mf/use-fn
         (mf/deps @members-open*)
         (fn [organization]
           (let [org-id (dm/str (:id organization))]
             (if (contains? @members-open* org-id)
               (do
                 (swap! members-open* disj org-id)
                 (clear-member-error! org-id))
               (do
                 (swap! members-open* conj org-id)
                 (clear-member-error! org-id)
                 (load-members! organization))))))

        on-add-member
        (mf/use-fn
         (fn [organization email role]
           (let [org-id (dm/str (:id organization))
                 email  (str/trim email)]
             (if (str/blank? email)
               (set-member-error! org-id
                                  (tr "logos.organizations.members.email-required"))
               (do
                 (clear-member-error! org-id)
                 (run-member-mutation!
                  organization
                  :create-logos-organization-member
                  {:organization-id (:id organization)
                   :email email
                   :role role}
                  #(do
                     (swap! member-email* dissoc org-id)
                     (load-members! organization))))))))

        on-member-role-change
        (mf/use-fn
         (fn [organization profile-id role]
           (let [org-id (dm/str (:id organization))]
             (clear-member-error! org-id)
             (run-member-mutation!
              organization
              :update-logos-organization-member-role
              {:organization-id (:id organization)
               :profile-id profile-id
               :role role}
              #(load-members! organization)))))

        on-member-remove
        (mf/use-fn
         (fn [organization profile-id]
           (let [org-id (dm/str (:id organization))]
             (clear-member-error! org-id)
             (run-member-mutation!
              organization
              :delete-logos-organization-member
              {:organization-id (:id organization)
               :profile-id profile-id}
              #(do
                 (swap! members* dissoc org-id)
                 (load-members! organization))))))

        on-member-email-change
        (mf/use-fn
         (fn [org-id value]
           (swap! member-email* assoc org-id value)))

        on-member-role-select-change
        (mf/use-fn
         (fn [org-id value]
           (swap! member-role* assoc org-id value)))]

    (mf/with-effect []
      (load!)
      (load-projects!)
      (fn []
        (swap! epoch* inc)
        (dispose! load-sub*)
        (dispose! create-sub*)
        (dispose! projects-sub*)
        (dispose! project-create-sub*)
        (dispose! grants-sub*)
        (dispose! grant-sub*)
        (dispose-member-subscriptions)
        (dispose-member-mutation-subscriptions)))

    [:section {:class (stl/css :organizations-section)
               :data-testid "organizations-section"
               :id "dashboard-organizations-title"
               :tab-index -1}
     [:header {:class (stl/css :section-header)}
      [:h1 {:class (stl/css :section-title)}
       (tr "dashboard.section.organizations")]
      [:div {:class (stl/css :header-actions)}
       (when (and (or (some? @items*) @load-error*) (not @form-open*))
         [:button {:type "button"
                   :class (stl/css :create-button)
                   :data-testid "create-organization-button"
                   :on-click open-form!}
          (tr "logos.organizations.create-open")])
       (when (and (not @project-form*) can-create-project?)
         [:button {:type "button"
                   :class (stl/css :create-button)
                   :data-testid "create-organization-project-button"
                   :on-click open-project-form!}
          (tr "logos.organizations.projects.create-open")])]]

     (when @created*
       [:div {:class (stl/css :success-message)
              :role "status"
              :data-testid "organization-created-feedback"}
        (tr "logos.organizations.created")])

     (when @form-open*
       [:form {:class (stl/css :create-form)
               :data-testid "create-organization-form"
               :on-submit on-submit
               :on-key-down on-key-down}
        [:label {:class (stl/css :field)}
         [:span {:class (stl/css :field-label)}
          (tr "logos.organizations.name")]
         [:input {:class (stl/css :field-input)
                  :type "text"
                  :name "name"
                  :value @name*
                  :max-length max-name-length
                  :disabled @submitting*
                  :auto-focus true
                  :aria-invalid (if (some? @field-error*) "true" "false")
                  :aria-describedby (when (some? @field-error*) "organization-form-error")
                  :data-testid "organization-name-input"
                  :on-change #(do (reset! name* (.. % -target -value))
                                  (reset! field-error* nil))}]]
        [:label {:class (stl/css :field)}
         [:span {:class (stl/css :field-label)}
          (tr "logos.organizations.description")]
         [:textarea {:class (stl/css :field-input :field-textarea)
                     :name "description"
                     :value @description*
                     :max-length max-description-length
                     :rows 3
                     :disabled @submitting*
                     :data-testid "organization-description-input"
                     :on-change #(do (reset! description* (.. % -target -value))
                                     (reset! field-error* nil))}]]
        (when (some? @field-error*)
          [:div {:class (stl/css :field-error)
                 :id "organization-form-error"
                 :role "alert"
                 :data-testid "organization-form-error"}
           @field-error*])
        [:div {:class (stl/css :form-actions)}
         [:button {:type "submit"
                   :class (stl/css :submit-button)
                   :disabled (or @submitting* (str/blank? @name*))
                   :data-testid "organization-submit-button"}
          (tr "labels.create")]
         [:button {:type "button"
                   :class (stl/css :cancel-button)
                   :disabled @submitting*
                   :data-testid "organization-cancel-button"
                   :on-click close-form!}
          (tr "labels.cancel")]]])

     (cond
       @load-error*
       [:div {:class (stl/css :state)
              :data-testid "organizations-error"}
        (tr "logos.organizations.load-error")
        [:button {:type "button"
                  :class (stl/css :retry-button)
                  :on-click load!}
         (tr "labels.retry")]]

       (nil? @items*)
       [:div {:class (stl/css :state)
              :data-testid "organizations-loading"}
        (tr "labels.loading")]

       (empty? @items*)
       [:div {:class (stl/css :state)
              :data-testid "organizations-empty"}
        (tr "dashboard.no-organizations-yet")]

       :else
       [:ul {:class (stl/css :organization-list)
             :data-testid "organizations-list"}
        (for [organization @items*]
          (let [org-id (dm/str (:id organization))]
            [:> organization-item*
             {:key org-id
              :organization organization
              :current-profile-id current-profile-id
              :members (get @members* org-id)
              :members-loading? (contains? @members-loading* org-id)
              :members-error? (contains? @members-error* org-id)
              :members-open? (contains? @members-open* org-id)
              :member-error (get @member-error* org-id)
              :member-pending? (contains? @member-pending* org-id)
              :member-email @member-email*
              :member-role @member-role*
              :on-toggle-members toggle-members!
              :on-add-member on-add-member
              :on-member-role-change on-member-role-change
              :on-member-remove on-member-remove
              :on-member-email-change on-member-email-change
              :on-member-role-select-change on-member-role-select-change}]))])

     (when projects-enabled?
       [:section {:class (stl/css :organization-projects-section)
                  :data-testid "organization-projects-section"}
        [:header {:class (stl/css :section-header)}
         [:h2 {:class (stl/css :subsection-title)}
          (tr "logos.organizations.projects.title")]]

        (when @project-form*
          [:form {:class (stl/css :create-form)
                  :data-testid "create-organization-project-form"
                  :on-submit on-project-submit
                  :on-key-down on-project-key-down}
           [:label {:class (stl/css :field)}
            [:span {:class (stl/css :field-label)}
             (tr "logos.organizations.projects.organization")]
            [:select {:class (stl/css :field-input)
                      :name "organization-id"
                      :value (or (some-> @project-org* dm/str) "")
                      :disabled @project-submitting*
                      :data-testid "organization-project-organization-select"
                      :on-change #(reset! project-org* (.. % -target -value))}
             (for [org creatable-orgs]
               [:option {:key (dm/str (:id org))
                         :value (dm/str (:id org))}
                (:name org)])]]
           [:label {:class (stl/css :field)}
            [:span {:class (stl/css :field-label)}
             (tr "logos.organizations.projects.name")]
            [:input {:class (stl/css :field-input)
                     :type "text"
                     :name "name"
                     :value @project-name*
                     :max-length max-project-name-length
                     :disabled @project-submitting*
                     :auto-focus true
                     :aria-invalid (if (some? @project-error*) "true" "false")
                     :data-testid "organization-project-name-input"
                     :on-change #(do (reset! project-name* (.. % -target -value))
                                     (reset! project-error* nil))}]]
           (when (some? @project-error*)
             [:div {:class (stl/css :field-error)
                    :role "alert"
                    :data-testid "organization-project-form-error"}
              @project-error*])
           [:div {:class (stl/css :form-actions)}
            [:button {:type "submit"
                      :class (stl/css :submit-button)
                      :disabled (or @project-submitting* (str/blank? @project-name*))
                      :data-testid "organization-project-submit-button"}
             (tr "labels.create")]
            [:button {:type "button"
                      :class (stl/css :cancel-button)
                      :disabled @project-submitting*
                      :data-testid "organization-project-cancel-button"
                      :on-click close-project-form!}
             (tr "labels.cancel")]]])

        (cond
          @projects-error*
          [:div {:class (stl/css :state)
                 :data-testid "organization-projects-error"}
           (tr "logos.organizations.projects.load-error")]

          (nil? @projects*)
          [:div {:class (stl/css :state)
                 :data-testid "organization-projects-loading"}
           (tr "labels.loading")]

          (empty? @projects*)
          [:div {:class (stl/css :state)
                 :data-testid "organization-projects-empty"}
           (tr "logos.organizations.projects.empty")]

          :else
          [:ul {:class (stl/css :organization-project-list)
                :data-testid "organization-projects-list"}
           (for [project @projects*]
             [:> organization-project-item*
              {:key (dm/str (:id project))
               :project project
               :members (get @members* (dm/str (:organization-id project)))
               :grants @grants*
               :grants-loading? @grants-loading*
               :grant-error (get @grant-error* (dm/str (:id project)))
               :grant-pending? (contains? @grant-pending* (dm/str (:id project)))
               :grant-email @grant-email*
               :grant-role @grant-role*
               :on-open open-project!
               :on-toggle-grants toggle-grants!
               :on-grant on-grant
               :on-role-change on-role-change
               :on-revoke on-revoke
               :on-grant-email-change on-grant-email-change
               :on-grant-role-change on-grant-role-change}])])])]))
