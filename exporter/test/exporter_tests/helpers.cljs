;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.helpers
  "Test helpers shared by the exporter suites.")

(defn finish!
  "Calls `done` and returns `nil`.

  Promesa callbacks adopt whatever promise they return. A callback that
  returns `(done)` hands back the next test's promise, so a later rejection
  leaks into an already finished test. Promise callbacks must return `nil`
  after they finish the test."
  [done]
  (done)
  nil)
