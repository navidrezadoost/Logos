;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.main.data.workspace.drawing.polygon
  (:require
   [app.common.geom.point :as gpt]
   [app.common.geom.rect :as grc]
   [app.common.geom.shapes.flex-layout :as gslf]
   [app.common.geom.shapes.grid-layout :as gslg]
   [app.common.math :as mth]
   [app.common.types.container :as ctn]
   [app.common.types.path :as path]
   [app.common.types.path.segment :as path.segment]
   [app.common.types.shape :as cts]
   [app.common.types.shape.layout :as ctl]
   [app.common.types.shape-tree :as ctst]
   [app.main.data.helpers :as dsh]
   [app.main.data.workspace.drawing.common :as common]
   [app.main.snap :as snap]
   [app.main.streams :as ms]
   [app.util.array :as array]
   [app.util.mouse :as mse]
   [beicon.v2.core :as rx]
   [potok.v2.core :as ptk]))

(defn- adjust-ratio
  [point initial]
  (let [v  (gpt/to-vec point initial)
        dx (mth/abs (:x v))
        dy (mth/abs (:y v))
        sx (mth/sign (:x v))
        sy (mth/sign (:y v))]
    (cond-> point
      (> dx dy) (assoc :y (- (:y point) (* sy (- dx dy))))
      (> dy dx) (assoc :x (- (:x point) (* sx (- dy dx)))))))

(defn- points-for
  [tool rect]
  (let [center-x (+ (:x rect) (/ (:width rect) 2))
        center-y (+ (:y rect) (/ (:height rect) 2))
        radius-x (/ (:width rect) 2)
        radius-y (/ (:height rect) 2)
        point-count (if (= tool :star) 10 3)]
    (mapv (fn [index]
            (let [inner? (and (= tool :star) (odd? index))
                  radius  (if inner? 0.5 1)
                  angle   (- (* index (/ (* 2 mth/PI) point-count))
                             (/ mth/PI 2))]
              (gpt/point (+ center-x (* radius-x radius (mth/cos angle)))
                         (+ center-y (* radius-y radius (mth/sin angle))))))
          (range point-count))))

(defn- update-shape
  [shape tool initial point shift? mod?]
  (let [point    (cond-> point shift? (adjust-ratio initial))
        start    (if mod?
                   (gpt/point (- (* 2 (:x initial)) (:x point))
                              (- (* 2 (:y initial)) (:y point)))
                   initial)
        rect     (grc/make-rect start point)
        content  (path.segment/points->content (points-for tool rect) :close true)
        selrect  (path/calc-selrect content)]
    ;; The bounding box of a polygon or a star is not the drag rect: the
    ;; top vertex sits on the rect's top edge and the flat bottom edge is
    ;; above the rect's bottom edge, so the drawing is narrower and
    ;; shorter than the drag. Derive :x/:y/:width/:height from the actual
    ;; selrect so the shape's box matches its content and stays
    ;; consistent with :selrect/:points (paths carry no independent
    ;; geometry, see `legacy-34`).
    (-> shape
        (assoc :x (:x selrect)
               :y (:y selrect)
               :width (:width selrect)
               :height (:height selrect)
               :content content
               :selrect selrect
               :points (grc/rect->points selrect)))))

(defn handle-drawing
  [tool]
  (ptk/reify ::handle-drawing
    ptk/WatchEvent
    (watch [_ state stream]
      (let [stopper     (mse/drag-stopper stream)
            layout      (:workspace-layout state)
            zoom        (get-in state [:workspace-local :zoom] 1)
            snap-pixel? (contains? layout :snap-pixel-grid)
            initial     (cond-> @ms/mouse-position snap-pixel? (gpt/round-step 1))
            page-id     (:current-page-id state)
            objects     (dsh/lookup-page-objects state page-id)
            focus       (:workspace-focus-selected state)
            frame-id    (->> (ctst/top-nested-frame objects initial)
                             (ctn/get-first-valid-parent objects)
                             :id)
            flex-layout? (ctl/flex-layout? objects frame-id)
            grid-layout? (ctl/grid-layout? objects frame-id)
            drop-index   (when flex-layout? (gslf/get-drop-index frame-id objects initial))
            drop-cell    (when grid-layout? (gslg/get-drop-cell frame-id objects initial))
            shape       (-> (cts/setup-shape {:type :path
                                              :x (:x initial)
                                              :y (:y initial)
                                              :frame-id frame-id
                                              :parent-id frame-id
                                              :content []
                                              :initialized? true
                                              :click-draw? false})
                            (update-shape tool initial
                                          (gpt/point (+ (:x initial) 100)
                                                     (+ (:y initial) 100))
                                          false false)
                            (cond-> (some? drop-index)
                              (with-meta {:index drop-index}))
                            (cond-> (some? drop-cell)
                              (with-meta {:cell drop-cell})))]
        (rx/concat
         (rx/of #(update % :workspace-drawing assoc :object shape))
         (->> ms/mouse-position
              (rx/filter #(> (* (gpt/distance % initial) zoom) 10))
              (rx/take-until stopper)
              (rx/with-latest-from ms/mouse-position-shift ms/mouse-position-alt)
              (rx/switch-map
               (fn [[point shift? mod? :as current]]
                 (->> (snap/closest-snap-point page-id [shape] objects layout zoom focus point)
                      (rx/map #(array/conj current %))
                      (rx/map (fn [[_ shift? mod? snapped-point]]
                                #(update-in % [:workspace-drawing :object]
                                            update-shape tool initial snapped-point shift? mod?)))))))
         (->> (rx/of (common/handle-finish-drawing))
              (rx/delay 100)))))))
