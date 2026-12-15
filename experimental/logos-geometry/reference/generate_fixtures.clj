(ns generate-fixtures
  (:require [app.common.geom.matrix :as gmt]
            [app.common.geom.point :as gpt]
            [clojure.data.json :as json]
            [clojure.java.io :as io]))

(defn matrix [values] (apply gmt/matrix values))

(defn finite-value [x]
  (cond
    (and (number? x) (Double/isNaN (double x))) "NaN"
    (and (number? x) (Double/isInfinite (double x))) (if (pos? x) "Infinity" "-Infinity")
    (gmt/matrix? x) [(.a ^app.common.geom.matrix.Matrix x) (.b ^app.common.geom.matrix.Matrix x)
                     (.c ^app.common.geom.matrix.Matrix x) (.d ^app.common.geom.matrix.Matrix x)
                     (.e ^app.common.geom.matrix.Matrix x) (.f ^app.common.geom.matrix.Matrix x)]
    (gpt/point? x) [(:x x) (:y x)]
    :else x))

(defn result [fixture]
  (let [m (some-> (:matrix fixture) matrix)
        rhs (some-> (:rhs fixture) matrix)]
    (case (:operation fixture)
      "multiply" (finite-value (gmt/multiply m rhs))
      "translation" (finite-value (gmt/translate-matrix (:x fixture) (:y fixture)))
      "scale" (finite-value (gmt/scale-matrix (gpt/point (:x fixture) (:y fixture))))
      "rotation" (finite-value (gmt/rotate-matrix (:degrees fixture)))
      "determinant" (finite-value (gmt/determinant m))
      "inverse" (finite-value (gmt/inverse m))
      "transform_point" (finite-value (gpt/transform (gpt/point (first (:point fixture)) (second (:point fixture))) m))
      "repeat_multiply" (finite-value (reduce gmt/multiply (gmt/matrix) (map matrix (:values fixture))))
      (throw (ex-info "Unsupported fixture operation" {:case fixture})))))

(let [input (json/read-str (slurp (first *command-line-args*)) :key-fn keyword)
      cases (:cases input)
      output (assoc input :cases (mapv #(assoc % :reference (result %)) cases))]
  (spit (second *command-line-args*) (str (json/write-str output :escape-slash false) "\n")))
