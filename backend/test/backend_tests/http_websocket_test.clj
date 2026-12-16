;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS INC Sucursal en España SL

(ns backend-tests.http-websocket-test
  (:require
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.http.session :as session]
   [app.http.websocket :as ws]
   [app.msgbus :as mbus]
   [app.nitrate :as nitrate]
   [app.rpc :as-alias rpc]
   [app.rpc.commands.files :as files]
   [app.rpc.commands.teams :as teams]
   [app.util.websocket :as util-ws]
   [backend-tests.helpers :as th]
   [clojure.test :as t]
   [promesa.exec.csp :as sp]))

(t/use-fixtures :once th/state-init)
(t/use-fixtures :each th/database-reset)

(defn make-wsp
  [profile-id state output-ch]
  {::util-ws/id (uuid/next)
   ::util-ws/state state
   ::util-ws/output-ch output-ch
   ::ws/authenticated-session-id (uuid/next)
   ::ws/profile-id profile-id
   ::ws/session-id (uuid/next)})

(t/deftest websocket-session-context-fails-closed
  (let [valid-session? (var-get (ns-resolve 'app.http.websocket
                                            'valid-connection-session?))]
    (t/is (false? (valid-session? {} {::ws/profile-id (uuid/next)}))
          "missing authenticated session identity is rejected")))

(t/deftest queued-profile-event-is-dropped-after-session-revocation
  (let [send-message (var-get (ns-resolve 'app.http.websocket 'on-snd-message))
        mark-delivery (var-get (ns-resolve 'app.http.websocket 'mark-delivery))
        close-ch     (sp/chan :buf 1)
        wsp          {::util-ws/close-ch close-ch
                      ::util-ws/state (atom {})
                      ::ws/profile-id (uuid/next)
                      ::ws/authenticated-session-id (uuid/next)}]
    (with-redefs [session/valid-session? (constantly false)]
      (t/is (identical? util-ws/drop-message
                        (send-message {::session/manager ::test-manager}
                                      wsp
                                      (mark-delivery {:type :profile-notification}
                                                     {:type :profile})))
            "a queued profile event is rejected at send time")
      (t/is (= [4401 "session no longer valid"]
               (sp/take! close-ch 1000 ::timeout))
            "invalidating a queued profile event requests connection teardown"))))

(t/deftest queued-team-event-is-dropped-after-membership-revocation
  (let [send-message (var-get (ns-resolve 'app.http.websocket 'on-snd-message))
        mark-delivery (var-get (ns-resolve 'app.http.websocket 'mark-delivery))
        team-id      (uuid/next)
        team-ch      (sp/chan)
        subscription {:team-id team-id :channel team-ch}
        state        (atom {::ws/team-subscription subscription})
        wsp          {::util-ws/state state
                      ::ws/profile-id (uuid/next)
                      ::ws/authenticated-session-id (uuid/next)}]
    (with-redefs [session/valid-session? (constantly true)
                  teams/has-read-permissions? (constantly false)
                  mbus/purge! (fn [_ _] nil)]
      (t/is (identical? util-ws/drop-message
                        (send-message {::session/manager ::test-manager
                                       ::mbus/msgbus ::test-msgbus}
                                      wsp
                                      (mark-delivery {:type :team-change}
                                                     {:type :team
                                                      :team-id team-id
                                                      :subscription subscription})))
            "queued team events are rechecked after access is revoked")
      (t/is (nil? (::ws/team-subscription @state))
            "the revoked team subscription is removed")
      (t/is (nil? (sp/take! team-ch 10 ::timeout))
            "the revoked team channel is closed"))))

(t/deftest queued-file-event-is-dropped-after-access-revocation
  (let [send-message (var-get (ns-resolve 'app.http.websocket 'on-snd-message))
        mark-delivery (var-get (ns-resolve 'app.http.websocket 'mark-delivery))
        file-id      (uuid/next)
        file-ch      (sp/chan)
        subscription {:file-id file-id :channel file-ch}
        state        (atom {::ws/file-subscription subscription})
        wsp          {::util-ws/state state
                      ::ws/profile-id (uuid/next)
                      ::ws/authenticated-session-id (uuid/next)}]
    (with-redefs [session/valid-session? (constantly true)
                  files/has-read-permissions? (constantly false)
                  mbus/purge! (fn [_ _] nil)]
      (t/is (identical? util-ws/drop-message
                        (send-message {::session/manager ::test-manager
                                       ::mbus/msgbus ::test-msgbus}
                                      wsp
                                      (mark-delivery {:type :file-change
                                                      :file-id file-id}
                                                     {:type :file
                                                      :file-id file-id
                                                      :subscription subscription})))
            "queued file events are rechecked after access is revoked")
      (t/is (nil? (::ws/file-subscription @state))
            "the revoked file subscription is removed")
      (t/is (nil? (sp/take! file-ch 10 ::timeout))
            "the revoked file channel is closed"))))


(t/deftest stale-denied-team-delivery-only-closes-originating-subscription
  (let [send-message (var-get (ns-resolve 'app.http.websocket 'on-snd-message))
        old-channel  (sp/chan)
        new-channel  (sp/chan)
        old-sub      {:team-id (uuid/next) :channel old-channel}
        new-sub      {:team-id (uuid/next) :channel new-channel}
        profile-id   (uuid/next)
        state        (atom {::ws/team-subscription new-sub})
        wsp          {::util-ws/state state
                      ::ws/profile-id profile-id
                      ::ws/authenticated-session-id (uuid/next)}]
    (with-redefs [session/valid-session? (constantly true)
                  teams/has-read-permissions? (fn [_ profile team-id]
                                                (and (= profile-id profile)
                                                     (= (:team-id new-sub) team-id)))
                  mbus/purge! (fn [_ _] nil)]
      (t/is (teams/has-read-permissions? nil profile-id (:team-id new-sub))
            "the replacement subscription represents a currently authorized team")
      (t/is (identical? util-ws/drop-message
                        (send-message {::session/manager ::test-manager
                                       ::mbus/msgbus ::test-msgbus}
                                      wsp
                                      ((var-get (ns-resolve 'app.http.websocket 'mark-delivery))
                                       {:type :team-change}
                                       {:type :team
                                        :team-id (:team-id old-sub)
                                        :subscription old-sub})))
            "a stale denied delivery is dropped")
      (t/is (identical? new-sub (::ws/team-subscription @state))
            "the replacement subscription remains installed")
      (t/is (nil? (sp/take! old-channel 10 ::timeout))
            "the originating stale channel is closed")
      (t/is (= ::timeout (sp/take! new-channel 10 ::timeout))
            "the newer channel remains open"))))

(t/deftest denied-file-event-does-not-close-valid-team-subscription
  (let [send-message (var-get (ns-resolve 'app.http.websocket 'on-snd-message))
        mark-delivery (var-get (ns-resolve 'app.http.websocket 'mark-delivery))
        channel      (sp/chan)
        subscription {:team-id (uuid/next) :channel channel}
        state        (atom {::ws/team-subscription subscription})
        wsp          {::util-ws/state state
                      ::ws/profile-id (uuid/next)
                      ::ws/authenticated-session-id (uuid/next)}]
    (with-redefs [session/valid-session? (constantly true)
                  teams/has-read-permissions? (constantly true)
                  files/has-read-permissions? (constantly false)
                  mbus/purge! (fn [_ _] nil)]
      (t/is (identical? util-ws/drop-message
                        (send-message {::session/manager ::test-manager
                                       ::mbus/msgbus ::test-msgbus}
                                      wsp
                                      (mark-delivery {:type :library-change
                                                      :file-id (uuid/next)}
                                                     {:type :team
                                                      :team-id (:team-id subscription)
                                                      :subscription subscription})))
            "a file-bearing team event without file access is dropped")
      (t/is (identical? subscription (::ws/team-subscription @state))
            "valid team-level authorization keeps its subscription")
      (t/is (= ::timeout (sp/take! channel 10 ::timeout))
            "the still-authorized team channel remains open"))))

(t/deftest websocket-close-cleans-subscriptions-without-session-check
  (let [profile-ch (sp/chan)
        team-ch    (sp/chan)
        file-ch    (sp/chan)
        state      (atom {::ws/profile-subscription {:channel profile-ch}
                          ::ws/team-subscription {:channel team-ch}
                          ::ws/file-subscription {:channel file-ch
                                                  :topic :file-topic}})
        purged     (atom [])
        published  (atom [])
        wsp        {::util-ws/id (uuid/next)
                    ::util-ws/state state
                    ::ws/profile-id (uuid/next)
                    ::ws/session-id (uuid/next)
                    ::ws/authenticated-session-id (uuid/next)}]
    (with-redefs [mbus/purge! (fn [_ channels] (swap! purged into channels))
                  mbus/pub! (fn [& args] (swap! published conj args))]
      ((get-method ws/handle-message :close)
       {::mbus/msgbus ::test-msgbus}
       wsp
       {:type :close}))
    (t/is (= {} @state) "connection subscription state is cleared")
    (t/is (= #{profile-ch team-ch file-ch} (set @purged))
          "all three message-bus subscriptions are purged")
    (t/is (= 1 (count @published))
          "file disconnect presence is published")
    (t/is (every? nil? [(sp/take! profile-ch 10 ::timeout)
                        (sp/take! team-ch 10 ::timeout)
                        (sp/take! file-ch 10 ::timeout)])
          "all subscription channels are closed")))

(t/deftest unsubscribe-file-removes-subscription-state
  (let [file-id   (uuid/next)
        file-ch   (sp/chan)
        state     (atom {::ws/file-subscription {:file-id file-id
                                                 :channel file-ch
                                                 :topic file-id}})
        published (atom [])
        purged    (atom [])
        wsp       {::util-ws/id (uuid/next)
                   ::util-ws/state state
                   ::ws/profile-id (uuid/next)
                   ::ws/session-id (uuid/next)}]
    (with-redefs [mbus/pub! (fn [& args] (swap! published conj args))
                  mbus/purge! (fn [_ channels] (swap! purged into channels))]
      ((get-method ws/handle-message :unsubscribe-file)
       {::mbus/msgbus ::test-msgbus}
       wsp
       {:file-id file-id}))
    (t/is (nil? (::ws/file-subscription @state))
          "an unsubscribed file is removed from connection state")
    (t/is (= [file-ch] @purged)
          "the message-bus subscription is purged")
    (t/is (nil? (sp/take! file-ch 10 ::timeout))
          "the local file channel is closed")
    (t/is (= :leave-file (-> @published first last :type))
          "other participants receive the leave event")))

(t/deftest subscribe-file-permission-check
  (let [profile1 (th/create-profile* 1 {:is-active true})
        profile2 (th/create-profile* 2 {:is-active true})
        file     (th/create-file* 1 {:profile-id (:id profile1)
                                     :project-id (:default-project-id profile1)})
        cfg      th/*system*
        state    (atom {})
        output-ch (sp/chan :buf (sp/dropping-buffer 64))]

    (t/testing "rejects unauthorized user"
      (let [wsp (make-wsp (:id profile2) state output-ch)]
        (t/is (thrown-with-msg?
               clojure.lang.ExceptionInfo
               #"not found"
               ((get-method ws/handle-message :subscribe-file)
                cfg wsp {:file-id (:id file)})))))

    (t/testing "permission check passes for authorized user"
      (t/is (nil? (files/check-read-permissions! cfg (:id profile1) (:id file)))))))

(t/deftest subscribe-team-permission-check
  (let [profile1 (th/create-profile* 1 {:is-active true})
        profile2 (th/create-profile* 2 {:is-active true})
        team     (th/create-team* 1 {:profile-id (:id profile1)})
        cfg      th/*system*
        state    (atom {})
        output-ch (sp/chan :buf (sp/dropping-buffer 64))]

    (t/testing "rejects unauthorized user"
      (let [wsp (make-wsp (:id profile2) state output-ch)]
        (t/is (thrown-with-msg?
               clojure.lang.ExceptionInfo
               #"not found"
               ((get-method ws/handle-message :subscribe-team)
                cfg wsp {:team-id (:id team)})))))

    (t/testing "permission check passes for authorized user"
      (t/is (nil? (teams/check-read-permissions! cfg (:id profile1) (:id team)))))))

(defn- subscribed-topics
  "Runs :subscribe-team for `profile-id` on `team-id` with `nitrate-call`
  standing in for nitrate; returns the topics and the stored subscription."
  [profile-id team-id nitrate-call]
  (let [state     (atom {})
        output-ch (sp/chan :buf (sp/dropping-buffer 64))
        wsp       (make-wsp profile-id state output-ch)
        calls     (atom [])]
    (with-redefs [nitrate/call nitrate-call
                  mbus/sub!    (fn [_ & {:keys [topics]}]
                                 (swap! calls conj topics))]
      ((get-method ws/handle-message :subscribe-team)
       th/*system* wsp {:team-id team-id}))
    (some-> @state ::ws/team-subscription :channel sp/close!)
    {:topics @calls
     :subscription (::ws/team-subscription @state)}))

(t/deftest subscribe-team-subscribes-to-team-organization
  (let [profile (th/create-profile* 1 {:is-active true})
        team-id (:id (th/create-team* 1 {:profile-id (:id profile)}))
        org-id  (uuid/next)]

    (t/testing "adds the organization topic when the team has one"
      (let [{:keys [topics subscription]}
            (subscribed-topics (:id profile) team-id
                               (fn [_ method params]
                                 (when (= :get-team-organization method)
                                   {:id (:team-id params)
                                    :organization {:id org-id}})))]
        (t/is (= [[team-id org-id]] topics))
        (t/is (= org-id (:organization-id subscription)))))

    (t/testing "subscribes only to the team when it has no organization"
      (let [{:keys [topics subscription]}
            (subscribed-topics (:id profile) team-id (constantly nil))]
        (t/is (= [[team-id]] topics))
        (t/is (nil? (:organization-id subscription)))))

    (t/testing "subscribes to the team when nitrate fails"
      (let [{:keys [topics]}
            (subscribed-topics (:id profile) team-id
                               (fn [& _] (throw (ex-info "nitrate down" {}))))]
        (t/is (= [[team-id]] topics))))))

(t/deftest pointer-update-validates-file-id
  (let [profile  (th/create-profile* 1 {:is-active true})
        file     (th/create-file* 1 {:profile-id (:id profile)
                                     :project-id (:default-project-id profile)})
        cfg      th/*system*
        file-id  (:id file)
        sub-ch   (sp/chan :buf (sp/dropping-buffer 64))
        state    (atom {::ws/file-subscription {:file-id file-id
                                                :channel sub-ch
                                                :topic file-id}})
        output-ch (sp/chan :buf (sp/dropping-buffer 64))
        wsp      (make-wsp (:id profile) state output-ch)]

    (t/testing "skips publish when file-id does not match subscription"
      (let [wrong-msg {:type :pointer-update
                       :file-id (uuid/next)
                       :position {:x 10 :y 20}
                       :zoom 1.0}]
        (t/is (nil?
               ((get-method ws/handle-message :pointer-update)
                cfg wsp wrong-msg)))))

    (t/testing "does nothing when no file subscription exists"
      (let [empty-state (atom {})
            empty-wsp   (make-wsp (:id profile) empty-state output-ch)
            msg         {:type :pointer-update
                         :file-id file-id
                         :position {:x 10 :y 20}
                         :zoom 1.0}]
        (t/is (nil?
               ((get-method ws/handle-message :pointer-update)
                cfg empty-wsp msg)))))))
