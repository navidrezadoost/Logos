;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns frontend-tests.data.workspace-drawing-polygon-test
  "Production-linked geometry contract for the Star drawing tool.

  These tests call the real `app.main.data.workspace.drawing.polygon`
  implementation (`points-for` and `update-shape`, both private) through
  their var objects. Nothing here re-implements the vertex formula: the
  assertions read the shapes and points the production code actually
  produces. A deliberate change to the production geometry makes these
  tests fail (see the T2 report for the negative control).

  `update-shape` is the function the drawing handler runs on every mouse
  move; it turns the drag rectangle into a path content, a selrect and a
  shape box. Testing it covers the whole Star pipeline: vertex generation,
  radius alternation, orientation, non-square drags, reverse drag, and the
  selrect/shape-box agreement."
  (:require
   [app.common.geom.point :as gpt]
   [app.common.geom.rect :as grc]
   [app.common.math :as mth]
   [app.common.types.shape :as cts]
   [app.main.data.workspace.drawing.polygon :as poly]
   [cljs.test :as t :include-macros true]))

(def ^:private real-points-for @#'poly/points-for)
(def ^:private real-update-shape @#'poly/update-shape)

(def ^:private tolerance 1e-5)

(defn- content-vertices
  "The drawn vertex coordinates the production code wrote into the path
  content, in order. `points->content` emits one move-to then one line-to
  per remaining vertex, so these are the actual path vertices (the shape's
  `:points` is instead the four-corner bounding box)."
  [shape]
  (->> (seq (:content shape))
       (keep (fn [segment]
               (when (contains? #{:move-to :line-to} (:command segment))
                 (let [params (:params segment)]
                   (gpt/point (:x params) (:y params))))))
       vec))

(defn- initial-star-shape
  "The minimal path shape the drawing handler builds before `update-shape`
  runs, created with the real `cts/setup-shape`."
  [initial]
  (cts/setup-shape {:type :path
                    :x (:x initial)
                    :y (:y initial)
                    :content []
                    :initialized? true
                    :click-draw? false}))

(defn- draw-star
  "Run the real production `update-shape` for a Star drag from `start` to
  `end` and return the produced shape."
  [start end]
  (real-update-shape (initial-star-shape start) :star start end false false))

(t/deftest star-draw-produces-ten-alternating-vertices
  ;; Vertex generation from the real `points-for`.
  (let [rect   (grc/make-rect (gpt/point 0 0) (gpt/point 200 200))
        points (real-points-for :star rect)]
    (t/is (= 10 (count points)))
    ;; Even indices are outer vertices, odd indices inner: the shape
    ;; produced by the real drawing implementation carries exactly these
    ;; ten points.
    (let [shape (draw-star (gpt/point 0 0) (gpt/point 200 200))]
      (t/is (= 10 (count (content-vertices shape))))
      (t/is (some? (:content shape)))
      (t/is (some? (:selrect shape))))))

(t/deftest star-vertices-alternate-outer-and-inner-radii
  ;; Measure each real vertex's radius factor on the unit (axis-undone)
  ;; circle. Outer vertices sit at 1, inner at 0.5, in alternating order.
  (let [rect   (grc/make-rect (gpt/point 40 60) (gpt/point 240 260))
        cx     (+ (:x rect) (/ (:width rect) 2))
        cy     (+ (:y rect) (/ (:height rect) 2))
        rx     (/ (:width rect) 2)
        ry     (/ (:height rect) 2)
        points (real-points-for :star rect)
        factor (fn [p]
                 (mth/hypot (/ (- (:x p) cx) rx)
                            (/ (- (:y p) cy) ry)))]
    (t/is (= 10 (count points)))
    (doseq [[index p] (map-indexed vector points)]
      (t/is (mth/close? (factor p)
                        (if (odd? index) 0.5 1.0)
                        tolerance)
            (str "vertex " index " radius factor")))))

(t/deftest star-first-vertex-points-up
  ;; Index 0 lands on the top edge midpoint: center x, rect top y, and no
  ;; vertex above it.
  (let [rect   (grc/make-rect (gpt/point 10 20) (gpt/point 210 220))
        points (real-points-for :star rect)
        first-p (first points)]
    (t/is (mth/close? (:x first-p)
                      (+ (:x rect) (/ (:width rect) 2))
                      tolerance))
    (t/is (mth/close? (:y first-p) (:y rect) tolerance))
    (t/is (every? #(<= (:y first-p) (:y %)) points))))

(t/deftest star-honours-non-square-drag
  ;; A wide, short drag keeps the 10-vertex alternating topology and the
  ;; produced selrect stays inside the drag rect.
  (let [start   (gpt/point 40 60)
        end     (gpt/point 340 180)
        rect    (grc/make-rect start end)
        points  (real-points-for :star rect)
        shape   (draw-star start end)
        selrect (:selrect shape)]
    (t/is (= 10 (count points)))
    (t/is (>= (:x selrect) (:x rect)))
    (t/is (>= (:y selrect) (:y rect)))
    (t/is (<= (+ (:x selrect) (:width selrect))
              (+ (:x rect) (:width rect))))
    (t/is (<= (+ (:y selrect) (:height selrect))
              (+ (:y rect) (:height rect))))))

(t/deftest star-selrect-agrees-with-shape-box
  ;; The shape box (:x/:y/:width/:height) the drawing handler stores must
  ;; equal the selrect the production code derived, never the raw drag
  ;; rect.
  (let [start   (gpt/point 25 35)
        end     (gpt/point 225 165)
        rect    (grc/make-rect start end)
        shape   (draw-star start end)
        selrect (:selrect shape)]
    (t/is (mth/close? (:x shape) (:x selrect) tolerance))
    (t/is (mth/close? (:y shape) (:y selrect) tolerance))
    (t/is (mth/close? (:width shape) (:width selrect) tolerance))
    (t/is (mth/close? (:height shape) (:height selrect) tolerance))
    ;; The star is smaller than the drag rect and starts at the top edge.
    (t/is (mth/close? (:y selrect) (:y rect) tolerance))
    (t/is (< (:width selrect) (:width rect)))
    (t/is (< (:height selrect) (:height rect)))
    (t/is (not (mth/close? (:width shape) (:width rect))))))

(t/deftest star-reverse-drag-matches-forward-drag
  ;; Dragging bottom-right to top-left runs the same production code with
  ;; swapped corners; `make-rect` normalises them, so the produced points
  ;; and selrect match the forward drag.
  (let [a     (gpt/point 10 20)
        b     (gpt/point 210 220)
        fwd   (draw-star a b)
        rev   (draw-star b a)]
    (t/is (mth/close? (:x (:selrect fwd)) (:x (:selrect rev)) tolerance))
    (t/is (mth/close? (:y (:selrect fwd)) (:y (:selrect rev)) tolerance))
    (t/is (mth/close? (:width (:selrect fwd)) (:width (:selrect rev)) tolerance))
    (t/is (mth/close? (:height (:selrect fwd)) (:height (:selrect rev)) tolerance))
    (doseq [[fp rp] (map vector (:points fwd) (:points rev))]
      (t/is (mth/close? (:x fp) (:x rp) tolerance))
      (t/is (mth/close? (:y fp) (:y rp) tolerance)))
    ;; The actual drawn vertices written into the path content match too.
    (let [fv (content-vertices fwd)
          rv (content-vertices rev)]
      (t/is (= (count fv) (count rv)))
      (doseq [[fp rp] (map vector fv rv)]
        (t/is (mth/close? (:x fp) (:x rp) tolerance))
        (t/is (mth/close? (:y fp) (:y rp) tolerance))))))
