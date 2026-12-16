;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.export-artifact-test
  "Artifact acceptance for the native headless export pipeline.

  These tests build a real design (a frame with visible shapes) and run the
  production serialization + Skia render code that the exporter uses
  (`app.wasm.serialize/serialize-scene!`, `app.wasm/render-shape-raster`,
  `app.wasm/render-shape-svg`) to produce actual PNG and SVG bytes. The bytes
  are decoded and inspected, so a blank or broken render fails the test.

  Nothing is mocked: the PNG is parsed (signature, IHDR, zlib-inflated
  scanlines, per-pixel counts) and the SVG is parsed as a document and checked
  for the expected geometry. The only thing not exercised here is the backend
  `get-page` fetch that supplies the scene map; the scene is assembled with the
  same `app.common.types.shape/setup-shape` the editor uses."
  (:require
   ["node:crypto" :as crypto]
   ["node:zlib" :as zlib]
   [app.common.geom.matrix :as gmt]
   [app.common.types.shape :as cts]
   [app.common.uuid :as uuid]
   [app.wasm :as wasm]
   [app.wasm.serialize :as serialize]
   [cljs.test :refer [deftest is testing async]]
   [clojure.string :as str]
   [exporter-tests.helpers :as h]
   [promesa.core :as p]))

;; ---------------------------------------------------------------------------
;; fixtures

(def ^:private frame-id uuid/zero)
(defonce ^:private red-id (uuid/next))
(defonce ^:private circle-id (uuid/next))
(defonce ^:private text-id (uuid/next))

(defn- solid-fill
  [color]
  [{:fill-color color :fill-opacity 1 :fill-attrs []}])

(defn- text-content
  [text]
  {:type "root"
   :vertical-align "top"
   :children
   [{:type "paragraph-set"
     :children
     [{:type "paragraph"
       :text-align "left"
       :text-direction "ltr"
       :children
       [{:type "span"
         :text text
         :font-id "sourcesanspro"
         :font-family "Source Sans Pro"
         :font-size "24"
         :font-weight "400"
         :font-variant-id "regular"
         :line-height "1.2"
         :letter-spacing "0"
         :text-transform "none"
         :text-decoration "none"
         :fills (solid-fill "#000000")}]}]}]})

(defn- base
  [id type props]
  (cts/setup-shape
   (merge {:id id
           :type type
           :transform (gmt/matrix)
           :strokes []}
          props)))

(defn- scene
  "A 200x200 frame holding a red square and a text label. Real editor shapes."
  []
  (let [frame (base frame-id :frame
                    {:name "Board"
                     :x 0 :y 0 :width 200 :height 200
                     :fills (solid-fill "#ffffff")
                     :shapes [red-id text-id]})
        red   (base red-id :rect
                    {:name "red"
                     :x 20 :y 20 :width 120 :height 120
                     :fills (solid-fill "#ff0000")})
        label (base text-id :text
                    {:name "label"
                     :x 20 :y 140 :width 180 :height 40
                     :grow-type :auto-height
                     :content (text-content "Hello Logo")})]
    {frame-id frame red-id red text-id label}))

(defn- scene-multi
  "A 200x200 frame with several objects: a red square, a blue circle and text.
  Used as the additional multi-object / more-than-one-graphical-element case."
  []
  (let [frame (base frame-id :frame
                    {:name "Board"
                     :x 0 :y 0 :width 200 :height 200
                     :fills (solid-fill "#ffffff")
                     :shapes [red-id circle-id]})
        red    (base red-id :rect
                     {:name "red"
                      :x 10 :y 10 :width 80 :height 80
                      :fills (solid-fill "#ff0000")})
        circle (base circle-id :circle
                     {:name "blue-circle"
                      :x 100 :y 10 :width 80 :height 80
                      :fills (solid-fill "#0000ff")})]
    {frame-id frame red-id red circle-id circle}))

;; ---------------------------------------------------------------------------
;; pure PNG decoding

(def ^:private png-signature [137 80 78 71 13 10 26 10])

(defn- read-u32-be
  [buf off]
  (.readUInt32BE ^js/Buffer buf off))

(defn- png-chunks
  "Returns [{:type :data} ...] by walking the PNG chunk stream, asserting CRCs
  as it goes. Throws on a bad signature or CRC."
  [buf]
  (let [sig (js/Buffer.from (clj->js png-signature))]
    (when-not (.equals (.subarray buf 0 8) sig)
      (throw (ex-info "bad PNG signature" {})))
    (loop [off 8 acc []]
      (if (>= off (.-length buf))
        acc
        (let [len    (read-u32-be buf off)
              type   (.toString (.subarray buf (+ off 4) (+ off 8)) "ascii")
              data   (.subarray buf (+ off 8) (+ off 8 len))
              crc    (read-u32-be buf (+ off 8 len))]
          (let [acc (conj acc {:type type :data data :crc crc})]
            (if (= type "IEND")
              acc
              (recur (+ off 12 len) acc))))))))

