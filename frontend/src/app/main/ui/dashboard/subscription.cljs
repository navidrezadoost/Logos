;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.main.ui.dashboard.subscription
  (:require-macros [app.main.style :as stl])
  (:require
   [app.common.time :as ct]
   [app.config :as cf]
   [app.main.data.event :as ev]
   [app.main.data.modal :as modal]
   [app.main.data.nitrate :as dnt]
   [app.main.refs :as refs]
   [app.main.router :as rt]
   [app.main.store :as st]
   [app.main.ui.components.dropdown-menu :refer [dropdown-menu-item*]]
   [app.main.ui.ds.buttons.button :refer [button*]]
   [app.main.ui.ds.foundations.assets.icon :refer [icon*] :as i]
   [app.util.i18n :refer [tr]]
   [app.util.keyboard :as kbd]
   [beicon.v2.core :as rx]
   [rumext.v2 :as mf]))

(defn get-subscription-type
  [{:keys [type status] :as subscription}]
  (if (and subscription (:type subscription) (not (contains? #{"unpaid" "canceled"} status)))
    type
    "professional"))

(mf/defc nitrate-subscription-warning*
  [{:keys [profile]}]
  (let [nitrate?              (dnt/is-valid-license? profile)
        nitrate-license       (:subscription profile)
        manual-license?       (:manual nitrate-license)
        subscription-warning* (mf/use-state nil)
        subscription-warning  (deref subscription-warning*)
        route                 (mf/deref refs/route)
        route-name            (get-in route [:data :name])

        days-until-expiry
        (or (:days-until-expiry subscription-warning)
            (:daysUntilExpiry subscription-warning)
            (:days-from-expiry subscription-warning)
            (:daysFromExpiry subscription-warning))

        expiration-date
        (or (:expiration-date subscription-warning)
            (:expirationDate subscription-warning))
        expiration-date-text
        (when expiration-date
          (ct/format-inst expiration-date "MMMM d"))

        show-subscription-warning?
        (and nitrate?
             manual-license?
             (not= route-name :settings-subscription)
             (some? days-until-expiry)
             (some? expiration-date-text))

        handle-open-renew-modal
        (mf/use-fn #(st/emit! (modal/show :nitrate-code-activation {:renew? true})))]

    (mf/with-effect [manual-license?]
      (if manual-license?
        (->> (dnt/fetch-subscription-warning)
             (rx/subs! #(reset! subscription-warning* %)))
        (reset! subscription-warning* nil)))

    (when show-subscription-warning?
      [:div {:class (stl/css :nitrate-banner :highlighted)}
       [:div {:class (stl/css :nitrate-content)}
        [:span {:class (stl/css :nitrate-title)}
         (tr "subscription.dashboard.banner.renew-subscription")]]
       [:div {:class (stl/css :nitrate-content)}
        [:span {:class (stl/css :nitrate-info)}
         (if (neg? days-until-expiry)
           (tr "subscription.dashboard.banner.subscription-expired"
               expiration-date-text)
           (tr "subscription.dashboard.banner.subscription-expire-days"
               days-until-expiry
               expiration-date-text))]
        [:> button* {:variant "primary"
                     :type "button"
                     :class (stl/css :nitrate-bottom-button)
                     :on-click handle-open-renew-modal}
         (tr "subscription.dashboard.banner.renew")]]])))

(mf/defc nitrate-current-plan*
  [{:keys [profile]}]
  (let [nitrate?              (dnt/is-valid-license? profile)
        nitrate-license       (:subscription profile)
        subscription          (-> profile :props :subscription)
        subscription-type     (if nitrate? (:type nitrate-license) (get-subscription-type subscription))
        subscription-is-trial (= "trialing" (:status (if nitrate? nitrate-license subscription)))
        go-to-subscription    (mf/use-fn #(st/emit! (rt/nav :settings-subscription)))]
    [:div {:class (stl/css :nitrate-current-plan)}
     [:div {:class (stl/css :nitrate-current-plan-label)}
      (tr "subscription.current-plan.title")]
     [:button {:class (stl/css :nitrate-current-plan-text)
               :type "button"
               :on-click go-to-subscription}
      (case subscription-type
        "professional" (tr "subscription.current-plan.professional")
        "unlimited" (if subscription-is-trial
                      (tr "subscription.current-plan.unlimited-trial")
                      (tr "subscription.current-plan.unlimited"))
        "nitrate" (if subscription-is-trial
                    (tr "subscription.current-plan.nitrate-trial")
                    (tr "subscription.current-plan.nitrate"))
        "enterprise" (tr "subscription.current-plan.enterprise"))]]))

(mf/defc team*
  [{:keys [is-owner team]}]
  (let [subscription          (:subscription team)
        subscription-type     (get-subscription-type subscription)
        subscription-is-trial (= "trialing" (:status subscription))

        go-to-manage-subscription
        (mf/use-fn
         (fn []
           (st/emit! (ev/event {::ev/name "open-subscription-management"
                                ::ev/origin "dashboard"
                                :deployment (if cf/saas? "saas" "selfhost")
                                :section "team-settings"}))
           (let [href (-> (rt/get-current-href)
                          (rt/encode-url))
                 href (str "payments/subscriptions/show?returnUrl=" href)]
             (st/emit! (rt/nav-raw :href href)))))]

    [:div {:class (stl/css :team)}
     [:div {:class (stl/css :team-label)}
      (tr "subscription.dashboard.team-plan")]
     [:span {:class (stl/css :team-text)}
      (case subscription-type
        "professional" (tr "subscription.settings.professional")
        "unlimited" (if subscription-is-trial
                      (tr "subscription.settings.unlimited-trial")
                      (tr "subscription.settings.unlimited"))

        "enterprise" (tr "subscription.settings.enterprise"))]
     (when (and is-owner (not= subscription-type "professional"))
       [:button {:class (stl/css :manage-subscription-link)
                 :on-click go-to-manage-subscription
                 :data-testid "manage-subscription-link"}
        (tr "subscription.settings.manage-your-subscription")])]))

(mf/defc menu-team-icon*
  [{:keys [subscription-type]}]
  [:span {:class (stl/css :subscription-icon-wrapper)}
   [:> icon* {:icon-id (case subscription-type
                         "unlimited" i/character-u
                         "enterprise" i/character-e)
              :class (stl/css :subscription-icon)
              :size "s"
              :title (if (= subscription-type "unlimited")
                       (tr "subscription.dashboard.power-up.unlimited-plan")
                       (tr "subscription.dashboard.power-up.enterprise-plan"))
              :data-testid "subscription-icon"}]])

(mf/defc main-menu-power-up*
  [{:keys [close-sub-menu]}]
  (let [go-to-subscription    (mf/use-fn #(st/emit! (rt/nav :settings-subscription)))]
    [:> dropdown-menu-item* {:class (stl/css-case :menu-item true)
                             :on-click    go-to-subscription
                             :on-key-down (fn [event]
                                            (when (kbd/enter? event)
                                              (go-to-subscription)))
                             :on-pointer-enter close-sub-menu
                             :id          "file-menu-power-up"}
     [:span {:class (stl/css :item-name)} (tr "subscription.workspace.header.menu.option.power-up")]]))
