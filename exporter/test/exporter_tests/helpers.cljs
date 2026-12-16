;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.helpers
  "Test helpers shared by the exporter suites."
  (:require
   [clojure.string :as str]
   [goog.object :as gobj]
   [promesa.core :as p]))

(defn finish!
  "Calls `done` and returns `nil`.

  Promesa callbacks adopt whatever promise they return. A callback that
  returns `(done)` hands back the next test's promise, so a later rejection
  leaks into an already finished test. Promise callbacks must return `nil`
  after they finish the test."
  [done]
  (done)
  nil)

(defn- namespace-object
  "The object the compiler stores a namespace's vars on, or nil.

  The compiler emits each var as a property on this object, so replacing the
  property replaces the root the var dereferences. `goog.provide` registers
  the object under the munged namespace name: dashes become `_$` and reserved
  words gain a `$` (`app.handlers.export$`). The test build does not publish
  it where `cljs.core/find-ns-obj` looks, so each segment is resolved on
  `globalThis`."
  [ns-sym]
  (or (find-ns-obj ns-sym)
      (let [segments (map (fn [segment]
                            (let [munged (munge segment)]
                              (str/replace (str munged) "-" "_$")))
                          (str/split (str (name ns-sym)) #"\."))]
        (reduce (fn [parent segment]
                  (when (object? parent)
                    (gobj/get parent segment)))
                js/globalThis
                segments))))

(defn pin!
  "Installs a mock fn for every var in `mocks` (qualified symbol to fn) and
  returns a thunk that puts the original roots back.

  Use this instead of `with-redefs` when the code under test runs after the
  test body returns. `with-redefs` restores its vars as soon as its body
  returns, so a mock installed around a form that returns a promise is gone
  before the async continuations that still have to run under the mock
  execute. `with-redefs` only fits code under test that runs inside its
  body."
  [mocks]
  (let [entries (mapv (fn [[sym f]]
                        (let [ns-sym (symbol (namespace sym))
                              obj    (namespace-object ns-sym)
                              key    (munge (name sym))]
                          (when-not (object? obj)
                            (throw (js/Error.
                                    (str "pin! cannot find namespace " ns-sym))))
                          (when (undefined? (gobj/get obj key))
                            (throw (js/Error.
                                    (str "pin! cannot find var " sym))))
                          [obj key (gobj/get obj key) f]))
                      mocks)]
    (doseq [[obj key _ f] entries]
      (gobj/set obj key f))
    (fn restore! []
      (doseq [[obj key original] entries]
        (gobj/set obj key original)))))

(defn pinned
  "Pins `mocks` while `f` runs and restores the original roots once the
  promise `f` returns settles, whether it fulfills or rejects. Returns that
  promise."
  [mocks f]
  (let [restore! (pin! mocks)
        promise  (try
                   (f)
                   (catch :default cause
                     (restore!)
                     (p/rejected cause)))]
    (p/finally promise restore!)))
