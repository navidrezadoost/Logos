;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.http.websocket
  "A penpot notification service for file cooperative edition."
  (:require
   [app.binfile.common :as bfc]
   [app.common.data.macros :as dm]
   [app.common.exceptions :as ex]
   [app.common.logging :as l]
   [app.common.pprint :as pp]
   [app.common.schema :as sm]
   [app.common.time :as ct]
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.http.session :as session]
   [app.metrics :as mtx]
   [app.msgbus :as mbus]
   [app.nitrate :as nitrate]
   [app.rpc.commands.files :as files]
   [app.rpc.commands.teams :as teams]
   [app.util.websocket :as ws]
   [integrant.core :as ig]
   [promesa.exec.csp :as sp]
   [yetti.websocket :as yws]))

(def recv-labels
  (into-array String ["recv"]))

(def send-labels
  (into-array String ["send"]))

;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;
;; WEBSOCKET HOOKS
;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;

(def state (atom {}))

(defn- valid-connection-session?
  [cfg wsp]
  (and (uuid? (::authenticated-session-id wsp))
       (uuid? (::profile-id wsp))
       (session/valid-session? (::session/manager cfg)
                               (::authenticated-session-id wsp)
                               (::profile-id wsp))))

(defn- close-invalid-session!
  [wsp]
  (when-let [close-ch (::ws/close-ch wsp)]
    (let [[previous _] (swap-vals! (::ws/state wsp)
                                   assoc
                                   ::invalid-session
                                   true)]
      (when-not (::invalid-session previous)
        (sp/put! close-ch [4401 "session no longer valid"])))))

(defn- close-subscription!
  [cfg wsp subscription-key subscription]
  (let [state (::ws/state wsp)
        ch    (:channel subscription)]
    (when ch
      (try
        (try
          (sp/close! ch)
          (catch Throwable cause
            (l/warn :hint "unable to close revoked websocket subscription channel"
                    :subscription subscription-key
                    :cause cause)))
        (try
          (mbus/purge! (::mbus/msgbus cfg) [ch])
          (catch Throwable cause
            (l/warn :hint "unable to purge revoked websocket subscription"
                    :subscription subscription-key
                    :cause cause)))
        (finally
          (swap! state (fn [current]
                         (if (identical? subscription
                                         (get current subscription-key))
                           (dissoc current subscription-key)
                           current))))))))

(defn- mark-delivery
  [message scope]
  (with-meta message (assoc (meta message) ::delivery scope)))

(defn- delivery-authorization
  [cfg wsp message]
  (let [{:keys [type team-id file-id subscription]} (::delivery (meta message))
        profile-id (::profile-id wsp)
        subscription-key (case type
                           :team ::team-subscription
                           :file ::file-subscription
                           nil)]
    (if (and subscription-key
             (not (identical? subscription
                              (get @(::ws/state wsp) subscription-key))))
      :subscription-replaced
      (case type
        :team (cond
                (not (teams/has-read-permissions? cfg profile-id team-id))
                :team-denied

                (and (:file-id message)
                     (not (files/has-read-permissions?
                           cfg profile-id (:file-id message))))
                :file-denied

                :else :authorized)
        :file (if (files/has-read-permissions? cfg profile-id file-id)
                :authorized
                :file-denied)
        :authorized))))

;; REPL HELPERS

