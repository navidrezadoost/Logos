(ns generate-geometry-oracle
  (:require [app.common.geom.matrix :as gmt]
            [app.common.geom.point :as gpt]
            [app.common.geom.rect :as grc]
            [clojure.data.json :as json]))

(defn pt [[x y]] (gpt/point x y))
(defn pts [values] (mapv pt values))
(defn to-rect [values] (apply grc/make-rect values))
(defn rect-map [value]
  (when value
    (select-keys value [:x :y :width :height :x1 :y1 :x2 :y2])))
(defn point-map [value]
  (when value (select-keys value [:x :y])))
(defn point-values [value] [(:x value) (:y value)])
(defn bounds-values [value] (mapv point-values value))
(defn transform-points [points matrix]
  (mapv #(gpt/transform % matrix) points))
(defn chain-matrix [matrices]
  (reduce (fn [result values] (gmt/multiply result (apply gmt/matrix values)))
          (gmt/matrix)
          matrices))

(defn evaluate [fixture]
  (let [{:keys [operation input]} fixture
        {:keys [x y rect corners left right point other points rects matrix degrees matrices bounds]} input
        rect-value (when rect (to-rect rect))
        other-rect (when other (to-rect other))]
    (case operation
      "point" (point-map (gpt/point x y))
      "point_add" (point-map (gpt/add (pt left) (pt right)))
      "point_subtract" (point-map (gpt/subtract (pt left) (pt right)))
      "point_multiply" (point-map (gpt/multiply (pt left) (pt right)))
      "point_distance" (gpt/distance (pt left) (pt right))
      "point_close" (gpt/close? (pt left) (pt right))
      "rect_make" (rect-map rect-value)
      "rect_corners" (rect-map (apply grc/corners->rect corners))
      "rect_points" (mapv point-values (grc/rect->points rect-value))
      "rect_center" (point-map (grc/rect->center rect-value))
      "points_rect" (rect-map (grc/points->rect (pts points)))
      "bounds_rect" (rect-map (grc/bounds->rect (pts points)))
      "rect_contains_point" (grc/contains-point? rect-value (pt point))
      "rect_contains_rect" (grc/contains-rect? rect-value other-rect)
      "rect_overlaps" (grc/overlaps-rects? rect-value other-rect)
      "rect_clip" (rect-map (grc/clip-rect rect-value other-rect))
      "rect_union" (rect-map (grc/join-rects (map to-rect rects)))
      "bounds_from_rect" (mapv point-values (grc/rect->points rect-value))
      "rect_transform" (bounds-values (transform-points (grc/rect->points rect-value) (apply gmt/matrix matrix)))
      "rect_transform_rotation" (bounds-values (transform-points (grc/rect->points rect-value) (gmt/rotate-matrix degrees)))
      "bounds_transform" (bounds-values (transform-points (pts points) (apply gmt/matrix matrix)))
      "bounds_transform_chain" (bounds-values (transform-points (pts points) (chain-matrix matrices)))
      "bounds_union" (let [joined (grc/join-rects (map (comp grc/bounds->rect pts) bounds))]
                        (mapv point-values (or (some-> joined grc/rect->points) [])))
      (throw (ex-info "Unsupported fixture operation" {:operation operation :id (:id fixture)})))))

(let [input (json/read-str (slurp (first *command-line-args*)) :key-fn keyword)
      output {:reference_commit (:reference_commit input)
              :cases (mapv (fn [fixture]
                             {:id (:id fixture)
                              :expected (evaluate fixture)})
                           (:cases input))}]
  (spit (second *command-line-args*) (str (json/write-str output) "\n")))
