;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.logos-merge-fixtures
  "Deterministic, reusable native fixtures for Logos component and token merge
  regression tests (P0-018B1-QA1).

  All fixtures use native Penpot/Logos file structures, `cts/setup-shape`,
  `ctob` token constructors, and standard `update-file` change records."
  (:require
   [app.binfile.common :as bfc]
   [app.common.features :as cfeat]
   [app.common.types.shape :as cts]
   [app.common.types.tokens-lib :as ctob]
   [app.common.uuid :as uuid]
   [app.db :as db]
   [app.rpc :as-alias rpc]
   [backend-tests.helpers :as th]
   [cuerdas.core :as str]))

;; ---------------------------------------------------------------------------
;; Database & file inspection helpers
;; ---------------------------------------------------------------------------

(def qa-database-name-pattern
  "Strict naming convention required before destructive QA table truncation."
  #"^penpot_[a-z0-9_]*qa[0-9]+$")

(defn parse-db-name-from-uri
  "Extract the database name from a PostgreSQL JDBC/libpq URI without falling
  back to defaults."
  [uri]
  (when-not (str/blank? uri)
    (when-let [[_ db-name] (re-matches #"^[^/]+//[^/]+/([^?/#]+)(?:\?.*)?$"
                                       (str/trim uri))]
      db-name)))

(defn env-var
  [k]
  (System/getenv k))

(defn current-database-name
  [conn]
  (:db-name (db/exec-one! conn ["SELECT current_database() AS db_name"])))

(defn assert-safe-qa-reset!
  "Fail closed unless `current-db` and `configured-uri` unambiguously identify
  an authorized dedicated QA database. Never relies on internal server port."
  [{:keys [current-db configured-uri authorized?]}]
  (when-not (true? authorized?)
    (throw (ex-info "Destructive QA database reset requires explicit authorization"
                    {:code :qa-reset-unauthorized})))
  (let [uri-db (parse-db-name-from-uri configured-uri)]
    (when (str/blank? uri-db)
      (throw (ex-info "PENPOT_TEST_DATABASE_URI must name an explicit database"
                      {:code :qa-reset-missing-db-uri})))
    (when (or (str/blank? current-db)
              (not (re-matches qa-database-name-pattern current-db)))
      (throw (ex-info "Refusing destructive reset on non-QA database"
                      {:code       :qa-reset-unsafe-database
                       :current-db current-db})))
    (when (not= current-db uri-db)
      (throw (ex-info "Refusing destructive reset: connected DB does not match PENPOT_TEST_DATABASE_URI"
                      {:code       :qa-reset-db-mismatch
                       :current-db current-db
                       :uri-db     uri-db}))))
  true)

(defn verify-qa-reset-allowed!
  [conn]
  (when-not (= "true" (env-var "PENPOT_TEST_DATABASE_DISPOSABLE"))
    (throw (ex-info "QA reset requires explicit disposable test database authorization"
                    {:code :qa-reset-disposable-database-not-authorized})))
  (assert-safe-qa-reset!
   {:current-db     (current-database-name conn)
    :configured-uri (env-var "PENPOT_TEST_DATABASE_URI")
    :authorized?    (= "true" (env-var "PENPOT_QA_ALLOW_DESTRUCTIVE_RESET"))}))

(defn reset-database
  [next]
  (db/transact! th/*pool*
                (fn [conn]
                  (verify-qa-reset-allowed! conn)
                  (db/exec-one! conn ["SET LOCAL rules.deletion_protection TO off"])
                  (db/exec! conn ["DO $$ DECLARE t text; BEGIN
                                     FOR t IN SELECT table_name
                                                FROM information_schema.tables
                                               WHERE table_schema = 'public'
                                                 AND table_name <> 'migrations'
                                     LOOP EXECUTE format('TRUNCATE TABLE %I CASCADE', t);
                                     END LOOP; END $$;"])))
  (next))

(defn exec!
  [sql & params]
  (db/exec! th/*pool* (into [sql] params)))

(defn exec-one!
  [sql & params]
  (db/exec-one! th/*pool* (into [sql] params)))

(defn file-data
  [file-id]
  (:data (bfc/get-file th/*system* file-id :migrate? false :realize? true)))

(defn default-page-id
  [file-id]
  (-> (file-data file-id) :pages first))

(defn file-revn
  [file-id]
  (:revn (exec-one! "SELECT revn FROM file WHERE id = ?" file-id)))

(defn file-snapshot
  "Capture revision and library/page content of `file-id` for invariant checks."
  [file-id]
  (let [data (file-data file-id)]
    {:revn         (file-revn file-id)
     :colors       (:colors data)
     :typographies (:typographies data)
     :components   (:components data)
     :tokens-lib   (:tokens-lib data)
     :pages-index  (:pages-index data)}))

(defn component-of
  [file-id comp-id]
  (get-in (file-data file-id) [:components comp-id]))

(defn object-in
  [file-id page-id object-id]
  (get-in (file-data file-id) [:pages-index page-id :objects object-id]))

(defn component-subtree-intact?
  "Reusable structural integrity oracle for a merged Component on `file-id`.
  Verifies the component record exists, its `:main-instance-id` matches
  `root-id`, the root shape on `:main-instance-page` carries `:main-instance true`,
  `:component-root true`, `:component-id comp-id`, and `:component-file file-id`,
  and every expected `parent-id -> children-ids` edge in `expected-edges`
  exists in page `:objects` with matching `:parent-id` and `:shapes`."
  [file-id comp-id root-id expected-edges]
  (let [data    (file-data file-id)
        comp    (get-in data [:components comp-id])
        page-id (:main-instance-page comp)
        objects (get-in data [:pages-index page-id :objects])
        root    (get objects root-id)]
    (boolean
     (and (some? comp)
          (not (:deleted comp))
          (= root-id (:main-instance-id comp))
          (some? root)
          (true? (:main-instance root))
          (true? (:component-root root))
          (= comp-id (:component-id root))
          (= file-id (:component-file root))
          (every? (fn [[parent-id child-ids]]
                    (let [parent (get objects parent-id)]
                      (and (some? parent)
                           (= (vec child-ids) (:shapes parent))
                           (every? (fn [cid]
                                     (= parent-id (get-in objects [cid :parent-id])))
                                   child-ids))))
                  expected-edges)))))

(defn ledger-rows
  []
  (exec! "SELECT * FROM logos_branch_merge"))

(defn review-row
  [review-id]
  (exec-one! "SELECT * FROM logos_branch_review WHERE id = ?" review-id))

;; ---------------------------------------------------------------------------
;; Org / Project / Branch / Review RPC helpers
;; ---------------------------------------------------------------------------

(defn create-org-project!
  [owner]
  (let [team-id (:default-team-id owner)
        org     (:result (th/command! {::th/type :create-logos-organization
                                       ::rpc/profile-id (:id owner)
                                       :name (str "QA1 Org " (uuid/next))}))
        project (:result (th/command! {::th/type :create-logos-organization-project
                                       ::rpc/profile-id (:id owner)
                                       :organization-id (:id org)
                                       :team-id team-id
                                       :name (str "QA1 Project " (uuid/next))}))]
    {:org org :project project :team-id team-id}))

(defn grant-project!
  [project-id profile-id role]
  (let [flags (case role
                "project-owner"  [true true true]
                "project-admin"  [false true true]
                "project-editor" [false false true])]
    (exec-one! "INSERT INTO project_profile_rel
                   (profile_id, project_id, is_owner, is_admin, can_edit)
                VALUES (?, ?, ?, ?, ?)"
               profile-id project-id (nth flags 0) (nth flags 1) (nth flags 2))))

(defn create-file!
  [profile project-id name]
  (th/create-file* 1 {:id         (uuid/next)
                      :profile-id (:id profile)
                      :project-id project-id
                      :name       name}))

(defn create-branch!
  [profile file-id name]
  (th/command! {::th/type :create-logos-branch
                ::rpc/profile-id (:id profile)
                :file-id file-id
                :name name}))

(defn update-file!
  [profile file-id changes]
  (let [{:keys [revn vern]} (exec-one! "SELECT revn, vern FROM file WHERE id = ?"
                                       file-id)]
    (th/command! {::th/type :update-file
                  ::rpc/profile-id (:id profile)
                  :id file-id
                  :session-id (uuid/next)
                  :revn revn
                  :vern vern
                  :features cfeat/supported-features
                  :changes changes})))

(defn preview!
  [profile source-branch-id target-branch-id]
  (th/command! {::th/type :get-logos-branch-merge-preview
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(defn create-review!
  [profile source-branch-id target-branch-id]
  (th/command! {::th/type :create-logos-branch-review
                ::rpc/profile-id (:id profile)
                :source-branch-id source-branch-id
                :target-branch-id target-branch-id}))

(defn assign-reviewer!
  [profile review-id email]
  (th/command! {::th/type :assign-logos-branch-review-reviewer
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :email email}))

(defn approve!
  [profile review-id generation]
  (th/command! {::th/type :approve-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn execute-merge!
  [profile review-id generation]
  (th/command! {::th/type :merge-approved-logos-branch-review
                ::rpc/profile-id (:id profile)
                :review-id review-id
                :generation generation}))

(defn approved-review!
  "Create, assign reviewer, and approve a branch -> Main review."
  [{:keys [owner reviewer branch file]}]
  (let [review   (:result (create-review! owner (:id branch) (:id file)))
        _        (assign-reviewer! owner (:id review) (:email reviewer))
        approved (:result (approve! reviewer (:id review) (:generation review)))]
    {:review   review
     :approved approved}))

(defn fixture
  "Create an Organization Project with a protected Main, one branch, owner,
  and an independent reviewer. When `prepare` is provided, it runs against Main
  before the branch lineage is created."
  ([] (fixture nil))
  ([prepare]
   (let [owner    (th/create-profile* 1 {:is-active true})
         reviewer (th/create-profile* 2 {:is-active true})
         {:keys [org project team-id]} (create-org-project! owner)
         file     (create-file! owner (:id project) "main")
         _        (when prepare (prepare owner file))
         branch   (:result (create-branch! owner (:id file) "feature"))]
     (grant-project! (:id project) (:id reviewer) "project-owner")
     {:owner owner :reviewer reviewer :org org :project project
      :team-id team-id :file file :branch branch})))

;; ---------------------------------------------------------------------------
;; Native Color & Typography builders
;; ---------------------------------------------------------------------------

(defn make-color
  [id name hex]
  {:id id :name name :color hex})

(defn make-typography
  [id name]
  {:id              id
   :name            name
   :font-id         "sourcesanspro"
   :font-family     "sourcesanspro"
   :font-variant-id "regular"
   :font-size       "14"
   :font-weight     "480"
   :font-style      "normal"
   :line-height     "1.2"
   :letter-spacing  "0"
   :text-transform  "none"})

;; ---------------------------------------------------------------------------
;; Native Component fixtures
;; ---------------------------------------------------------------------------

(defn setup-component-root-frame
  "Build a valid native main-instance root frame shape."
  [id name]
  (assoc (cts/setup-shape {:id        id
                           :type      :frame
                           :name      name
                           :frame-id  uuid/zero
                           :parent-id uuid/zero
                           :x         0
                           :y         0
                           :width     100
                           :height    100
                           :shapes    []})
         :main-instance true
         :component-root true))

(defn basic-component-changes
  "Native changes to add a valid basic Component with its root shape."
  [file-id page-id comp-id root-id comp-name]
  [{:type      :add-obj
    :page-id   page-id
    :id        root-id
    :frame-id  uuid/zero
    :parent-id uuid/zero
    :obj       (setup-component-root-frame root-id comp-name)}
   {:type               :add-component
    :id                 comp-id
    :name               comp-name
    :path               ""
    :main-instance-id   root-id
    :main-instance-page page-id}
   {:type       :mod-obj
    :id         root-id
    :page-id    page-id
    :operations [{:type :set :attr :component-root :val true}
                 {:type :set :attr :main-instance :val true}
                 {:type :set :attr :component-id :val comp-id}
                 {:type :set :attr :component-file :val file-id}
                 {:type :set :attr :name :val comp-name}]}])

(defn nested-component-changes
  "Native changes to add a valid Component containing nested shapes
  (root frame -> child container frame -> grandchild rect)."
  [file-id page-id comp-id root-id child-frame-id grandchild-id comp-name]
  (let [child-frame (cts/setup-shape {:id        child-frame-id
                                      :type      :frame
                                      :name      "Container"
                                      :x         8
                                      :y         8
                                      :width     84
                                      :height    84
                                      :frame-id  root-id
                                      :parent-id root-id
                                      :shapes    []})
        grandchild  (cts/setup-shape {:id        grandchild-id
                                      :type      :rect
                                      :name      "Badge"
                                      :x         16
                                      :y         16
                                      :width     24
                                      :height    24
                                      :frame-id  child-frame-id
                                      :parent-id child-frame-id})]
    (into (basic-component-changes file-id page-id comp-id root-id comp-name)
          [{:type      :add-obj
            :page-id   page-id
            :id        child-frame-id
            :frame-id  root-id
            :parent-id root-id
            :obj       child-frame}
           {:type      :add-obj
            :page-id   page-id
            :id        grandchild-id
            :frame-id  child-frame-id
            :parent-id child-frame-id
            :obj       grandchild}])))

(defn missing-root-component-changes
  "Native changes producing a Component whose required main-instance root
  shape is missing from the page (triggers C2 hazard)."
  [file-id page-id comp-id root-id comp-name]
  (conj (basic-component-changes file-id page-id comp-id root-id comp-name)
        {:type           :del-obj
         :page-id        page-id
         :id             root-id
         :ignore-touched true}))

(defn invalid-ref-component-changes
  "Native changes producing a Component containing a child shape with a
  dangling `:shape-ref` pointing to `dangling-ref-id` (triggers C5 hazard)."
  [file-id page-id comp-id root-id child-id dangling-ref-id comp-name]
  (let [bad-child (assoc (cts/setup-shape {:id        child-id
                                           :type      :rect
                                           :name      "DanglingRefChild"
                                           :x         4
                                           :y         4
                                           :width     20
                                           :height    20
                                           :frame-id  root-id
                                           :parent-id root-id})
                         :shape-ref dangling-ref-id)]
    (conj (basic-component-changes file-id page-id comp-id root-id comp-name)
          {:type      :add-obj
           :page-id   page-id
           :id        child-id
           :frame-id  root-id
           :parent-id root-id
           :obj       bad-child})))

;; ---------------------------------------------------------------------------
;; Native Design Token fixtures
;; ---------------------------------------------------------------------------

(defn make-valid-token-set
  [set-id set-name]
  (ctob/make-token-set :id set-id :name set-name))

(defn make-valid-token
  ([token-id name type value]
   (ctob/make-token :id token-id :name name :type type :value value))
  ([token-id]
   (make-valid-token token-id "color.primary.base" :color "#112233")))

(defn make-alias-token
  ([token-id name target-name]
   (ctob/make-token :id token-id
                    :name name
                    :type :color
                    :value (str "{" target-name "}")))
  ([token-id]
   (make-alias-token token-id "color.primary.alias" "color.primary.base")))

(defn make-missing-target-token
  [token-id]
  (ctob/make-token :id token-id
                   :name "color.broken.alias"
                   :type :color
                   :value "{color.missing.target}"))

(defn make-invalid-membership-theme
  [theme-id]
  (ctob/make-token-theme :id theme-id
                         :name "broken-theme"
                         :group "brand"
                         :sets #{"nonexistent-set"}))

(defn valid-token-changes
  "Native part-level changes adding a valid TokenSet and a valid Token."
  [set-id token-id]
  (let [set-attrs {:id set-id :name "core" :description ""}
        _         (ctob/make-token-set set-attrs)
        token     (make-valid-token token-id)]
    [{:type  :set-token-set
      :id    set-id
      :attrs set-attrs}
     {:type     :set-token
      :set-id   set-id
      :token-id token-id
      :attrs    (into {} token)}]))

(defn alias-token-changes
  "Native part-level changes adding a valid TokenSet, a base Token, and an
  alias Token referencing `{color.primary.base}`."
  [set-id base-token-id alias-token-id]
  (let [set-attrs {:id set-id :name "semantic" :description ""}
        _         (ctob/make-token-set set-attrs)
        base-tok  (make-valid-token base-token-id)
        alias-tok (make-alias-token alias-token-id)]
    [{:type  :set-token-set
      :id    set-id
      :attrs set-attrs}
     {:type     :set-token
      :set-id   set-id
      :token-id base-token-id
      :attrs    (into {} base-tok)}
     {:type     :set-token
      :set-id   set-id
      :token-id alias-token-id
      :attrs    (into {} alias-tok)}]))

(defn missing-target-token-changes
  "Native part-level changes adding a Token referencing a missing target."
  [set-id token-id]
  (let [set-attrs {:id set-id :name "broken-refs" :description ""}
        _         (ctob/make-token-set set-attrs)
        bad-tok   (make-missing-target-token token-id)]
    [{:type  :set-token-set
      :id    set-id
      :attrs set-attrs}
     {:type     :set-token
      :set-id   set-id
      :token-id token-id
      :attrs    (into {} bad-tok)}]))

(defn invalid-theme-membership-changes
  "Native part-level changes adding a TokenTheme referencing a missing set."
  [theme-id]
  (let [theme-attrs {:id          theme-id
                     :name        "broken-theme"
                     :group       "brand"
                     :description ""
                     :is-source   false
                     :external-id (str theme-id)
                     :sets        #{"nonexistent-set"}}
        _           (ctob/make-token-theme theme-attrs)]
    [{:type  :set-token-theme
      :id    theme-id
      :attrs theme-attrs}]))
