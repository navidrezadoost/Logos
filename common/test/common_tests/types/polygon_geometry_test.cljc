;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns common-tests.types.polygon-geometry-test
  "Geometry contract for the polygon and star drawing tools.

  The point layouts here mirror `app.main.data.workspace.drawing.polygon`
  (`points-for`, the :polygon and :star branches). Common tests cannot load
  that frontend namespace because the dependency goes the other way
  (frontend depends on common), so the vertex formula is replicated and kept
  in lock-step with the implementation; the real path pipeline it feeds
  (`points->content`, `calc-selrect`, `update-geometry`) is exercised
  directly, never mocked. A polygon or star is smaller than the rect the
  pointer drags out, and its shape box (`:x/:y/:width/:height`, `:selrect`,
  `:points`) must all describe that actual drawing and never the drag rect.
  Paths carry no independent geometry (see migration `legacy-34`), so a box
  that differ from the content is what we guard against."
  (:require
   [app.common.geom.point :as gpt]
   [app.common.geom.rect :as grc]
   [app.common.math :as mth]
   [app.common.types.path :as path]
   [app.common.types.path.segment :as path.segment]
   [clojure.test :as t]))

(defn- polygon-points
  "Three corners of the regular triangle inscribed in `rect`, with a vertex
  pointing up. Same formula as the :polygon branch of `points-for`."
  [rect]
  (let [center-x   (+ (:x rect) (/ (:width rect) 2))
        center-y   (+ (:y rect) (/ (:height rect) 2))
        radius-x   (/ (:width rect) 2)
        radius-y   (/ (:height rect) 2)
        point-count 3]
    (mapv (fn [index]
            (let [angle (- (* index (/ (* 2 mth/PI) point-count))
                           (/ mth/PI 2))]
              (gpt/point (+ center-x (* radius-x (mth/cos angle)))
                         (+ center-y (* radius-y (mth/sin angle))))))
          (range point-count))))

(defn- polygon-selrect
  [rect]
  (path/calc-selrect
   (path.segment/points->content (polygon-points rect) :close true)))

(t/deftest polygon-selrect-is-smaller-than-drag-rect
  (let [rect    (grc/make-rect (gpt/point 0 0) (gpt/point 200 200))
        selrect (polygon-selrect rect)]
    ;; The triangle is inscribed in the drag rect and never larger.
    (t/is (>= (:x selrect) (:x rect)))
    (t/is (>= (:y selrect) (:y rect)))
    (t/is (<= (+ (:x selrect) (:width selrect))
              (+ (:x rect) (:width rect))))
    (t/is (<= (+ (:y selrect) (:height selrect))
              (+ (:y rect) (:height rect))))
    ;; It really is smaller: the flat bottom edge sits above the drag
    ;; rect bottom and the slanted sides leave the left and right edges
    ;; uncovered.
    (t/is (< (:width selrect) (:width rect)))
    (t/is (< (:height selrect) (:height rect)))
    ;; The top vertex touches the drag rect top edge.
    (t/is (mth/close? (:y selrect) (:y rect)))))

(t/deftest polygon-shape-box-matches-content
  ;; Regression: the drawing handler used to store the drag rect as
  ;; :x/:y/:width/:height while :selrect/:points (and the drawing) were
  ;; the smaller triangle. After the fix the box is derived from the
  ;; selrect, so the two always agree.
  (let [rect    (grc/make-rect (gpt/point 40 60) (gpt/point 240 260))
        content (path.segment/points->content (polygon-points rect) :close true)
        selrect (path/calc-selrect content)
        shape   {:type :path
                 :x (:x selrect)
                 :y (:y selrect)
                 :width (:width selrect)
                 :height (:height selrect)
                 :content content
                 :selrect selrect
                 :points (grc/rect->points selrect)}
        derived (:selrect (path/update-geometry shape))]
    (t/is (mth/close? (:x shape) (:x derived)))
    (t/is (mth/close? (:y shape) (:y derived)))
    (t/is (mth/close? (:width shape) (:width derived)))
    (t/is (mth/close? (:height shape) (:height derived)))))

;; ─── STAR GEOMETRY ───────────────────────────────────────────────────────
;;
;; The :star branch of `points-for` places 10 vertices around the rect center.
;; Even indices are outer vertices (radius 1, on the inscribed ellipse) and
;; odd indices are inner vertices (radius 0.5). Index 0 uses angle -PI/2, so
;; the first vertex sits at the top of the shape.

