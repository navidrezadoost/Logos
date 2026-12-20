;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.

(ns app.rpc.logos-team-scope-reconciliation
  "Read-only reconciliation of local Team grants and Nitrate organization scope."
  (:require
   [app.common.logging :as l]
   [app.db :as db]
   [app.nitrate :as nitrate]
   [app.rpc :as-alias rpc]))

(def ^:private default-limit 1000)
(def ^:private classifications #{:match :mismatch :unknown :error})

(def ^:private sql:active-grants
  "SELECT g.id AS grant_id,
          g.project_id,
          g.organization_id AS project_organization_id,
          p.deleted_at AS project_deleted_at,
          CASE WHEN p.deleted_at IS NULL THEN 'active' ELSE 'deleted' END
            AS project_state,
          o.status AS organization_status,
          g.team_id,
          CASE WHEN t.deleted_at IS NULL THEN 'active' ELSE 'deleted' END
            AS team_state,
          g.status AS grant_status
     FROM logos_project_team_grant AS g
     JOIN project AS p
       ON (p.id = g.project_id AND p.organization_id = g.organization_id)
     JOIN logos_organization AS o ON (o.id = p.organization_id)
     JOIN team AS t ON (t.id = g.team_id)
    WHERE g.status = 'active'
    ORDER BY g.project_id, g.team_id, g.id
    LIMIT ?")

(def ^:private sql:active-grant-by-project
  "SELECT g.id AS grant_id,
          g.project_id,
          g.organization_id AS project_organization_id,
          p.deleted_at AS project_deleted_at,
          CASE WHEN p.deleted_at IS NULL THEN 'active' ELSE 'deleted' END
            AS project_state,
          o.status AS organization_status,
          g.team_id,
          CASE WHEN t.deleted_at IS NULL THEN 'active' ELSE 'deleted' END
            AS team_state,
          g.status AS grant_status
     FROM logos_project_team_grant AS g
     JOIN project AS p
       ON (p.id = g.project_id AND p.organization_id = g.organization_id)
     JOIN logos_organization AS o ON (o.id = p.organization_id)
     JOIN team AS t ON (t.id = g.team_id)
    WHERE g.status = 'active'
      AND g.project_id = ?
    ORDER BY g.project_id, g.team_id, g.id
    LIMIT ?")

(defn get-active-grants
  "Read active local grants and lifecycle states, bounded by `limit`."
  [cfg {:keys [project-id limit]}]
  (let [limit (min (max 1 (or limit default-limit)) default-limit)
        sql (if project-id sql:active-grant-by-project sql:active-grants)
        params (if project-id [sql project-id limit] [sql limit])]
    (db/exec! cfg params)))

(defn get-nitrate-scopes
  "Read Team organization scope through the existing Nitrate client."
  [cfg profile-id team-ids]
  (try
    (into {}
          (keep (fn [{:keys [id organization]}]
                  (when id
                    [id {:organization-id (:id organization)
                         :organization-status (:status organization)}])))
          (nitrate/call cfg :get-teams-organizations
                        {::rpc/profile-id profile-id
                         :team-ids (vec team-ids)}))
    (catch Exception cause
      (l/warn :hint "unable to read Nitrate Team scope for reconciliation"
              :cause cause)
      ::nitrate-error)))

(defn- classify
  [row scope]
  (cond
    (not= "active" (:grant-status row))
    {:classification :error :reason :local-grant-not-active}

    (not= "active" (:project-state row))
    {:classification :unknown :reason :project-not-active}

    (not= "active" (:organization-status row))
    {:classification :unknown :reason :project-organization-not-active}

    (not= "active" (:team-state row))
    {:classification :unknown :reason :team-not-active}

    (= ::nitrate-error scope)
    {:classification :unknown :reason :nitrate-unavailable}

    (nil? scope)
    {:classification :unknown :reason :nitrate-team-scope-missing}

    (nil? (:organization-id scope))
    {:classification :error :reason :nitrate-scope-invalid}

    (not= "active" (:organization-status scope))
    {:classification :unknown :reason :nitrate-organization-not-active}

    (= (:project-organization-id row) (:organization-id scope))
    {:classification :match}

    :else
    {:classification :mismatch :reason :organization-id-differs}))

(defn reconcile
  "Classify bounded local grant rows against a map of Nitrate Team scopes.

  The function is pure and accepts pre-fetched data so tests can model timeout,
  rejection, missing scope, and different-organization responses without
  pretending that a licensed Nitrate mutation occurred."
  ([rows nitrate-scopes]
   (reconcile rows nitrate-scopes {}))
  ([rows nitrate-scopes {:keys [limit] :or {limit default-limit}}]
   (let [bounded (take (min (max 1 limit) default-limit) rows)
         records (mapv (fn [row]
                         (merge (select-keys row [:grant-id :project-id :team-id
                                                  :project-organization-id
                                                  :project-state
                                                  :organization-status
                                                  :team-state])
                                (classify row (get nitrate-scopes (:team-id row)))))
                       bounded)
         summary (frequencies (map :classification records))]
     {:summary (merge {:match 0 :mismatch 0 :unknown 0 :error 0}
                      (select-keys summary classifications))
      :records records
      :truncated? (> (count rows) (count records))})))

(defn get-report
  "Run an explicit, bounded read-only reconciliation report.

  `profile-id` is used only by the existing Nitrate client for its read request;
  this function never writes to PostgreSQL or Nitrate."
  [cfg {:keys [profile-id limit] :as params}]
  (let [limit (min (max 1 (or limit default-limit)) default-limit)
        rows (get-active-grants cfg (assoc params :limit limit))
        team-ids (distinct (map :team-id rows))
        scopes (if (seq team-ids)
                 (get-nitrate-scopes cfg profile-id team-ids)
                 {})]
    (reconcile rows scopes {:limit limit})))