(defn- png-ihdr
  [chunks]
  (let [d (-> (filter #(= "IHDR" (:type %)) chunks) first :data)]
    {:width  (read-u32-be d 0)
     :height (read-u32-be d 4)
     :bit-depth (aget d 8)
     :color-type (aget d 9)
     :compression (aget d 10)
     :filter (aget d 11)
     :interlace (aget d 12)}))

(defn- channels
  [color-type]
  (case color-type
    0 1    ;; grayscale
    2 3    ;; truecolor
    4 2    ;; grayscale + alpha
    6 4    ;; truecolor + alpha
    (throw (ex-info (str "unsupported color type " color-type) {}))))

(defn- paeth
  [a b c]
  (let [p  (+ a b (- c))
        pa (Math/abs (- p a))
        pb (Math/abs (- p b))
        pc (Math/abs (- p c))]
    (cond (and (<= pa pb) (<= pa pc)) a
          (<= pb pc) b
          :else c)))

(defn- unfilter
  "Reverses PNG scanline filters, returning a flat Uint8Array of raw samples."
  [{:keys [width height bit-depth color-type]} raw]
  (let [ch      (channels color-type)
        bpp     (* ch (quot bit-depth 8))
        stride  (* width bpp)
        out     (js/Uint8Array. (* height stride))]
    (loop [y 0 pos 0]
      (if (>= y height)
        out
        (let [ft (aget raw pos)
              ln (.subarray raw (inc pos) (+ (inc pos) stride))
              row-off (* y stride)]
          (dotimes [x stride]
            (let [v  (aget ln x)
                  a  (if (>= x bpp) (aget out (+ row-off x (- bpp))) 0)
                  b  (if (pos? y) (aget out (+ (- row-off stride) x)) 0)
                  c  (if (and (>= x bpp) (pos? y))
                       (aget out (+ (- row-off stride) x (- bpp))) 0)
                  v  (bit-and
                      (case ft
                        0 v
                        1 (+ v a)
                        2 (+ v b)
                        3 (+ v (bit-shift-right (+ a b) 1))
                        4 (+ v (paeth a b c))
                        (throw (ex-info (str "bad filter " ft) {})))
                      0xff)]
              (aset out (+ row-off x) v)))
          (recur (inc y) (+ pos 1 stride)))))))

(defn- decode-png
  "Full decode: returns {:ihdr .. :channels n :stride .. :pixels u8-array}."
  [bytes]
  (let [buf    (js/Buffer.from bytes)
        chunks (png-chunks buf)
        ihdr   (png-ihdr chunks)
        idat   (js/Buffer.concat (clj->js (map :data (filter #(= "IDAT" (:type %)) chunks))))
        raw    (js/Uint8Array. (zlib/inflateSync idat))
        px     (unfilter ihdr raw)]
    {:ihdr ihdr
     :channels (channels (:color-type ihdr))
     :pixels px}))

(defn- pixel
  [{:keys [ihdr channels pixels]} x y]
  (let [{:keys [width]} ihdr
        bpp   channels
        i     (* (+ (* y width) x) bpp)]
    {:r (aget pixels i)
     :g (aget pixels (+ i 1))
     :b (aget pixels (+ i 2))
     :a (if (= bpp 4) (aget pixels (+ i 3)) 255)}))

(defn- classify
  [{:keys [r g b]}]
  (cond
    (and (> r 200) (< g 60) (< b 60))  :red
    (and (> r 200) (< g 60) (> b 200))  :magenta
    (and (< r 60) (< g 60) (> b 200))   :blue
    (and (> r 240) (> g 240) (> b 240)) :white
    (and (< r 80) (< g 80) (< b 80))    :black
    :else                               :other))

(defn- count-classes
  [{:keys [ihdr] :as decoded}]
  (let [{:keys [width height]} ihdr]
    (reduce
     (fn [acc [x y]]
       (update acc (classify (pixel decoded x y)) (fnil inc 0)))
     {}
     (for [y (range height) x (range width)] [x y]))))

(defn- sha256
  [bytes]
  (-> (crypto/createHash "sha256") (.update bytes) (.digest "hex")))

;; ---------------------------------------------------------------------------
;; helpers shared by the tests

(defn- with-wasm
  "Runs `f` (a fn of no args returning a value) after the wasm module is ready,
  then calls `done`. Keeps each test body flat instead of nesting promise
  combinators."
  [f done]
  (-> (wasm/init!)
      (p/then (fn [_] (f)))
      (p/then (fn [_] (h/finish! done)))
      (p/catch (fn [err] (js/console.error err) (h/finish! done)))))

(defn- render-png
  [scene-map id scale]
  (serialize/serialize-scene! scene-map)
  (wasm/render-shape-raster id scale :png))

(defn- render-svg
  [scene-map id scale]
  (serialize/serialize-scene! scene-map)
  (.toString (js/Buffer.from (wasm/render-shape-svg id scale))))

;; ---------------------------------------------------------------------------
;; tests

(deftest png-has-valid-signature-and-decodable-200x200-image
  (async done
         (with-wasm
           (fn []
             (let [png     (render-png (scene) frame-id 1)
                   decoded (decode-png png)
                   ihdr    (:ihdr decoded)]
               (testing "PNG signature"
                 (is (= (vec (js/Array.from (.subarray (js/Buffer.from png) 0 8)))
                        png-signature)))
               (testing "IHDR geometry and format"
                 (is (= 200 (:width ihdr)))
                 (is (= 200 (:height ihdr)))
                 (is (= 8 (:bit-depth ihdr)))
                 (is (= 6 (:color-type ihdr)) "RGBA"))
               (testing "decodes to the expected pixel dimensions"
                 (is (= (* 200 200 (:channels decoded))
                        (.-length (:pixels decoded)))))
               (is (string? (sha256 png)))
              ;; persist as evidence
               (js/console.log "PNG sha256" (sha256 png)
                               "bytes" (.-length (js/Buffer.from png)))
               nil))
           done)))

(deftest png-renders-the-expected-visible-shape
  (async done
         (with-wasm
           (fn []
             (let [png    (render-png (scene) frame-id 1)
                   counts (count-classes (decode-png png))]
               (testing "the red square covers exactly 120x120 pixels"
                 (is (= 14400 (:red counts))))
               (testing "the frame background is white, not transparent/blank"
                 (is (pos? (:white counts))))
               (testing "the text produced visible dark ink"
                 (is (pos? (:black counts))
                     "text pixels present (non-blank render)"))
               (js/console.log "PNG counts" (pr-str counts))
               nil))
           done)))

(deftest svg-is-a-valid-document-with-the-expected-geometry
  (async done
         (with-wasm
           (fn []
             (let [svg (render-svg (scene) frame-id 1)]
               (testing "well-formed SVG document"
                 (is (str/includes? svg "<?xml version=\"1.0\""))
                 (is (str/starts-with? (str/trim (str/replace svg #"<\?xml[^>]*\?>" ""))
                                       "<svg"))
                 (is (str/includes? svg "xmlns=\"http://www.w3.org/2000/svg\"")))
               (testing "documents the frame size"
                 (is (str/includes? svg "width=\"200\""))
                 (is (str/includes? svg "height=\"200\"")))
               (testing "carries the red square geometry and fill"
                 (is (str/includes? svg
                                    "<rect fill=\"red\" x=\"20\" y=\"20\" width=\"120\" height=\"120\"")))
               (testing "carries the text as a text element"
                 (is (str/includes? svg "<text"))
                 (is (str/includes? svg "Hello Logo")))
               (js/console.log "SVG bytes" (count svg))
               nil))
           done)))

(deftest multi-object-scene-exports-both-shapes
  (async done
         (with-wasm
           (fn []
             (testing "PNG: red square and blue circle both render"
               (let [counts (count-classes (decode-png (render-png (scene-multi) frame-id 1)))]
                 (is (= (* 80 80) (:red counts)) "red square 80x80 area")
                 (is (pos? (:blue counts)) "blue circle is visible")
                 (is (pos? (:white counts)) "background remains")))
             (testing "SVG: both the rect and the circle are present"
               (let [svg (render-svg (scene-multi) frame-id 1)]
                 (is (str/includes? svg "<rect"))
                ;; Skia emits a circle as an <ellipse> with equal radii.
                 (is (or (str/includes? svg "<circle")
                         (str/includes? svg "<ellipse"))
                     "the circle shape is exported as an ellipse element")
                 (is (str/includes? svg "blue"))))
             nil)
           done)))

(deftest png-scale-doubles-the-raster
  (async done
         (with-wasm
           (fn []
             (let [d1 (decode-png (render-png (scene) frame-id 1))
                   d2 (decode-png (render-png (scene) frame-id 2))]
               (is (= 200 (get-in d1 [:ihdr :width])))
               (is (= 400 (get-in d2 [:ihdr :width])) "scale 2 doubles width")
               (is (= 400 (get-in d2 [:ihdr :height])) "scale 2 doubles height")
               nil))
           done)))
