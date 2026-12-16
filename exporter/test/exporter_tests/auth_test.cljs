;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.auth-test
  (:require
   [app.auth :as auth]
   [app.common.uuid :as uuid]
   [cljs.test :as t]))

(defn- export-entry
  [& {:keys [share-id]}]
  {:file-id (uuid/next)
   :page-id (uuid/next)
   :share-id share-id})

(t/deftest legacy-export-ownership-uses-only-the-session-profile
  (let [attacker-profile (uuid/next)]
    (t/is (= uuid/zero (auth/profile-id-for-legacy-export nil)))
    (t/is (= attacker-profile
             (auth/profile-id-for-legacy-export attacker-profile)))))

(t/deftest anonymous-legacy-export-requires-share-links-on-every-entry
  (let [share-id (uuid/next)
        shared   (export-entry :share-id share-id)
        private  (export-entry)]
    (t/is (= [{:file-id (:file-id shared)
               :page-id (:page-id shared)
               :share-id share-id}]
             (vec (auth/anonymous-share-exports
                   {:cmd :export-shapes :exports [shared]}))))
    (t/is (nil? (auth/anonymous-share-exports
                 {:cmd :export-shapes :exports [shared private]})))
    (t/is (nil? (auth/anonymous-share-exports
                 {:cmd :export-frames :exports [shared]})))))
