;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.rpc.logos-project-roles)

;; Governance roles belong to the Organization authority layer and are not
;; assignable Project grant roles. Issue #151 owns their content visibility.
(def governance-roles
  #{:organization-owner :organization-admin})

;; Roles describe a person's responsibility in one Project. Generic content
;; access does not grant workflow or Main-edit rights; those remain explicit
;; policy decisions.
(def role-capabilities
  {:project-owner #{:project-manage :content-read :content-edit}
   :head-of-design #{:content-read}
   :ux-ui-designer #{:content-read :content-edit :review-request}
   :developer #{:content-read :content-edit}
   :ux-researcher #{:content-read}
   :project-viewer #{:content-read}})

;; Project Owner is direct-person only. Team-grant precedence is an
;; engineering proposal: Head of Design, UX/UI Designer, Developer, UX
;; Researcher, then Project Viewer. The contract requires determinism but does
;; not order these roles; review this choice before enabling Team grants.
(def role-priority
  [:head-of-design
   :ux-ui-designer
   :developer
   :ux-researcher
   :project-viewer])

(def ^:private priority-index
  (zipmap role-priority (range)))

(defn valid-role?
  [role]
  (contains? role-capabilities role))

(defn- normalize-role
  [role]
  (cond
    (keyword? role) role
    (string? role)  (keyword role)
    :else           nil))

(defn- active-grant?
  [grant]
  (and (map? grant)
       (= "active" (:status grant))
       (valid-role? (normalize-role (:role grant)))))

(defn select-team-grant
  "Select one eligible Team grant, independent of database row order.

  Each active candidate must carry :team-id, :role, and an active status.
  Invalid, revoked, or inactive rows are ignored. Role priority wins first;
  stable Team ID order breaks ties."
  [grants]
  (->> grants
       (keep (fn [grant]
               (let [role (normalize-role (:role grant))]
                 (when (and (active-grant? grant)
                            (contains? priority-index role)
                            (:team-id grant))
                   (assoc grant :role role)))))
       (sort-by (juxt #(get priority-index (:role %) Long/MAX_VALUE)
                      #(str (:team-id %))))
       first))

(defn resolve-role
  "Resolve a validated direct grant before validated Team grants.

  The caller must verify authentication, resource state, grant revocation,
  active membership, and Organization scope before passing grants here. This
  pure function never infers access from Organization or Team membership."
  [{:keys [direct-grant team-grants]}]
  (cond
    (active-grant? direct-grant)
    (assoc direct-grant
           :role (normalize-role (:role direct-grant))
           :source :direct)

    :else
    (some-> (select-team-grant team-grants)
            (assoc :source :team-grant))))

(defn capabilities
  [role]
  (get role-capabilities role #{}))
