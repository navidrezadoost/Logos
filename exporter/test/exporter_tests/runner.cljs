;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.runner
  (:require
   [app.common.logging :as l]
   [cljs.test :as t]
   [clojure.string :as str]
   [clojure.tools.cli :refer [parse-opts]]
   [exporter-tests.auth-test]
   [exporter-tests.export-artifact-test]
   [exporter-tests.export-shapes-test]
   [exporter-tests.handlers-test]
   [exporter-tests.http-test]
   [exporter-tests.jobs-test]
   [exporter-tests.negative-control-test]
   [exporter-tests.renderer-svg-test]
   [exporter-tests.scheduler-test]
   [exporter-tests.shell-test]
   [exporter-tests.wasm-pool-test]
   [goog.object :as gobj]))

(enable-console-print!)

(defonce ^:private unhandled-rejections (atom []))

(.on js/process "unhandledRejection"
     (fn [reason _promise]
       (swap! unhandled-rejections conj reason)))

(def test-namespaces
  ['exporter-tests.export-artifact-test
   'exporter-tests.auth-test
   'exporter-tests.handlers-test
   'exporter-tests.export-shapes-test
   'exporter-tests.http-test
   'exporter-tests.jobs-test
   'exporter-tests.renderer-svg-test
   'exporter-tests.scheduler-test
   'exporter-tests.shell-test
   'exporter-tests.wasm-pool-test])

(assert (every? find-ns-obj test-namespaces)
        "test-namespaces contains a namespace that isn't required in runner.cljs")

(def negative-control-namespaces
  "Namespaces the default run skips. `--focus` accepts them so the negative
  control script can run a failing namespace on purpose."
  ['exporter-tests.negative-control-test])

(defmethod t/report [:cljs.test/default :begin-test-var]
  [m]
  (let [v (:var m)]
    (println (str "  ▸ " (:ns (meta v)) "/" (:name (meta v))))))

(defmethod t/report [:cljs.test/default :end-run-tests]
  [result]
  ;; Let Node report pending unhandled rejections before exiting. Otherwise a
  ;; rejection can abort the runner before cljs.test prints its full summary.
  (js/setTimeout
   (fn []
     (let [unhandled @unhandled-rejections
           successful? (and (cljs.test/successful? result) (empty? unhandled))]
       (doseq [reason unhandled]
         (js/console.error "Unhandled promise rejection in exporter tests:" reason))
       (.exit js/process (if successful? 0 1))))
   0))

(def ^:private log-levels
  #{:trace :debug :info :warn :error})

(def cli-options
  [["-f" "--focus FOCUS" "Run one test namespace or one test var, e.g. exporter-tests.renderer-svg-test/creates-the-correct-gradient-element"]
   ["-l" "--log-level LEVEL" "Set app logger level: trace|debug|info|warn|error"
    :parse-fn keyword
    :validate [log-levels "must be one of trace, debug, info, warn, error"]]
   ["-h" "--help"]])

(defn- argv
  []
  (let [args (->> (.-argv js/process)
                  (array-seq)
                  (drop 2))]
    ;; `pnpm run test -- --focus ...` forwards the separator to the node
    ;; process, so drop one leading `--` before handing args to tools.cli.
    (cond-> args
      (= "--" (first args)) rest)))

(defn- usage
  [summary]
  (str "Usage: node target/tests/test.js [options]\n\n"
       "Options:\n"
       summary "\n\n"
       "Build first with: pnpm run build:test\n\n"
       "Focus examples:\n"
       "  node target/tests/test.js --focus exporter-tests.renderer-svg-test\n"
       "  node target/tests/test.js --focus exporter-tests.renderer-svg-test/creates-the-correct-gradient-element\n\n"
       "Log level example:\n"
       "  node target/tests/test.js --focus exporter-tests.renderer-svg-test --log-level warn"))

(defn- fail!
  [message]
  (js/console.error message)
  (.exit js/process 1))

(defn- parse-focus
  [focus]
  (let [[ns-name test-name & extra] (str/split focus #"/")]
    (cond
      (or (str/blank? ns-name) (seq extra))
      (fail! (str "Invalid --focus value: " focus))

      (some? test-name)
      {:ns (symbol ns-name) :test test-name}

      :else
      {:ns (symbol ns-name)})))

(defn- fixture-value
  [ns-obj fixture-name]
  (let [value (gobj/get ns-obj (munge fixture-name))]
    (when-not (undefined? value)
      value)))

(defn- ns-test-vars
  [ns-sym]
  (when-let [ns-obj (find-ns-obj ns-sym)]
    (->> (js-keys ns-obj)
         (keep (fn [key]
                 (some-> (gobj/get ns-obj key)
                         (.-cljs$lang$var))))
         (filter (comp :test meta))
         (sort-by (comp :line meta)))))

(defn- ns-fixtures
  [ns-sym vars]
  (when-let [ns-obj (find-ns-obj ns-sym)]
    (let [ns-key        (or (some-> vars first meta :ns) ns-sym)
          once-fixtures (fixture-value ns-obj "cljs-test-once-fixtures")
          each-fixtures (fixture-value ns-obj "cljs-test-each-fixtures")]
      {:once (when once-fixtures {ns-key once-fixtures})
       :each (when each-fixtures {ns-key each-fixtures})})))

(defn- focused-namespaces
  []
  (into test-namespaces negative-control-namespaces))

(defn- selected-tests
  [{:keys [ns test]}]
  (when-not (some #{ns} (focused-namespaces))
    (fail! (str "Unknown test namespace: " ns)))
  (let [vars (vec (ns-test-vars ns))]
    (when (empty? vars)
      (fail! (str "No tests found in namespace: " ns)))
    (if test
      (let [test-sym (symbol test)
            test-var (some #(when (= test-sym (:name (meta %))) %) vars)]
        (if test-var
          {:vars [test-var]
           :fixtures (ns-fixtures ns [test-var])}
          (fail! (str "Unknown test var: " ns "/" test))))
      {:vars vars
       :fixtures (ns-fixtures ns vars)})))

(defn- merge-fixtures
  [fixtures]
  {:once (apply merge (keep :once fixtures))
   :each (apply merge (keep :each fixtures))})

(defn- report-uncaught
  "Reports `reason` as an `:error` in the running test.

  `cljs.test` counts one `:error` for a test body that throws synchronously
  (see `test-var-block*`). A rejecting async body is the same failure, so it
  should print the same way and make `cljs.test/successful?` fail."
  [reason]
  (t/report {:type :error
             :message "Uncaught exception, not in assertion."
             :expected nil
             :actual reason}))

(defn- observe-async-test
  "Wraps an `IAsyncTest` so the promise its body returns is observed.

  `cljs.test/run-block` invokes an `IAsyncTest` and drops the value the
  invocation returns. The `t/async` macro compiles to an `async` function, so
  that value is a promise. When a test body throws, the promise rejects with
  no handler, `done` is never called, the remaining tests never run, and
  Node aborts the run before `cljs.test` prints its summary.

  The wrapper forwards the invocation and attaches a handler to the returned
  promise. On rejection it reports the reason as a test error and calls
  `done`, so the run continues to the summary and exits 1 because the error
  is counted. The wrapper returns the original promise."
  [value]
  (if (and (some? value) (t/async? value))
    (let [proxy (js/Object.create value)]
      (set! (.-cljs$core$IFn$_invoke$arity$1 proxy)
            (fn [done]
              (let [finished? (volatile! false)
                    result (.call (.-cljs$core$IFn$_invoke$arity$1 value)
                                  value
                                  (fn []
                                    (when-not @finished?
                                      (vreset! finished? true)
                                      (done))))]
                (when (and (some? result) (fn? (.-then result)))
                  (.then result
                         (fn [_] nil)
                         (fn [e]
                           (if-not @finished?
                             ;; The continuation, the remaining tests and the
                             ;; summary all wait on `done`. Report the error
                             ;; and call `done` so the run finishes with the
                             ;; error counted.
                             (do
                               (report-uncaught e)
                               (vreset! finished? true)
                               (done))
                             ;; `done` already ran and the summary may already
                             ;; be printed. Record the reason so the
                             ;; `:end-run-tests` timer still exits 1.
                             (swap! unhandled-rejections conj e))
                           nil)))
                result)))
      proxy)
    value))

(defn- observe-test-fn
  [test-fn]
  (fn []
    (observe-async-test (test-fn))))

(defn- observe-test-var
  [v]
  (let [m (meta v)]
    (if-let [test-fn (:test m)]
      (with-meta v (assoc m :test (observe-test-fn test-fn)))
      v)))

(defn- run-test-vars!
  [tests]
  (let [vars     (mapv observe-test-var (vec (mapcat :vars tests)))
        fixtures (merge-fixtures (map :fixtures tests))
        env      (assoc (t/empty-env)
                        :once-fixtures (:once fixtures)
                        :each-fixtures (:each fixtures))
        summary  (volatile! {:test 0 :pass 0 :fail 0 :error 0 :type :summary})]
    (t/set-env! env)
    (t/run-block
     (concat (t/test-vars-block vars)
             [(fn []
                (vswap! summary
                        (partial merge-with +)
                        (:report-counters (t/get-current-env))))
              (fn []
                (t/report @summary)
                (t/report (assoc @summary :type :end-run-tests)))]))))

(defn- run-focused-test!
  [focus]
  (run-test-vars! [(selected-tests (parse-focus focus))]))

(defn -main
  []
  (let [{:keys [options errors summary]} (parse-opts (argv) cli-options)]
    (cond
      (seq errors)
      (fail! (str/join "\n" errors))

      (:help options)
      (do
        (println (usage summary))
        (.exit js/process 0))

      :else
      (do
        (l/setup! {:app (or (:log-level options) :warn)})
        (if (:focus options)
          (run-focused-test! (:focus options))
          (run-test-vars! (map #(selected-tests {:ns %}) test-namespaces)))))))
