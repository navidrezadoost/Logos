;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns exporter-tests.handlers-test
  (:require
   [app.auth :as auth]
   [app.common.uuid :as uuid]
   [app.handlers.export :as export]
   [app.handlers.jobs :as job-handlers]
   [app.jobs :as jobs]
   [app.handlers :as handlers]
   [app.util.transit :as transit]
   [cljs.test :as t :include-macros true]
   [exporter-tests.helpers :as h]
   [promesa.core :as p]))

(defn- request
  [token wait]
  {:request/auth-token token
   :request/params {:cmd :export-shapes
                    :wait wait
                    :profile-id (uuid/next)
                    :exports [{:page-id (uuid/next)
                               :file-id (uuid/next)
                               :object-id (uuid/next)
                               :share-id (uuid/next)
                               :type :png
                               :suffix ""
                               :scale 1
                               :name "protected-file"}]}})

(defn- authentication-error
  []
  (ex-info "no valid session for this request"
           {:type :authentication
            :code :authentication-required}))

(defn- result
  "Turns a handler promise into a value that names the outcome: the resolved
  value, or the error code when the promise rejects."
  [promise]
  (-> promise
      (p/then (fn [value] {:value value}))
      (p/catch (fn [error]
                 {:code (:code (ex-data error))}))))

(defn- job-mocks
  "Mocks for the job handlers' collaborators. `effects` records every job
  operation the handlers start, and `jobs-calls` every direct call into the
  job store. Both stay empty when the session check rejects first. A test
  that pins these mocks reads them after the handler promises settle."
  [{:keys [effects jobs-calls profile job-id resolver]}]
  {'app.auth/resolve-profile-id resolver
   'app.handlers.export/conform-params identity
   'app.handlers.export/create-job! (fn [_ _]
                                      (swap! effects conj :create)
                                      (swap! jobs-calls conj :create)
                                      (p/resolved {:job {:id job-id
                                                         :profile-id profile}
                                                   :resource {}
                                                   :pending (p/resolved nil)}))
   'app.jobs/lookup (fn [_]
                      (swap! jobs-calls conj :lookup)
                      nil)
   'app.jobs/fetch (fn [_]
                     (swap! effects conj :fetch)
                     (swap! jobs-calls conj :fetch)
                     (p/resolved {:id job-id
                                  :profile-id profile}))
   'app.jobs/cancel! (fn [_]
                       (swap! effects conj :cancel)
                       (swap! jobs-calls conj :cancel)
                       (p/resolved nil))})

