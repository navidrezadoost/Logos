;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.auth-test
  (:require
   [app.auth :as auth]
   [app.config :as cf]
   [app.common.uuid :as uuid]
   [cljs.test :as t :include-macros true]
   [promesa.core :as p]))

(t/deftest internal-profile-lookup-identifies-the-exporter-client
  (let [headers (auth/profile-request-headers "session-token")]
    (t/is (= (str "penpot-exporter/" (:full cf/version))
             (aget headers "X-Client")))
    (t/is (= "auth-token=session-token" (aget headers "Cookie")))))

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

(t/deftest invalid-session-resolution-is-cached-for-sixty-seconds
  (t/async done
    (let [now       (atom 1000)
          fetches   (atom 0)
          resolver  (auth/create-profile-id-resolver
                     (fn [_]
                       (swap! fetches inc)
                       (p/resolved uuid/zero))
                     #(deref now))]
      (-> (resolver "invalid-token")
          (p/mcat (fn [first-result]
                    (swap! now + 59999)
                    (p/then (resolver "invalid-token")
                            (fn [cached-result]
                              (swap! now inc)
                              (p/then (resolver "invalid-token")
                                      (fn [expired-result]
                                        [first-result cached-result expired-result]))))))
          (p/then (fn [results]
                    (t/is (= [nil nil nil] results))
                    (t/is (= 2 @fetches))
                    (done)))
          (p/catch (fn [error]
                     (t/is false (str "resolver test failed: " error))
                     (done)))))))

(t/deftest revoked-session-remains-cached-until-sixty-second-expiry
  (t/async done
    (let [now       (atom 1000)
          revoked?  (atom false)
          fetches   (atom 0)
          profile   (uuid/next)
          resolver  (auth/create-profile-id-resolver
                     (fn [_]
                       (swap! fetches inc)
                       (p/resolved (if @revoked? uuid/zero profile)))
                     #(deref now))]
      (-> (resolver "session-token")
          (p/mcat (fn [first-result]
                    (reset! revoked? true)
                    (swap! now + 59999)
                    (p/then (resolver "session-token")
                            (fn [cached-result]
                              (swap! now inc)
                              (p/then (resolver "session-token")
                                      (fn [refreshed-result]
                                        [first-result cached-result refreshed-result]))))))
          (p/then (fn [results]
                    (t/is (= [profile profile nil] results))
                    (t/is (= 2 @fetches))
                    (done)))
          (p/catch (fn [error]
                     (t/is false (str "resolver test failed: " error))
                     (done)))))))
