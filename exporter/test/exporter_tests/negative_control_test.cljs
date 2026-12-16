;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.negative-control-test
  "Negative controls for the test runner. These tests fail on purpose. Run
  them through `scripts/test-negative-controls.js`, which asserts the exit
  code and the report of a failing run. They are not part of the default
  suite and `--focus` refuses them unless the runner names this namespace."
  (:require
   [cljs.test :as t :include-macros true]
   [exporter-tests.helpers :as h]
   [promesa.core :as p]))

(t/deftest rejecting-async-body-is-reported-as-an-error
  (t/async done
    ;; The body returns a promise that rejects before it calls `done`. The
    ;; runner must report the rejection as an `:error` and carry on.
    (p/do
      (p/rejected (js/Error. "negative control: async body rejected"))
      (h/finish! done))))

(t/deftest test-after-the-rejecting-body-still-runs
  (t/async done
    (t/is true "the runner reached the test after a rejecting async body")
    (h/finish! done)))

(t/deftest duplicate-done-calls-finish-the-test-once
  (t/async done
    ;; The runner must treat repeated completion calls as one continuation.
    (h/finish! done)
    (h/finish! done)))

(t/deftest test-after-duplicate-done-runs-once
  (t/async done
    (t/is true "the runner continued once after duplicate completion")
    (h/finish! done)))

(t/deftest rejecting-body-after-done-makes-the-run-fail
  (t/async done
    (h/finish! done)
    ;; A rejection after `done`. The runner records it so the run still
    ;; exits 1, even though cljs.test has already counted the test as a
    ;; pass.
    (p/rejected (js/Error. "negative control: rejection after done"))))
