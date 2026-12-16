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
   [exporter-tests.helpers :as h]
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
                  (h/finish! done)))
        (p/catch (fn [error]
                   (t/is (= :authentication-required (:code (ex-data error))))
                   (h/finish! done))))))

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

(t/deftest unresolved-session-is-checked-again-on-the-next-request
  (t/async done
    (let [fetches   (atom 0)
          resolved? (atom false)
          profile   (uuid/next)
          resolver  (auth/create-profile-id-resolver
                     (fn [_]
                       (swap! fetches inc)
                       (p/resolved (if @resolved? profile uuid/zero))))]
      (-> (resolver "session-token")
          (p/then (fn [first-result]
                    (reset! resolved? true)
                    (p/then (resolver "session-token")
                            (fn [second-result]
                              [first-result second-result]))))
          (p/then (fn [results]
                    (t/is (= [nil profile] results))
                    (t/is (= 2 @fetches))
                    (h/finish! done)))
          (p/catch (fn [error]
                     (t/is false (str "resolver test failed: " error))
                     (h/finish! done)))))))

(t/deftest revoked-session-is-rejected-on-the-next-request
  (t/async done
    (let [revoked? (atom false)
          fetches  (atom 0)
          profile  (uuid/next)
          resolver (auth/create-profile-id-resolver
                    (fn [_]
                      (swap! fetches inc)
                      (p/resolved (if @revoked? uuid/zero profile))))
          requests (with-redefs [auth/resolve-profile-id resolver]
                     (let [first-request (auth/require-profile-id "session-token")]
                       (reset! revoked? true)
                       (let [second-request (-> (auth/require-profile-id "session-token")
                                                (p/then (fn [result] {:profile result}))
                                                (p/catch (fn [error]
                                                           {:code (:code (ex-data error))})))]
                         (p/all [first-request second-request]))))]
      (-> requests
          (p/then (fn [results]
                    (t/is (= [profile {:code :authentication-required}] results))
                    (t/is (= 2 @fetches))
                    (h/finish! done)))
          (p/catch (fn [error]
                     (t/is false (str "resolver test failed: " error))
                     (h/finish! done)))))))
