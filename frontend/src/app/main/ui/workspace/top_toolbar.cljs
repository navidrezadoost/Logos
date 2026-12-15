;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.main.ui.workspace.top-toolbar
  (:require-macros [app.main.style :as stl])
  (:require
   [app.common.data :as d]
   [app.common.geom.point :as gpt]
   [app.config :as cf]
   [app.main.data.event :as ev]
   [app.main.data.modal :as modal]
   [app.main.data.workspace :as dw]
   [app.main.data.workspace.common :as dwc]
   [app.main.data.workspace.drawing.common :as dwdc]
   [app.main.data.workspace.mcp :as mcp]
   [app.main.data.workspace.media :as dwm]
   [app.main.data.workspace.path.state :as pst]
   [app.main.data.workspace.shortcuts :as sc]
   [app.main.features :as features]
   [app.main.refs :as refs]
   [app.main.store :as st]
   [app.main.ui.components.dropdown-menu :refer [dropdown-menu* dropdown-menu-item*]]
   [app.main.ui.components.file-uploader :as file-uploader]
   [app.main.ui.context :as ctx]
   [app.main.ui.ds.buttons.button :refer [button*]]
   [app.main.ui.ds.buttons.icon-button :refer [icon-button*]]
   [app.main.ui.ds.foundations.assets.icon :as i]
   [app.util.dom :as dom]
   [app.util.i18n :refer [tr]]
   [app.util.keyboard :as kbd]
   [beicon.v2.core :as rx]
   [okulary.core :as l]
   [rumext.v2 :as mf]))

(def ^:private toolbar-hidden-ref
  (l/derived (fn [state]
               (let [visibility      (get-in state [:workspace-local :hide-toolbar])
                     selected        (get-in state [:workspace-local :selected])

                     is-single       (= (count selected) 1)
                     ;; The path edition bar replaces this toolbar.
                     is-path-editing (and is-single (pst/editing? state))
                     is-path-drawing (pst/drawing? state)]

                 (if (or is-path-editing is-path-drawing) true visibility)))
             st/state))

(def ^:private toolbar-unavailable-ref
  (l/derived (fn [state]
               (let [selected        (get-in state [:workspace-local :selected])
                     is-single       (= (count selected) 1)
                     is-path-editing (and is-single (pst/editing? state))]
                 (or is-path-editing (pst/drawing? state))))
             st/state))

(def grouped-tools
  {:shapes {:default-tool :rect
            :order [:rect :line :arrow :circle :polygon :star]
            :tools {:rect {:icon i/rectangle}
                    :circle {:icon i/ellipse}
                    :line {:icon i/easing-linear}
                    :arrow {:icon i/stroke-arrow}
                    :polygon {:icon i/polygon}
                    :star {:icon i/star}}}
   :free-draw {:default-tool :path
               :order [:path :curve]
               :tools {:path {:icon i/path}
                       :curve {:icon i/curve}}}})

(defn- tool-label
  [tool]
  (case tool
    :move    (tr "workspace.toolbar.move"    (sc/get-tooltip :move))
    :frame   (tr "workspace.toolbar.frame"   (sc/get-tooltip :draw-frame))
    :rect    (tr "workspace.toolbar.rect"    (sc/get-tooltip :draw-rect))
    :circle  (tr "workspace.toolbar.ellipse" (sc/get-tooltip :draw-ellipse))
    :line    (tr "workspace.toolbar.line"    (sc/get-tooltip :draw-line))
    :arrow   (tr "workspace.toolbar.arrow"   (sc/get-tooltip :draw-arrow))
    :polygon (tr "workspace.toolbar.polygon")
    :star    (tr "workspace.toolbar.star")
    :text    (tr "workspace.toolbar.text"    (sc/get-tooltip :draw-text))
    :path    (tr "workspace.toolbar.path"    (sc/get-tooltip :draw-path))
    :image   (tr "workspace.toolbar.image"   (sc/get-tooltip :insert-image))
    :curve   (tr "workspace.toolbar.curve"   (sc/get-tooltip :draw-curve))
    :plugins (tr "workspace.toolbar.plugins" (sc/get-tooltip :plugins))
    :debug   "Debugging tool"
    (name tool)))