(defn repl-get-connections-for-file
  [file-id]
  (->> (vals @state)
       (filter #(= file-id (-> % ::ws/state deref ::file-subscription :file-id)))
       (map ::ws/id)))

(defn repl-get-connections-for-team
  [team-id]
  (->> (vals @state)
       (filter #(= team-id (-> % ::ws/state deref ::team-subscription :team-id)))
       (map ::ws/id)))

(defn repl-close-connection
  [id]
  (when-let [{:keys [::ws/close-ch] :as wsp} (get @state id)]
    (sp/put! close-ch [8899 "closed from server"])
    (sp/close! close-ch)))

(defn repl-get-connection-info
  [id]
  (when-let [wsp (get @state id)]
    (let [subs (some-> wsp ::ws/state deref)]
      {:id               id
       :created-at       (::created-at wsp)
       :profile-id       (::profile-id wsp)
       :session-id       (::session-id wsp)
       :user-agent       (::ws/user-agent wsp)
       :ip-addr          (::ws/remote-addr wsp)
       :last-activity-at (::ws/last-activity-at wsp)
       :subscribed-file  (-> subs ::file-subscription :file-id)
       :subscribed-team  (-> subs ::team-subscription :team-id)
       :subscribed-org   (-> subs ::team-subscription :organization-id)})))

(defn repl-print-connection-info
  [id]
  (some-> id repl-get-connection-info pp/pprint))

(defn repl-print-connection-info-for-file
  [file-id]
  (some->> (repl-get-connections-for-file file-id)
           (map repl-get-connection-info)
           (pp/pprint)))

;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;
;; WEBSOCKET HANDLER
;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;

(defmulti handle-message
  (fn [_ _ message]
    (:type message)))

(defmethod handle-message :open
  [{:keys [::mbus/msgbus] :as cfg} {:keys [::ws/id ::ws/output-ch ::ws/state ::profile-id ::session-id] :as wsp} _]
  (l/trace :fn "handle-message" :event "open" :conn-id id)
  (let [ch (sp/chan :buf (sp/dropping-buffer 16)
                    :xf  (remove #(= (:session-id %) session-id)))]

    ;; Subscribe to the profile channel and forward all messages to websocket output
    ;; channel (send them to the client).
    (swap! state assoc ::profile-subscription {:channel ch})

    ;; Session and subscription authorization are rechecked at the final send
    ;; boundary after any message has waited in the output queue.
    (sp/go-loop []
      (when-let [message (sp/take! ch)]
        (sp/put! output-ch (mark-delivery message {:type :profile}))
        (recur)))

    ;; Subscribe to the profile topic on msgbus/redis
    (mbus/sub! msgbus :topic profile-id :chan ch)

    ;; Subscribe to the system topic on msgbus/redis
    (mbus/sub! msgbus :topic (str uuid/zero) :chan ch)))

(defmethod handle-message :close
  [{:keys [::mbus/msgbus]} {:keys [::ws/id ::ws/state ::profile-id ::session-id]} _]
  (l/trace :fn "handle-message" :event "close" :conn-id id)
  (let [psub (::profile-subscription @state)
        fsub (::file-subscription @state)
        tsub (::team-subscription @state)
        msg  {:type :disconnect
              :profile-id profile-id
              :session-id session-id}]

    ;; Teardown must run even after the session has expired or been revoked.
    ;; Close each local channel before purging its message-bus subscription.
    (try
      (doseq [ch (keep :channel [psub tsub fsub])]
        (try
          (sp/close! ch)
          (catch Throwable cause
            (l/warn :hint "unable to close websocket subscription channel"
                    :conn-id id
                    :cause cause)))
        (try
          (mbus/purge! msgbus [ch])
          (catch Throwable cause
            (l/warn :hint "unable to purge websocket subscription"
                    :conn-id id
                    :cause cause))))

      (when-let [topic (:topic fsub)]
        (mbus/pub! msgbus :topic topic :message msg))
      (finally
        (reset! state {})))))

(defn- get-team-organization-id
  "Returns the id of the organization that owns `team-id`, or nil when
  the team has no organization or nitrate cannot be reached."
  [cfg team-id]
  (try
    (-> (nitrate/call cfg :get-team-organization {:team-id team-id})
        (dm/get-in [:organization :id]))
    (catch Throwable cause
      (l/warn :hint "unable to resolve team organization"
              :team-id team-id
              :cause cause)
      nil)))

(defmethod handle-message :subscribe-team
  [cfg {:keys [::ws/id ::ws/state ::ws/output-ch ::session-id ::profile-id] :as wsp} {:keys [team-id] :as params}]
  (l/trace :fn "handle-message" :event "subscribe-team" :team-id team-id :conn-id id)
  (teams/check-read-permissions! cfg profile-id team-id)
  (let [prev-subs       (get @state ::team-subscription)
        organization-id (get-team-organization-id cfg team-id)
        ;; Resolved server-side so a client only hears its readable team's org
        topics          (cond-> [team-id]
                          (some? organization-id)
                          (conj organization-id))
        channel         (sp/chan :buf (sp/dropping-buffer 64)
                                 :xf  (remove #(= (:session-id %) session-id)))
        subscription    {:team-id team-id
                         :organization-id organization-id
                         :channel channel
                         :topic team-id}]

    (swap! state assoc ::team-subscription subscription)

    ;; Team topics can carry `:library-change` messages derived from File
    ;; content. Team membership is not enough for Organization Projects, so
    ;; recheck any file-bearing message at the outbound boundary. Team and
    ;; Organization metadata messages without a file id keep their native
    ;; Team subscription behavior, but still require current Team membership.
    (sp/go-loop []
      (when-let [{:keys [file-id] :as message} (sp/take! channel)]
        (let [team-allowed? (try
                              (boolean (teams/has-read-permissions?
                                        cfg profile-id team-id))
                              (catch Throwable _ false))
              file-allowed? (or (nil? file-id)
                                (try
                                  (boolean (files/has-read-permissions?
                                            cfg profile-id file-id))
                                  (catch Throwable _ false)))]
          (cond
            (not team-allowed?)
            (close-subscription! cfg wsp ::team-subscription subscription)

            file-allowed?
            (do
              (sp/put! output-ch
                       (mark-delivery message {:type :team
                                               :team-id team-id
                                               :subscription subscription}))
              (recur))

            :else
            (recur)))))
    (mbus/sub! (::mbus/msgbus cfg) :topics topics :chan channel)

    ;; Close only the superseded subscription. A stale delivery from it cannot
    ;; remove the newer subscription now stored under the same state key.
    (when prev-subs
      (close-subscription! cfg wsp ::team-subscription prev-subs))))


(defmethod handle-message :subscribe-file
  [cfg {:keys [::ws/id ::ws/state ::ws/output-ch ::session-id ::profile-id] :as wsp} {:keys [file-id] :as params}]
  (l/trace :fn "handle-message" :event "subscribe-file" :file-id file-id :conn-id id)
  (bfc/check-file-exists cfg file-id)
  (files/check-read-permissions! cfg profile-id file-id)
  (let [psub (::file-subscription @state)
        fch  (sp/chan :buf (sp/dropping-buffer 64)
                      :xf  (remove #(= (:session-id %) session-id)))
        subscription {:file-id file-id :channel fch :topic file-id}]

    (swap! state assoc ::file-subscription subscription)

    ;; Close previous subscription if exists
    (when psub
      (close-subscription! cfg wsp ::file-subscription psub))

    ;; Check every delivery: a subscription created before a grant is revoked
    ;; cannot continue receiving file messages from the shared bus. The
    ;; queued-message send boundary checks again after output-channel delay.
    (sp/go-loop []
      (when-let [{:keys [type] :as message} (sp/take! fch)]
        (if (try
              (boolean (files/has-read-permissions? cfg profile-id file-id))
              (catch Throwable _ false))
          (do
            (sp/put! output-ch
                     (mark-delivery message {:type :file
                                             :file-id file-id
                                             :subscription subscription}))
            (when (or (= :join-file type)
                      (= :leave-file type)
                      (= :disconnect type))
              (let [message {:type :presence
                             :file-id file-id
                             :session-id session-id
                             :profile-id profile-id}]
                (mbus/pub! (::mbus/msgbus cfg)
                           :topic file-id
                           :message message)))
            (recur))
          (close-subscription! cfg wsp ::file-subscription subscription))))

    ;; Subscribe to file topic
    (mbus/sub! (::mbus/msgbus cfg) :topic file-id :chan fch)

    ;; Notifify the rest of participants of the new connection.
    (let [message {:type :join-file
                   :file-id file-id
                   :session-id session-id
                   :profile-id profile-id}]
      (mbus/pub! (::mbus/msgbus cfg) :topic file-id :message message))))

(defmethod handle-message :unsubscribe-file
  [{:keys [::mbus/msgbus] :as cfg}
   {:keys [::ws/id ::ws/state ::session-id ::profile-id] :as wsp}
   {:keys [file-id] :as params}]
  (l/trace :fn "handle-message" :event "unsubscribe-file" :file-id file-id :conn-id id)

  (let [subs    (::file-subscription @state)
        message {:type :leave-file
                 :file-id file-id
                 :session-id session-id
                 :profile-id profile-id}]

    (when (= (:file-id subs) file-id)
      (mbus/pub! msgbus :topic file-id :message message)
      (close-subscription! cfg wsp ::file-subscription subs))))

(defmethod handle-message :keepalive
  [_ _ _]
  (l/trace :fn "handle-message" :event :keepalive))

(defmethod handle-message :broadcast
  [{:keys [::mbus/msgbus]} {:keys [::ws/id ::session-id ::profile-id]} message]
  (l/trace :fn "handle-message" :event "broadcast" :conn-id id)
  (let [message (-> message
                    (assoc :subs-id profile-id)
                    (assoc :profile-id profile-id)
                    (assoc :session-id session-id))]
    (mbus/pub! msgbus :topic profile-id :message message)))

(defmethod handle-message :pointer-update
  [{:keys [::mbus/msgbus] :as cfg} {:keys [::ws/state ::session-id ::profile-id]} {:keys [file-id] :as message}]
  (when-let [subs (::file-subscription @state)]
    (when (and (= file-id (:file-id subs))
               (files/has-read-permissions? cfg profile-id file-id))
      (let [message (-> message
                        (assoc :subs-id file-id)
                        (assoc :profile-id profile-id)
                        (assoc :session-id session-id))]
        (mbus/pub! msgbus :topic file-id :message message)))))

(defmethod handle-message :default
  [_ {:keys [::ws/id]} message]
  (l/warn :hint "received unexpected message"
          :message message
          :conn-id id))

;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;
;; HTTP HANDLER
;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;

(defn- on-connect
  [{:keys [::mtx/metrics]} {:keys [::ws/id] :as wsp}]
  (let [created-at (ct/now)]
    (l/trace :fn "on-connect" :conn-id id)
    (swap! state assoc id wsp)
    (mtx/run! metrics
              :id :websocket-active-connections
              :inc 1)

    (assoc wsp ::ws/on-disconnect
           (fn []
             (l/trace :fn "on-disconnect" :conn-id id)
             (swap! state dissoc id)
             (mtx/run! metrics :id :websocket-active-connections :dec 1)
             (mtx/run! metrics
                       :id :websocket-session-timing
                       :val (/ (inst-ms (ct/diff created-at (ct/now))) 1000.0))))))

(defn- on-rcv-message
  [{:keys [::mtx/metrics ::profile-id ::session-id]} message]
  (mtx/run! metrics
            :id :websocket-messages-total
            :labels recv-labels
            :inc 1)
  (assoc message :profile-id profile-id :session-id session-id))

(defn- on-snd-message
  [{:keys [::mtx/metrics] :as cfg} wsp message]
  (if-not (valid-connection-session? cfg wsp)
    (do
      (close-invalid-session! wsp)
      ws/drop-message)
    (let [status (try
                   (delivery-authorization cfg wsp message)
                   (catch Throwable _ :authorization-error))]
      (if (= :authorized status)
        (do
          (mtx/run! metrics
                    :id :websocket-messages-total
                    :labels send-labels
                    :inc 1)
          (with-meta message nil))
        (do
          (let [{:keys [type subscription]} (::delivery (meta message))]
            ;; A file-bearing team event can be denied while the team
            ;; subscription remains valid. Drop only that event in that case.
            (when (or (= :file type)
                      (not= :file-denied status))
              (case type
                :team (close-subscription! cfg wsp ::team-subscription subscription)
                :file (close-subscription! cfg wsp ::file-subscription subscription)
                nil)))
          ws/drop-message)))))

(defn- http-handler
  [cfg {:keys [params ::session/profile-id ::session/session] :as request}]
  (let [session-id (some-> params :session-id uuid/parse*)]
    (when-not (uuid? session-id)
      (ex/raise :type :validation
                :code :missing-session-id
                :hint "missing or invalid session-id found"))

    (cond
      (or (not profile-id) (not (:id session)))
      (ex/raise :type :authentication
                :hint "authentication required")

      ;; WORKAROUND: we use the adapter specific predicate for
      ;; performance reasons; for now, the ring default impl for
      ;; `upgrade-request?` parses all requests headers before perform
      ;; any checking.
      (not (yws/upgrade-request? request))
      (ex/raise :type :validation
                :code :websocket-request-expected
                :hint "this endpoint only accepts websocket connections")

      :else
      (do
        (l/trace :hint "websocket request" :profile-id profile-id :session-id session-id)
        {::yws/listener (ws/listener request
                                     ::ws/on-rcv-message (partial on-rcv-message cfg)
                                     ::ws/on-snd-message (partial on-snd-message cfg)
                                     ::ws/on-connect (partial on-connect cfg)
                                     ::ws/handler (fn [wsp message]
                                                    (cond
                                                      (= :close (:type message))
                                                      (handle-message cfg wsp message)

                                                      (valid-connection-session? cfg wsp)
                                                      (handle-message cfg wsp message)

                                                      :else
                                                      (close-invalid-session! wsp)))
                                     ::profile-id profile-id
                                     ::session-id session-id
                                     ::authenticated-session-id (:id session))}))))


(def ^:private schema:routes-params
  [:map
   ::mbus/msgbus
   ::mtx/metrics
   ::db/pool
   ::session/manager])

(defmethod ig/assert-key ::routes
  [_ params]
  (assert (sm/valid? schema:routes-params params)))

(defmethod ig/init-key ::routes
  [_ cfg]
  ["/ws/notifications" {:middleware [[session/authz cfg]]
                        :handler (partial http-handler cfg)}])