(t/deftest unresolved-sessions-are-rejected-before-export-starts
  (t/async done
    (let [export-calls       (atom [])
          require-profile-id (fn [_]
                               (p/rejected (authentication-error)))
          export!            (fn [token params]
                               (swap! export-calls conj [token params])
                               (p/resolved nil))
          handler            (handlers/create-handler require-profile-id export!)
          cases              [{:label "missing" :token nil}
                              {:label "invalid" :token "invalid-session"}
                              {:label "expired" :token "expired-session"}
                              {:label "unresolved" :token "unresolved-session"}]]
      (-> (p/all
           (mapv (fn [{:keys [label token]}]
                   (let [exchange (request token false)]
                     (-> (handler exchange)
                         (p/then (fn [response] [label response]))
                         (p/catch (fn [error]
                                    [label (handlers/on-error error exchange)])))))
                 cases))
          (p/then (fn [results]
                    (doseq [[label response] results]
                      (let [body (transit/decode (:response/body response))]
                        (t/is (= 401 (:response/status response)) label)
                        (t/is (= :authentication (:type body)) label)
                        (t/is (= :authentication-required (:code body)) label)
                        (t/is (not (re-find #"protected-file" (pr-str body))) label)))
                    ;; export! owns preparation, job creation, publication,
                    ;; scheduling and renderer-worker acquisition.
                    (t/is (empty? @export-calls))
                    (h/finish! done)))
          (p/catch (fn [error]
                     (t/is false (str "handler test failed: " error))
                     (h/finish! done)))))))

(t/deftest authentication-precedes-legacy-parameter-validation
  (t/async done
    (let [export-calls (atom 0)
          handler      (handlers/create-handler
                        (fn [_] (p/rejected (authentication-error)))
                        (fn [_ _]
                          (swap! export-calls inc)
                          (p/resolved nil)))
          exchange     {:request/auth-token "invalid-session"
                        :request/params {:cmd :unsupported}}]
      (-> (handler exchange)
          (p/then (fn [response]
                    (t/is false (str "Expected authentication rejection: " response))
                    (h/finish! done)))
          (p/catch (fn [error]
                     (let [response (handlers/on-error error exchange)
                           body     (transit/decode (:response/body response))]
                       (t/is (= 401 (:response/status response)))
                       (t/is (= :authentication-required (:code body)))
                       (t/is (zero? @export-calls))
                       (h/finish! done))))))))

(t/deftest expired-session-cannot-create-fetch-or-cancel-export-jobs
  (t/async done
    (let [revoked?   (atom false)
          fetches    (atom 0)
          effects    (atom [])
          profile    (uuid/next)
          job-id     (uuid/next)
          resolver   (auth/create-profile-id-resolver
                      (fn [_]
                        (swap! fetches inc)
                        (p/resolved (if @revoked? uuid/zero profile))))
          jobs-calls (atom [])
          mocks      (job-mocks {:effects effects
                                 :jobs-calls jobs-calls
                                 :profile profile
                                 :job-id job-id
                                 :resolver resolver})
          requests   (h/pinned
                      mocks
                      (fn []
                        ;; The primed call is answered while the session is
                        ;; still valid. The three handlers start after the
                        ;; revocation, so the backend check answers anonymous.
                        (let [primed (result (auth/require-profile-id "session-token"))]
                          (reset! revoked? true)
                          (p/all
                           (into [primed]
                                 (map result
                                      [(job-handlers/create
                                        {:request/auth-token "session-token"
                                         :request/params {:cmd :export-shapes}})
                                       (job-handlers/fetch
                                        {:request/auth-token "session-token"}
                                        job-id)
                                       (job-handlers/cancel
                                        {:request/auth-token "session-token"}
                                        job-id)]))))))]
      ;; The mocks stay pinned until every handler promise settles. The
      ;; handlers call their collaborators after they return, so a
      ;; `with-redefs` around this form would restore the real vars before
      ;; the continuations run and the checks below could not see a job
      ;; operation.
      (-> requests
          (p/then (fn [results]
                    (t/is (= {:value profile} (first results)))
                    (t/is (= (vec (repeat 3 {:code :authentication-required}))
                             (subvec results 1)))
                    (t/is (= 4 @fetches))
                    (t/is (empty? @effects))
                    (t/is (empty? @jobs-calls))
                    (h/finish! done)))
          (p/catch (fn [error]
                     (t/is false (str "job authorization test failed: " error))
                     (h/finish! done)))))))

(t/deftest job-mocks-record-operations-that-run-after-the-check
  (t/async done
    (let [effects    (atom [])
          jobs-calls (atom [])
          profile    (uuid/next)
          job-id     (uuid/next)
          mocks      (job-mocks {:effects effects
                                 :jobs-calls jobs-calls
                                 :profile profile
                                 :job-id job-id
                                 :resolver (fn [_] (p/resolved profile))})]
      ;; Control for the two tests above: with a valid session the same
      ;; pinned mocks record the job operations the handlers start after the
      ;; session check resolves. The `empty?` assertions above therefore fail
      ;; when an unexpected job operation runs.
      (-> (h/pinned
           mocks
           (fn []
             (p/all
              [(job-handlers/create
                {:request/auth-token "session-token"
                 :request/params {:cmd :export-shapes}})
               (job-handlers/cancel {:request/auth-token "session-token"} job-id)
               (job-handlers/fetch {:request/auth-token "session-token"} job-id)])))
          (p/then (fn [_]
                    (t/is (= {:create 1 :cancel 1 :fetch 3}
                             (frequencies @effects)))
                    (t/is (= {:create 1 :lookup 1 :cancel 1 :fetch 3}
                             (frequencies @jobs-calls)))
                    (h/finish! done)))
          (p/catch (fn [error]
                     (t/is false (str "job mock control failed: " error))
                     (h/finish! done)))))))

(t/deftest expired-session-holds-while-the-backend-check-is-in-flight
  (t/testing "a request admitted while the session was valid is refused when the
  backend check finishes after the session expired"
    (t/async done
      (let [effects    (atom [])
            profile    (uuid/next)
            job-id     (uuid/next)
            started    (atom 0)
            answered   (atom 0)
            ;; Every backend check is held open, then answered with the
            ;; session state the test chooses at that moment.
            pending    (atom [])
            enqueue    (fn [_token]
                         (swap! started inc)
                         (let [resolve* (volatile! nil)
                               promise  (p/create (fn [resolve _]
                                                    (vreset! resolve* resolve)))]
                           (swap! pending conj resolve*)
                           promise))
            answer     (fn [profile-id]
                         (doseq [resolve* @pending]
                           (@resolve* profile-id))
                         (swap! answered + (count @pending))
                         (reset! pending []))
            jobs-calls (atom [])
            mocks      (job-mocks
                        {:effects effects
                         :jobs-calls jobs-calls
                         :profile profile
                         :job-id job-id
                         :resolver (fn [token]
                                     (p/fmap (fn [_] nil) (enqueue token)))})
            requests   (h/pinned
                        mocks
                        (fn []
                          (let [calls [(result (job-handlers/create
                                                {:request/auth-token "session-token"
                                                 :request/params {:cmd :export-shapes}}))
                                       (result (job-handlers/fetch
                                                {:request/auth-token "session-token"}
                                                job-id))
                                       (result (job-handlers/cancel
                                                {:request/auth-token "session-token"}
                                                job-id))]]
                            ;; The three handlers reach the backend check on
                            ;; the next turn, one check each. The expired
                            ;; session then answers every check still waiting.
                            (.queueMicrotask
                             js/globalThis
                             (fn []
                               (t/is (= 3 @started))
                               (t/is (= 3 (count @pending)))
                               (answer uuid/zero)
                               (t/is (= 3 @answered))))
                            (p/all calls))))]
        ;; The mocks stay pinned until every handler promise settles, so the
        ;; checks below see any job operation that runs after the check.
        (-> requests
            (p/then (fn [results]
                      (t/is (= (vec (repeat 3 {:code :authentication-required}))
                               results))
                      (t/is (empty? @effects))
                      (t/is (empty? @jobs-calls))
                      (h/finish! done)))
            (p/catch (fn [error]
                       (t/is false (str "job authorization test failed: " error))
                       (h/finish! done))))))))

(t/deftest authenticated-profile-replaces-the-request-profile
  (t/async done
    (let [authenticated-profile (uuid/next)
          calls                 (atom [])
          resource              {:id (uuid/next)
                                 :path "/private/export.png"
                                 :filename "export.png"}
          result                {:uri "http://localhost/private/export.png"
                                 :filename "export.png"
                                 :mtype "image/png"}
          handler               (handlers/create-handler
                                 (fn [_] (p/resolved authenticated-profile))
                                 (fn [token params]
                                   (swap! calls conj [token params])
                                   (p/resolved {:resource resource
                                                :pending (p/resolved result)})))
          exchange              (request "valid-session" true)]
      (-> (handler exchange)
          (p/then (fn [response]
                    (let [[token params] (first @calls)]
                      (t/is (= "valid-session" token))
                      (t/is (= authenticated-profile (:profile-id params)))
                      (t/is (not= (:profile-id (:request/params exchange))
                                  (:profile-id params)))
                      (t/is (= (-> exchange :request/params :exports first :share-id)
                               (-> params :exports first :share-id)))
                      (t/is (= result (:response/body response)))
                      (h/finish! done))))
          (p/catch (fn [error]
                     (t/is false (str "handler test failed: " error))
                     (h/finish! done)))))))

(t/deftest authenticated-non-waiting-export-returns-a-handle
  (t/async done
    (let [resource {:id (uuid/next)
                    :path "/private/export.png"
                    :filename "export.png"}
          handler  (handlers/create-handler
                    (fn [_] (p/resolved (uuid/next)))
                    (fn [_ _]
                      (p/resolved {:resource resource
                                   :pending (p/resolved {:uri "http://localhost/export.png"})})))
          exchange (request "valid-session" false)]
      (-> (handler exchange)
          (p/then (fn [response]
                    (t/is (= (dissoc resource :path) (:response/body response)))
                    (h/finish! done)))
          (p/catch (fn [error]
                     (t/is false (str "handler test failed: " error))
                     (h/finish! done)))))))