(defn- tool-shortcut
  [tool]
  (case tool
    :rect    (sc/get-tooltip :draw-rect)
    :circle  (sc/get-tooltip :draw-ellipse)
    :line    (sc/get-tooltip :draw-line)
    :arrow   (sc/get-tooltip :draw-arrow)
    nil))

(defn- active-group-tool
  [group drawtool]
  (if (contains? (:tools group) drawtool)
    drawtool
    (:default-tool group)))

(defn- is-selected-group
  [group drawtool]
  (contains? (:tools group) drawtool))

(defn- group-menu-label
  [group drawtool]
  (let [tool-id (active-group-tool group drawtool)]
    (str (tr "labels.options") ": " (tool-label tool-id))))

(mf/defc group-tool*
  {::mf/private true
   ::mf/wrap [mf/memo]}
  [{:keys [group drawtool on-select-tool menu-id]}]
  (let [flyout-ref      (mf/use-ref nil)
        menu-toggle-ref (mf/use-ref nil)

        default-tool*   (mf/use-state (active-group-tool group drawtool))
        default-tool    (deref default-tool*)

        open*           (mf/use-state false)
        open            (deref open*)
        focus-index*   (mf/use-state nil)
        focus-index    (deref focus-index*)

        default-icon    (:icon (get-in group [:tools default-tool]))
        subtools        (:tools group)
        menu-label      (group-menu-label group drawtool)
        menu-trigger-label (if (contains? subtools :polygon)
                             (tr "workspace.toolbar.choose-shape")
                             (tr "workspace.toolbar.choose-free-draw"))
        selected        (boolean (is-selected-group group drawtool))

        on-flyout-transition-end
        (mf/use-fn
         (mf/deps open focus-index)
         (fn [event]
           (when (and open
                      (identical? (dom/get-target event) (mf/ref-val flyout-ref)))
             (let [items (vec (dom/query-all (mf/ref-val flyout-ref) "[role=menuitemradio]"))]
               (dom/focus! (get items focus-index))))))

        on-select-tool
        (mf/use-fn
         (fn [event]
           (reset! open* false)
           (reset! focus-index* nil)
           (when-let [button (mf/ref-val menu-toggle-ref)]
             (dom/focus! button))
           (on-select-tool event)))

        on-toggle-menu
        (mf/use-fn
         (mf/deps open)
         (fn [event]
           (dom/prevent-default event)
           (if open
             (do
               (reset! open* false)
               (reset! focus-index* nil))
             (do
               (reset! open* true)
               (reset! focus-index* 0)))))

        on-main-key-down
        (mf/use-fn
         (mf/deps group)
         (fn [event]
           (cond
             (kbd/down-arrow? event)
             (do
               (dom/prevent-default event)
               (reset! open* true)
               (reset! focus-index* 0))

             (kbd/up-arrow? event)
             (do
               (dom/prevent-default event)
               (reset! open* true)
               (reset! focus-index* (dec (count (:order group)))))

             (kbd/esc? event)
             (do
               (reset! open* false)
               (reset! focus-index* nil)))))

        on-flyout-key-down
        (mf/use-fn
         (fn [event]
           (when-let [flyout (mf/ref-val flyout-ref)]
             (let [items  (vec (dom/query-all flyout "[role=menuitemradio]"))
                   active (dom/get-active)
                   idx    (d/index-of-pred items #(identical? % active))
                   last-idx (dec (count items))]
               (cond
                 (kbd/down-arrow? event)
                 (do
                   (dom/prevent-default event)
                   (let [next-idx (if (or (nil? idx) (= idx last-idx))
                                    0
                                    (inc idx))]
                     (reset! focus-index* next-idx)
                     (dom/focus! (get items next-idx))))

                 (kbd/up-arrow? event)
                 (do
                   (dom/prevent-default event)
                   (let [next-idx (if (or (nil? idx) (zero? idx))
                                    last-idx
                                    (dec idx))]
                     (reset! focus-index* next-idx)
                     (dom/focus! (get items next-idx))))

                 (kbd/esc? event)
                 (do
                   (reset! open* false)
                   (reset! focus-index* nil)
                   (when-let [button (mf/ref-val menu-toggle-ref)]
                     (dom/focus! button)))

                 (or (kbd/enter? event) (kbd/space? event))
                 (do
                   (dom/prevent-default event)
                   (dom/click active)))))))]

    (mf/with-effect [drawtool group]
      (reset! default-tool* (active-group-tool group drawtool)))

    (mf/with-effect []
      (let [subs (->> st/stream
                      (rx/filter #(= % :interrupt))
                      (rx/subs! #(reset! open* false)))]
        #(rx/dispose! subs)))

    [:li {:class (stl/css :toolbar-group)}
     [:div {:role "group"
            :class (stl/css :toolbar-group-trigger)
            :aria-label menu-label}
      [:> icon-button* {:variant "ghost"
                        :aria-label (tool-label default-tool)
                        :aria-pressed selected
                        :has-tooltip false
                        :icon default-icon
                        :on-click (fn [event]
                                    (on-select-tool event))
                        :on-key-down on-main-key-down
                        :data-tool (name default-tool)}]
      [:> icon-button* {:ref menu-toggle-ref
                        :variant "ghost"
                        :class (stl/css :toolbar-group-menu-toggle)
                        :icon i/arrow-down
                        :aria-label menu-trigger-label
                        :aria-haspopup "menu"
                        :aria-expanded open
                        :aria-controls menu-id
                        :has-tooltip false
                        :on-click on-toggle-menu}]]

     [:ul {:id menu-id
           :ref flyout-ref
           :role "menu"
           :class (stl/css-case :toolbar-group-flyout true
                                :open open)
           :aria-label menu-label
           :on-transition-end on-flyout-transition-end
           :on-key-down on-flyout-key-down}

      (for [id (:order group)
            :let [{:keys [icon]} (get subtools id)
                  shortcut (tool-shortcut id)]]
        [:li {:key (name id)
              :role "none"}
         [:> button* {:variant "ghost"
                      :class (stl/css :toolbar-group-menu-item)
                      :role "menuitemradio"
                      :aria-label (tool-label id)
                      :aria-checked (= drawtool id)
                      :icon icon
                      :on-click on-select-tool
                      :data-tool (name id)}
          [:span {:class (stl/css :toolbar-group-menu-label)}
           (tool-label id)]
          (when shortcut
            [:span {:class (stl/css :toolbar-group-menu-shortcut)
                    :aria-hidden true}
             shortcut])]])]]))

(mf/defc image-upload-tool*
  {::mf/private true
   ::mf/wrap [mf/memo]}
  []
  (let [ref      (mf/use-ref nil)
        file-id  (mf/use-ctx ctx/current-file-id)

        on-display-uploader
        (mf/use-fn
         (fn []
           (st/emit! :interrupt (dw/clear-edition-mode))
           (dom/click (mf/ref-val ref))))

        on-selected
        (mf/use-fn
         (mf/deps file-id)
         (fn [blobs]
           ;; We don't want to add a ref because that redraws the component
           ;; for everychange. Better direct access on the callback.
           (let [vbox   (deref refs/vbox)
                 x      (+ (:x vbox) (/ (:width vbox) 2))
                 y      (+ (:y vbox) (/ (:height vbox) 2))
                 params {:file-id file-id
                         :blobs (seq blobs)
                         :position (gpt/point x y)}]
             (st/emit! (dwm/upload-media-workspace params)))))]

    [:*
     [:> icon-button* {:variant "ghost"
                       :tooltip-placement "bottom"
                       :aria-label (tool-label :image)
                       :icon i/img
                       :on-click on-display-uploader}]
     [:& file-uploader/file-uploader {:input-id "image-upload"
                                      :accept dwm/accept-image-types
                                      :multi true
                                      :ref ref
                                      :on-selected on-selected}]]))

(mf/defc mcp-tool*
  {::mf/private true
   ::mf/wrap [mf/memo]}
  [{:keys [is-mcp-connected]}]
  (let [menu-open*   (mf/use-state false)
        menu-open?   (deref menu-open*)

        on-toggle-menu
        (mf/use-fn
         (fn [event]
           (dom/stop-propagation event)
           (swap! menu-open* not)))

        on-close-menu
        (mf/use-fn
         #(reset! menu-open* false))

        on-connect
        (mf/use-fn
         #(st/emit! (mcp/connect-mcp)
                    (ev/event {::ev/name "connect-mcp-plugin"
                               ::ev/origin "workspace:toolbar"})))]

    [:*
     [:> button* {:variant "ghost"
                  :on-click on-toggle-menu
                  :aria-pressed menu-open?
                  :data-tool "mcp"
                  :data-testid "mcp-btn"}
      [:div {:class (stl/css-case :toolbar-mcp-button true
                                  :selected menu-open?)}
       [:span {:class (stl/css-case :toolbar-mcp-button-dot true
                                    :connected is-mcp-connected)}]
       [:span {:class (stl/css-case :toolbar-mcp-button-label true
                                    :connected is-mcp-connected)}
        (tr "workspace.toolbar.mcp")]]]

     [:div {:class (stl/css :toolbar-mcp-menu)}
      [:> dropdown-menu* {:show menu-open?
                          :on-close on-close-menu
                          :class (stl/css :toolbar-mcp-dropdown)}
       (if is-mcp-connected
         [:li {:class (stl/css :toolbar-mcp-dropdown-info)
               :role "presentation"}
          (tr "workspace.toolbar.mcp-connected")]
         [:> dropdown-menu-item* {:class (stl/css :toolbar-mcp-dropdown-item)
                                  :on-click on-connect}
          (tr "workspace.toolbar.mcp-connect-here")])]]]))

(mf/defc top-toolbar*
  {::mf/wrap [mf/memo]}
  [{:keys [layout]}]
  (let [selected-drawing-tool (mf/deref refs/selected-drawing-tool)
        selected-edition      (mf/deref refs/selected-edition)
        toolbar-hidden        (mf/deref toolbar-hidden-ref)
        toolbar-unavailable  (mf/deref toolbar-unavailable-ref)
        mcp                   (mf/deref refs/mcp)
        toolbar-ref           (mf/use-ref nil)
        drag-state-ref        (mf/use-ref nil)
        corner*               (mf/use-state :bottom-left)
        corner                (deref corner*)
        orientation*          (mf/use-state :horizontal)
        orientation           (deref orientation*)

        plugins-enabled? (features/active-feature? @st/state "plugins/runtime")
        read-only?       (mf/use-ctx ctx/workspace-read-only?)

        mcp-conn-status  (get mcp :connection-status)
        mcp-valid-token? (get mcp :token-valid)
        mcp-enabled?     (get mcp :enabled)

        mcp-connected?   (= "connected" mcp-conn-status)
        mcp-show?        (and (contains? cf/flags :mcp)
                              mcp-enabled?
                              mcp-valid-token?)

        separator?       (or plugins-enabled? *assert* mcp-show?)

        on-display-plugins-manager
        (mf/use-fn
         (fn []
           (st/emit! (ev/event {::ev/name "open-plugins-manager"
                                ::ev/origin "workspace:toolbar"})
                     (modal/show :plugin-management {}))))

        on-toggle-debug-panel
        (mf/use-fn
         (mf/deps layout)
         (fn []
           (let [is-sidebar-closed (contains? layout :collapse-left-sidebar)]
             (when is-sidebar-closed
               (st/emit! (dw/toggle-layout-flag :collapse-left-sidebar)))
             (st/emit! (dw/remove-layout-flag :shortcuts)
                       (-> (dw/toggle-layout-flag :debug-panel)
                           (vary-meta assoc ::ev/origin "workspace-left-toolbar"))))))

        on-interrupt
        (mf/use-fn
         (fn []
           (st/emit! :interrupt
                     (dw/clear-edition-mode)
                     (dwdc/clear-drawing))))

        on-select-tool
        (mf/use-fn
         (fn [event]
           (let [tool (-> (dom/get-current-target event)
                          (dom/get-data "tool")
                          (keyword))]
             (st/emit! :interrupt
                       (dw/clear-edition-mode)
                       (dw/select-for-drawing tool)))))

        on-toggle-toolbar
        (mf/use-fn
         (fn [_event]
           (st/emit! (dwc/toggle-toolbar-visibility))))

        on-toggle-orientation
        (mf/use-fn
         (fn []
           (swap! orientation* #(if (= % :horizontal) :vertical :horizontal))))

        on-drag-start
        (mf/use-fn
         (fn [event]
           (when (= 0 (.-button event))
             (dom/prevent-default event)
             (let [root (mf/ref-val toolbar-ref)
                   rect (.getBoundingClientRect root)]
               (mf/set-ref-val! drag-state-ref
                                {:pointer-id (.-pointerId event)
                                 :point (dom/get-client-position event)
                                 :left (.-left rect)
                                 :top (.-top rect)
                                 :width (.-width rect)
                                 :height (.-height rect)})
               (dom/capture-pointer event)))))

        on-drag-move
        (mf/use-fn
         (fn [event]
           (when-let [{:keys [pointer-id point]} (mf/ref-val drag-state-ref)]
             (when (= pointer-id (.-pointerId event))
               (let [current (dom/get-client-position event)
                     delta-x (- (:x current) (:x point))
                     delta-y (- (:y current) (:y point))]
                 (dom/set-css-property! (mf/ref-val toolbar-ref)
                                        "translate"
                                        (str delta-x "px " delta-y "px")))))))

        on-drag-end
        (mf/use-fn
         (fn [event]
           (when-let [{:keys [pointer-id point left top width height]}
                      (mf/ref-val drag-state-ref)]
             (when (= pointer-id (.-pointerId event))
               (let [root     (mf/ref-val toolbar-ref)
                     viewport (when root
                                (.closest root "[data-testid='viewport']"))]
                 (when viewport
                   (let [bounds     (.getBoundingClientRect viewport)
                         current    (dom/get-client-position event)
                         delta-x    (- (:x current) (:x point))
                         delta-y    (- (:y current) (:y point))
                         center-x   (+ left delta-x (/ width 2))
                         center-y   (+ top delta-y (/ height 2))
                         left-side? (< center-x (+ (.-left bounds) (/ (.-width bounds) 2)))
                         top-side?  (< center-y (+ (.-top bounds) (/ (.-height bounds) 2)))]
                     (reset! corner* (cond
                                       (and top-side? left-side?) :top-left
                                       top-side? :top-right
                                       left-side? :bottom-left
                                       :else :bottom-right))))
                 (mf/set-ref-val! drag-state-ref nil)
                 (dom/unset-css-property! root "translate")
                 (dom/release-pointer event))))))

        on-drag-cancel
        (mf/use-fn
         (fn [event]
           (when-let [{:keys [pointer-id]} (mf/ref-val drag-state-ref)]
             (when (= pointer-id (.-pointerId event))
               (mf/set-ref-val! drag-state-ref nil)
               (dom/unset-css-property! (mf/ref-val toolbar-ref) "translate")
               (dom/release-pointer event)))))

        on-drag-key-down
        (mf/use-fn
         (mf/deps corner)
         (fn [event]
           (let [next-corner (get-in
                              {:top-left {:ArrowRight :top-right :ArrowDown :bottom-left}
                               :top-right {:ArrowLeft :top-left :ArrowDown :bottom-right}
                               :bottom-left {:ArrowRight :bottom-right :ArrowUp :top-left}
                               :bottom-right {:ArrowLeft :bottom-left :ArrowUp :top-right}}
                              [corner (.-key event)])]
             (when next-corner
               (dom/prevent-default event)
               (reset! corner* next-corner)))))

        on-drag-lost-capture
        (mf/use-fn
         (fn [_]
           (mf/set-ref-val! drag-state-ref nil)
           (dom/unset-css-property! (mf/ref-val toolbar-ref) "translate")))]

    (when-not (or read-only? toolbar-unavailable)
      [:div {:role "toolbar"
             :aria-label (tr "workspace.toolbar.label")
             :aria-orientation (name orientation)
             :tab-index "0"
             :ref toolbar-ref
             :class (stl/css-case :toolbar true
                                  :hidden toolbar-hidden
                                  :vertical (= orientation :vertical)
                                  :horizontal (= orientation :horizontal)
                                  :corner-top-left (= corner :top-left)
                                  :corner-top-right (= corner :top-right)
                                  :corner-bottom-left (= corner :bottom-left)
                                  :corner-bottom-right (= corner :bottom-right))
             :data-testid "workspace-toolbar"
             :data-corner (name corner)}
       [:> icon-button* {:variant "ghost"
                         :class (stl/css :toolbar-drag-handle)
                         :icon i/drag-handle
                         :aria-label (tr "workspace.toolbar.move-toolbar")
                         :has-tooltip false
                         :on-key-down on-drag-key-down
                         :on-pointer-down on-drag-start
                         :on-pointer-move on-drag-move
                         :on-pointer-up on-drag-end
                         :on-pointer-cancel on-drag-cancel
                         :on-lost-pointer-capture on-drag-lost-capture}]
       [:ul {:class (stl/css :toolbar-options)
             :id "workspace-toolbar-options"
             :aria-label (tr "workspace.toolbar.options")
             :data-testid "toolbar-options"}
        [:li {:class (stl/css :toolbar-option)}
         [:> icon-button* {:variant "ghost"
                           :tooltip-placement "bottom"
                           :aria-pressed (and (nil? selected-drawing-tool)
                                              (not selected-edition))
                           :aria-label (tr "workspace.toolbar.move"  (sc/get-tooltip :move))
                           :icon i/move
                           :on-click on-interrupt}]]

        [:li {:class (stl/css :toolbar-option)}
         [:> icon-button* {:variant "ghost"
                           :tooltip-placement "bottom"
                           :aria-pressed (= selected-drawing-tool :frame)
                           :aria-label (tool-label :frame)
                           :icon i/board
                           :on-click on-select-tool
                           :data-tool "frame"}]]

        [:> group-tool* {:key :shapes
                         :group (get grouped-tools :shapes)
                         :drawtool selected-drawing-tool
                         :menu-id "workspace-shape-tools-menu"
                         :on-select-tool on-select-tool}]

        [:li {:class (stl/css :toolbar-option)}
         [:> icon-button* {:variant "ghost"
                           :tooltip-placement "bottom"
                           :aria-pressed (= selected-drawing-tool :text)
                           :aria-label (tool-label :text)
                           :icon i/text
                           :on-click on-select-tool
                           :data-tool "text"}]]

        [:li {:class (stl/css :toolbar-option)}
         [:> image-upload-tool*]]

        [:> group-tool* {:key :free-draw
                         :group (get grouped-tools :free-draw)
                         :drawtool selected-drawing-tool
                         :menu-id "workspace-free-draw-tools-menu"
                         :on-select-tool on-select-tool}]

        (when separator?
          [:div {:class (stl/css :toolbar-separator)}])

        (when plugins-enabled?
          [:li {:class (stl/css :toolbar-option)}
           [:> icon-button* {:variant "ghost"
                             :tooltip-placement "bottom"
                             :aria-label (tool-label :plugins)
                             :icon i/puzzle
                             :on-click on-display-plugins-manager
                             :data-tool "plugins"}]])

        (when *assert*
          [:li {:class (stl/css :toolbar-option)}
           [:> icon-button* {:variant "ghost"
                             :tooltip-placement "bottom"
                             :aria-pressed (contains? layout :debug-panel)
                             :aria-label (tool-label :debug)
                             :icon i/bug
                             :on-click on-toggle-debug-panel}]])

        (when mcp-show?
          [:li {:class (stl/css :toolbar-option)}
           [:> mcp-tool* {:is-mcp-connected mcp-connected?}]])]

       [:> icon-button* {:variant "ghost"
                         :class (stl/css :toolbar-orientation)
                         :icon (if (= orientation :horizontal)
                                 i/flex-vertical
                                 i/flex-horizontal)
                         :aria-label (if (= orientation :horizontal)
                                       (tr "workspace.toolbar.vertical")
                                       (tr "workspace.toolbar.horizontal"))
                         :aria-pressed (= orientation :vertical)
                         :has-tooltip true
                         :tooltip-placement "bottom"
                         :on-click on-toggle-orientation}]
       [:> icon-button* {:variant "ghost"
                         :class (stl/css :toolbar-handler)
                         :icon i/expand
                         :aria-label (if toolbar-hidden
                                       (tr "workspace.toolbar.expand-options")
                                       (tr "workspace.toolbar.collapse-options"))
                         :aria-expanded (not toolbar-hidden)
                         :aria-controls "workspace-toolbar-options"
                         :has-tooltip true
                         :tooltip-placement "bottom"
                         :on-click on-toggle-toolbar}]])))
