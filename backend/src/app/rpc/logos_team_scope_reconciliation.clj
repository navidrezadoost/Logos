;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.

(ns app.rpc.logos-team-scope-reconciliation
  "Read-only reconciliation of local Team grants and Nitrate organization scope."
  (:require
   [app.common.exceptions :as ex]
   [app.common.logging :as l]
   [app.db :as db]
   [app.nitrate :as nitrate]
   [app.rpc :as-alias rpc]))

(def ^:private default-limit 1000)
(def ^:private classifications #{:match :mismatch :unknown :error})

(defn- normalize-limit
  [limit]
  (cond
    (nil? limit) default-limit
    (not (integer? limit))
    (ex/raise :type :validation
              :code :invalid-reconciliation-limit
              :hint "limit must be an integer between 1 and 1000")
    (<= limit 0)
    (ex/raise :type :validation
              :code :invalid-reconciliation-limit
              :hint "limit must be an integer between 1 and 1000")
    (> limit default-limit)
    (ex/raise :type :validation
              :code :invalid-reconciliation-limit
              :hint "limit must be an integer between 1 and 1000")
    :else limit))

(def ^:private sql:active-grants
  "SELECT g.id AS grant_id,
          g.project_id,
          g.organization_id AS project_organization_id,
          CASE WHEN p.id IS NULL THEN 'missing'
               WHEN p.deleted_at IS NULL THEN 'active'
               ELSE 'deleted' END AS project_state,
          CASE WHEN o.id IS NULL THEN NULL ELSE o.status END
            AS organization_status,
          g.team_id,
          CASE WHEN t.id IS NULL THEN 'missing'
               WHEN t.deleted_at IS NULL THEN 'active'
               ELSE 'deleted' END AS team_state,
          g.status AS grant_status
     FROM logos_project_team_grant AS g
     LEFT JOIN project AS p
       ON (p.id = g.project_id AND p.organization_id = g.organization_id)
     LEFT JOIN logos_organization AS o ON (o.id = g.organization_id)
     LEFT JOIN team AS t ON (t.id = g.team_id)
    WHERE g.status = 'active'
    ORDER BY g.project_id, g.team_id, g.id
    LIMIT ?")

(def ^:private sql:active-grant-by-project
  "SELECT g.id AS grant_id,
          g.project_id,
          g.organization_id AS project_organization_id,
          CASE WHEN p.id IS NULL THEN 'missing'
               WHEN p.deleted_at IS NULL THEN 'active'
               ELSE 'deleted' END AS project_state,
          CASE WHEN o.id IS NULL THEN NULL ELSE o.status END
            AS organization_status,
          g.team_id,
          CASE WHEN t.id IS NULL THEN 'missing'
               WHEN t.deleted_at IS NULL THEN 'active'
               ELSE 'deleted' END AS team_state,
          g.status AS grant_status
     FROM logos_project_team_grant AS g
     LEFT JOIN project AS p
       ON (p.id = g.project_id AND p.organization_id = g.organization_id)
     LEFT JOIN logos_organization AS o ON (o.id = g.organization_id)
     LEFT JOIN team AS t ON (t.id = g.team_id)
    WHERE g.status = 'active'
      AND g.project_id = ?
    ORDER BY g.project_id, g.team_id, g.id
    LIMIT ?")

(defn get-active-grants
  "Read active grants and lifecycle states with a bounded lookahead.

  The result contains at most `limit` rows and records whether the extra
  lookahead row existed."
  [cfg {:keys [project-id limit]}]
  (let [limit (normalize-limit limit)
        sql (if project-id sql:active-grant-by-project sql:active-grants)
        params (if project-id [sql project-id (inc limit)] [sql (inc limit)])
        rows (db/exec! cfg params)]
    {:rows (take limit rows)
     :truncated? (> (count rows) limit)}))

(defn get-nitrate-scopes
  "Read Team organization scope through the existing Nitrate client.

  The result distinguishes a service failure from a successful response that
  omitted a Team. Malformed entries are retained as typed per-Team errors."
  [cfg profile-id team-ids]
  (try
    {:status :ok
     :scopes
     (into {}
           (map (fn [team]
                  (let [team-id (:id team)
                        organization (:organization team)]
                    [team-id
                     (if (and team-id (map? organization) (:id organization))
                       {:status :ok
                        :organization-id (:id organization)
                        :organization-status (:status organization)}
                       {:status :error
                        :reason :nitrate-scope-invalid})])))
           (nitrate/call cfg :get-teams-organizations
                         {::rpc/profile-id profile-id
                          :team-ids (vec team-ids)}))}
    (catch Exception cause
      (l/warn :hint "unable to read Nitrate Team scope for reconciliation"
              :cause cause)
      {:status :error :reason :nitrate-unavailable})))

(defn- classify
  [row nitrate-result]
  (let [scope (get-in nitrate-result [:scopes (:team-id row)])]
    (cond
      (= "missing" (:project-state row))
      {:classification :error :reason :project-missing}

      (= "deleted" (:project-state row))
      {:classification :unknown :reason :project-not-active}

      (nil? (:organization-status row))
      {:classification :error :reason :project-organization-missing}

      (not= "active" (:organization-status row))
      {:classification :unknown :reason :project-organization-not-active}

      (= "missing" (:team-state row))
      {:classification :error :reason :team-missing}

      (= "deleted" (:team-state row))
      {:classification :unknown :reason :team-not-active}

      (= :error (:status nitrate-result))
      {:classification :unknown :reason (:reason nitrate-result)}

      (nil? scope)
      {:classification :unknown :reason :nitrate-team-scope-missing}

      (= :error (:status scope))
      {:classification :error :reason (:reason scope)}

      (not= "active" (:organization-status scope))
      {:classification :unknown :reason :nitrate-organization-not-active}

      (= (:project-organization-id row) (:organization-id scope))
      {:classification :match}

      :else
      {:classification :mismatch :reason :organization-id-differs})))

(defn reconcile
  "Classify bounded local grant rows against typed Nitrate scope data."
  ([rows nitrate-result]
   (reconcile rows nitrate-result {}))
  ([rows nitrate-result {:keys [limit truncated?] :as options}]
   (let [limit (normalize-limit limit)
         bounded (take limit rows)
         records (mapv (fn [row]
                         (merge (select-keys row [:grant-id :project-id :team-id
                                                  :project-organization-id
                                                  :project-state
                                                  :organization-status
                                                  :team-state])
                                (classify row nitrate-result)))
                       bounded)
         summary (frequencies (map :classification records))]
     {:summary (merge {:match 0 :mismatch 0 :unknown 0 :error 0}
                      (select-keys summary classifications))
      :records records
      :truncated? (boolean truncated?)})))

(defn get-report
  "Run an explicit, bounded read-only reconciliation report.

  This helper is not exposed as an RPC or HTTP endpoint. `profile-id` is used
  only by the existing Nitrate client for its read request."
  [cfg {:keys [profile-id] :as params}]
  (let [{:keys [rows truncated?]} (get-active-grants cfg params)
        team-ids (distinct (map :team-id rows))
        nitrate-result (if (seq team-ids)
                         (get-nitrate-scopes cfg profile-id team-ids)
                         {:status :ok :scopes {}})]
    (reconcile rows nitrate-result {:limit (or (:limit params) default-limit)
                                    :truncated? truncated?})))
