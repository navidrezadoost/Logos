;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.runner
  (:require
   [clojure.string :as str]
   [kaocha.runner :as kaocha]))

(defn -main
  [& args]
  (when-not (and (= "true" (System/getenv "PENPOT_TEST_DATABASE_DISPOSABLE"))
                 (not (str/blank? (System/getenv "PENPOT_TEST_DATABASE_URI"))))
    (binding [*out* *err*]
      (println "Refusing backend tests: set PENPOT_TEST_DATABASE_DISPOSABLE=true and an explicit PENPOT_TEST_DATABASE_URI."))
    (System/exit 2))
  (apply kaocha/-main args))
