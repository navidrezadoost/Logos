;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.auth-test
  (:require
   [app.auth :as auth]
   [app.common.uuid :as uuid]
   [cljs.test :as t :include-macros true]
   [promesa.core :as p]))

(t/deftest legacy-export-requires-an-authenticated-session
  (t/async done
    (-> (auth/require-profile-id nil)
        (p/then (fn [_]
                  (t/is false "A missing session must be rejected")
                  (done)))
        (p/catch (fn [error]
                   (t/is (= :authentication-required (:code (ex-data error))))
                   (done))))))

(t/deftest legacy-export-identity-overrides-the-request-body
  (let [authenticated-profile (uuid/next)
        forged-profile        (uuid/next)
        params                {:profile-id forged-profile :cmd :export-shapes}]
    (t/is (= authenticated-profile
             (:profile-id (auth/bind-legacy-export-profile-id
                           params authenticated-profile))))))

(t/deftest export-job-ownership-hides-other-profiles-jobs
  (let [owner (uuid/next)
        other (uuid/next)
        job   {:id (uuid/next) :profile-id owner}]
    (t/is (= job (auth/check-owner! job owner)))
    (try
      (auth/check-owner! job other)
      (t/is false "A different profile must not read or cancel this job")
      (catch :default error
        (t/is (= :not-found (:type (ex-data error))))
        (t/is (= :object-not-found (:code (ex-data error))))
        (t/is (not (contains? (ex-data error) :profile-id)))))))
