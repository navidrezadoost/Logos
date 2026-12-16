;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.http-test
  (:require
   [app.http :as http]
   [cljs.test :refer [async deftest is]]
   [exporter-tests.helpers :as h]))

(deftest listens-on-the-configured-host
  (async done
         (let [node-http (.getBuiltinModule js/process "http")
               server    (.createServer node-http (fn [_ response] (.end response)))]
           (-> (http/listen server 0 "127.0.0.1")
               (.once "listening"
                      (fn []
                        (is (= "127.0.0.1" (.-address (.address server))))
                        (.close server (fn [] (h/finish! done)))))))))