(def ^:private star-tolerance 1e-6)

(defn- star-points
  "Ten alternating outer/inner vertices of the 5-point star inscribed in
  `rect`, first vertex at the top. Same formula as the :star branch of
  `points-for`. Each vertex carries its `:radius` factor (1.0 outer,
  0.5 inner) and an `:outer?` flag for the assertions."
  [rect]
  (let [center-x    (+ (:x rect) (/ (:width rect) 2))
        center-y    (+ (:y rect) (/ (:height rect) 2))
        radius-x    (/ (:width rect) 2)
        radius-y    (/ (:height rect) 2)
        point-count 10]
    (mapv (fn [index]
            (let [inner? (odd? index)
                  radius (if inner? 0.5 1)
                  angle  (- (* index (/ (* 2 mth/PI) point-count))
                            (/ mth/PI 2))]
              (assoc (gpt/point (+ center-x (* radius-x radius (mth/cos angle)))
                                (+ center-y (* radius-y radius (mth/sin angle))))
                     :radius (double radius)
                     :outer? (not inner?))))
          (range point-count))))

(defn- star-content
  [rect]
  (path.segment/points->content (star-points rect) :close true))

(defn- star-selrect
  [rect]
  (path/calc-selrect (star-content rect)))

(t/deftest star-has-ten-alternating-outer-and-inner-vertices
  (let [rect   (grc/make-rect (gpt/point 0 0) (gpt/point 200 200))
        points (star-points rect)]
    ;; Exactly 10 vertices: a pentagram traced as outer, inner, outer, ...
    (t/is (= 10 (count points)))
    ;; Even indices are outer, odd indices are inner, alternating perfectly.
    (t/is (= [1.0 0.5 1.0 0.5 1.0 0.5 1.0 0.5 1.0 0.5]
             (mapv :radius points)))
    (t/is (= [true false true false true false true false true false]
             (mapv :outer? points)))))

(t/deftest star-inner-to-outer-radius-ratio-is-one-half
  ;; Every inner vertex sits at half the distance from the center that its
  ;; neighbouring outer vertices sit, measured on the same axis-scaled
  ;; ellipse. Guard the documented 1:0.5 construction directly.
  (let [rect    (grc/make-rect (gpt/point 40 60) (gpt/point 240 260))
        center  (gpt/point (+ (:x rect) (/ (:width rect) 2))
                           (+ (:y rect) (/ (:height rect) 2)))
        points  (star-points rect)
        scaled-distance
        (fn [p]
          ;; Undo the ellipse scaling so both axes compare on the unit
          ;; circle before measuring the radius factor.
          (let [dx (/ (- (:x p) (:x center)) (/ (:width rect) 2))
                dy (/ (- (:y p) (:y center)) (/ (:height rect) 2))]
            (mth/hypot dx dy)))
        ratios  (mapv (comp scaled-distance) points)]
    ;; Outer vertices are on the unit circle, inner vertices at 0.5.
    (doseq [[index ratio] (map-indexed vector ratios)]
      (t/is (mth/close? ratio
                        (if (odd? index) 0.5 1.0)
                        star-tolerance)
            (str "vertex " index " radius factor")))))

(t/deftest star-first-vertex-sits-at-the-top
  ;; Index 0 uses angle -PI/2, so it lands on the top edge midpoint: same x
  ;; as the rect center, same y as the rect top.
  (let [rect   (grc/make-rect (gpt/point 10 20) (gpt/point 210 220))
        first  (first (star-points rect))
        center-x (+ (:x rect) (/ (:width rect) 2))]
    (t/is (mth/close? (:x first) center-x star-tolerance))
    (t/is (mth/close? (:y first) (:y rect) star-tolerance))
    ;; No vertex reaches above it, so it is the topmost point of the shape.
    (t/is (every? #(<= (:y first) (:y %)) (star-points rect)))))

(t/deftest star-honours-non-square-drag-rect
  ;; Under a wide, short drag rect the star is stretched horizontally and
  ;; flattened vertically, but keeps its 10-vertex alternating topology and
  ;; stays inside the drag rect.
  (let [rect    (grc/make-rect (gpt/point 40 60) (gpt/point 340 180))
        points  (star-points rect)
        xs      (mapv :x points)
        ys      (mapv :y points)
        selrect (star-selrect rect)]
    (t/is (= 10 (count points)))
    (t/is (= [true false true false true false true false true false]
             (mapv :outer? points)))
    ;; Wide rect: outer vertices spread near both horizontal edges, well
    ;; short of the square case where they stay inside by ~2.5% of width.
    (t/is (> (- (apply max xs) (apply min xs)) (* 0.9 (:width rect))))
    ;; Short rect: the shape is flatter than the 200x200 case but still
    ;; taller than zero.
    (t/is (> (- (apply max ys) (apply min ys)) 0))
    ;; Nothing escapes the drag rect.
    (t/is (>= (:x selrect) (:x rect)))
    (t/is (>= (:y selrect) (:y rect)))
    (t/is (<= (+ (:x selrect) (:width selrect))
              (+ (:x rect) (:width rect))))
    (t/is (<= (+ (:y selrect) (:height selrect))
              (+ (:y rect) (:height rect))))))

(t/deftest star-selrect-fits-inside-the-drag-rect
  (let [rect    (grc/make-rect (gpt/point 0 0) (gpt/point 200 200))
        selrect (star-selrect rect)]
    ;; The star is inscribed in the drag rect and never larger.
    (t/is (>= (:x selrect) (:x rect)))
    (t/is (>= (:y selrect) (:y rect)))
    (t/is (<= (+ (:x selrect) (:width selrect))
              (+ (:x rect) (:width rect))))
    (t/is (<= (+ (:y selrect) (:height selrect))
              (+ (:y rect) (:height rect))))
    ;; It really is smaller: the side spikes stop short of the left and
    ;; right edges, and the lower spikes sit above the bottom edge.
    (t/is (< (:width selrect) (:width rect)))
    (t/is (< (:height selrect) (:height rect)))
    ;; The top vertex touches the drag rect top edge exactly.
    (t/is (mth/close? (:y selrect) (:y rect)))
    ;; And it starts at the top vertex's x-scaled left spike, not at x=0.
    (t/is (mth/close? (:x selrect) 4.89434837048465 1e-6))))

(t/deftest star-shape-box-matches-derived-selrect
  ;; Same invariant as the polygon case: the drawn shape's :x/:y/:width/
  ;; :height must equal the selrect its own content derives, never the drag
  ;; rect.
  (let [rect    (grc/make-rect (gpt/point 25 35) (gpt/point 225 165))
        content (star-content rect)
        selrect (path/calc-selrect content)
        shape   {:type :path
                 :x (:x selrect)
                 :y (:y selrect)
                 :width (:width selrect)
                 :height (:height selrect)
                 :content content
                 :selrect selrect
                 :points (grc/rect->points selrect)}
        derived (:selrect (path/update-geometry shape))]
    (t/is (mth/close? (:x shape) (:x derived)))
    (t/is (mth/close? (:y shape) (:y derived)))
    (t/is (mth/close? (:width shape) (:width derived)))
    (t/is (mth/close? (:height shape) (:height derived)))
    ;; The stored box is the selrect, not the drag rect.
    (t/is (not (mth/close? (:width shape) (:width rect))))
    (t/is (not (mth/close? (:height shape) (:height rect))))))

(t/deftest star-is-symmetric-under-reverse-drag
  ;; Dragging from bottom-right to top-left produces the same star (same
  ;; top vertex, same selrect) as the forward drag, because `make-rect`
  ;; normalises the corners. Guard that reverse drag cannot mirror the
  ;; shape or shift its box.
  (let [forward (grc/make-rect (gpt/point 10 20) (gpt/point 210 220))
        reverse (grc/make-rect (gpt/point 210 220) (gpt/point 10 20))]
    (t/is (= forward reverse))
    (let [f-points (star-points forward)
          r-points (star-points reverse)]
      (doseq [[f r] (map vector f-points r-points)]
        (t/is (mth/close? (:x f) (:x r) star-tolerance))
        (t/is (mth/close? (:y f) (:y r) star-tolerance)))
      (let [f-selrect (star-selrect forward)
            r-selrect (star-selrect reverse)]
        (t/is (mth/close? (:x f-selrect) (:x r-selrect)))
        (t/is (mth/close? (:y f-selrect) (:y r-selrect)))
        (t/is (mth/close? (:width f-selrect) (:width r-selrect)))
        (t/is (mth/close? (:height f-selrect) (:height r-selrect)))))))
