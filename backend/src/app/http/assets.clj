;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns app.http.assets
  "Assets related handlers."
  (:require
   [app.common.data :as d]
   [app.common.exceptions :as ex]
   [app.common.time :as ct]
   [app.common.uri :as u]
   [app.config :as cf]
   [app.db :as db]
   [app.http.access-token :as actoken]
   [app.http.session :as session]
   [app.metrics :as mtx]
   [app.rpc.permissions :as perms]
   [app.storage :as sto]
   [integrant.core :as ig]
   [yetti.response :as yres])
  (:import
   java.io.InputStream
   java.io.OutputStream))

(def ^:private default-cache-max-age
  (ct/duration {:hours 24}))

(def ^:private default-signature-max-age
  (ct/duration {:hours 24 :minutes 15}))

;; Buckets that are legitimately public and do not require authentication.
;; These are used by public shared board viewing, profile photos in UI,
;; and embedded export/binfile flows.
(def ^:private public-buckets
  #{"file-media-object"
    "file-object-thumbnail"
    "team-font-variant"
    "file-data-fragment"
    "organization"})

(defn- public-bucket?
  [bucket]
  (or (contains? public-buckets bucket)
      ;; Dashboard file thumbnails become public when link previews
      ;; are enabled, so link preview crawlers can fetch them.
      (and (= "file-thumbnail" bucket)
           (contains? cf/flags :link-preview))))

(defn get-id
  [{:keys [path-params]}]
  (or (some-> path-params :id d/parse-uuid)
      (ex/raise :type :not-found
                :hint "object not found")))

(defn- get-share-id
  "Extract and validate the optional `share-id` query param. Returns a UUID
  or `nil` for missing/malformed values."
  [{:keys [query-params]}]
  (some-> query-params :share-id d/parse-uuid))

(defn- get-file-media-object
  [pool id]
  (db/get* pool :file-media-object {:id id} {::db/remove-deleted false}))

(defn- result-label
  "Map a response status to the outcome label. A nil or non-number
  status is an `error`: every serve path must set ::yres/status."
  [status]
  (cond
    (not (number? status))        "error"
    (< status 400)                "served"
    (contains? #{401 403} status) "unauthorized"
    (= status 404)                "not-found"
    :else                         "error"))

(defn- emit-asset!
  "Record an asset request. `route` is the handler route, `obj` the resolved
  storage object (or nil when it could not be resolved). Recording never fails."
  [cfg route obj status]
  (mtx/run! (::mtx/metrics cfg)
            :id :storage-asset-requests :inc 1
            :labels [route
                     (mtx/label (some-> obj :backend) "unknown")
                     (mtx/label (some-> obj meta :bucket) "unknown")
                     (result-label status)]))

(defn- serve-object-from-s3
  [{:keys [::sto/storage ::signature-max-age ::cache-max-age] :as cfg} obj]
  (let [sig-max-age (or signature-max-age default-signature-max-age)
        cch-max-age (or cache-max-age default-cache-max-age)
        bucket  (-> obj meta :bucket)
        public? (public-bucket? bucket)
        ;; The disposition is also signed into the presigned url: this
        ;; response is a redirect, so the header below applies to the
        ;; redirect itself and not to the bytes the client then fetches
        ;; from the object store.
        {:keys [host port] :as url} (sto/get-object-url storage obj
                                                        (cond-> {:max-age sig-max-age}
                                                          (not public?)
                                                          (assoc :content-disposition "attachment")))
        headers (cond-> {"location" (str url)
                         "x-host"   (cond-> host port (str ":" port))
                         "x-mtype"  (-> obj meta :content-type)
                         "cache-control" (str "max-age=" (inst-ms cch-max-age))}
                  (not public?)
                  (assoc "content-disposition" "attachment"))]
    {::yres/status  307
     ::yres/headers headers}))

(defn- serve-object-from-fs
  [{:keys [::path ::cache-max-age]} obj]
  (let [cch-max-age (or cache-max-age default-cache-max-age)
        purl    (u/join (u/uri path)
                        (sto/object->relative-path obj))
        mdata   (meta obj)
        bucket  (:bucket mdata)
        headers (cond-> {"x-accel-redirect" (:path purl)
                         "content-type" (:content-type mdata)
                         "cache-control" (str "max-age=" (inst-ms cch-max-age))}
                  (not (public-bucket? bucket))
                  (assoc "content-disposition" "attachment"))]
    {::yres/status 204
     ::yres/headers headers}))

(defn- serve-object
  "Helper function that returns the appropriate response depending on
  the storage object backend type."
  [cfg {:keys [backend] :as obj}]
  (case backend
    (:s3 :assets-s3) (serve-object-from-s3 cfg obj)
    (:fs :assets-fs) (serve-object-from-fs cfg obj)
    (ex/raise :type :internal
              :hint "unknown storage backend"
              :backend backend)))

(defn- requires-auth?
  "Check if the storage object requires authentication based on its bucket."
  [obj]
  (let [bucket (-> obj meta :bucket)]
    (not (public-bucket? bucket))))

(defn- request-profile-id
  "Extract the authenticated profile-id from the request."
  [request]
  (or (::session/profile-id request)
      (::actoken/profile-id request)))

(defn- authenticated?
  "Check if the request has an authenticated profile, either via session
   or access token."
  [request]
  (some? (request-profile-id request)))

(def ^:private sql:get-scoped-files-for-media
  "SELECT DISTINCT fmo.file_id
     FROM file_media_object AS fmo
     JOIN file AS f ON f.id = fmo.file_id
     JOIN project AS p ON p.id = f.project_id
    WHERE p.organization_id IS NOT NULL
      AND fmo.media_id = ?")

(def ^:private sql:get-scoped-files-for-file-thumbnail
  "SELECT DISTINCT ft.file_id
     FROM file_thumbnail AS ft
     JOIN file AS f ON f.id = ft.file_id
     JOIN project AS p ON p.id = f.project_id
    WHERE p.organization_id IS NOT NULL
      AND ft.media_id = ?")

(def ^:private sql:get-scoped-files-for-object-thumbnail
  "SELECT DISTINCT fmo.file_id
     FROM file_media_object AS fmo
     JOIN file AS f ON f.id = fmo.file_id
     JOIN project AS p ON p.id = f.project_id
    WHERE p.organization_id IS NOT NULL
      AND fmo.thumbnail_id = ?
   UNION
   SELECT DISTINCT fot.file_id
     FROM file_tagged_object_thumbnail AS fot
     JOIN file AS f ON f.id = fot.file_id
     JOIN project AS p ON p.id = f.project_id
    WHERE p.organization_id IS NOT NULL
      AND fot.media_id = ?")

(def ^:private sql:get-scoped-files-for-data-fragment
  "SELECT DISTINCT f.id AS file_id
     FROM file_data_fragment AS frag
     JOIN file AS f ON f.id = frag.file_id
     JOIN project AS p ON p.id = f.project_id
    WHERE p.organization_id IS NOT NULL
      AND frag.data_ref_id = ?")

(def ^:private sql:get-team-for-font-object
  "SELECT DISTINCT team_id
     FROM team_font_variant
    WHERE otf_file_id = ? OR ttf_file_id = ?
       OR woff1_file_id = ? OR woff2_file_id = ?")

(defn- scoped-file-ids
  "Resolve known storage-object references to Organization-scoped Files.
  The final object lookup is the authorization boundary for public buckets,
  whose bytes may otherwise be served without a session."
  [pool obj]
  (let [{:keys [bucket file-id source-file-ids]} (meta obj)
        id (:id obj)]
    (cond
      ;; Export archives are temporary objects, but their bytes remain
      ;; protected by the current permissions on every serialized source.
      ;; Older temporary objects without this metadata require a stored owner.
      (and (= bucket sto/tempfile-bucket) (seq source-file-ids))
      source-file-ids

      (= bucket "file-data")
      (when (and file-id
                 (:organization-id
                  (db/exec-one! pool
                                ["SELECT p.organization_id
                                    FROM file AS f
                                    JOIN project AS p ON p.id = f.project_id
                                   WHERE f.id = ?"
                                 file-id])))
        [file-id])

      (= bucket "file-data-fragment")
      (map :file-id (db/exec! pool
                              [sql:get-scoped-files-for-data-fragment id]))

      (= bucket "file-media-object")
      (map :file-id (db/exec! pool [sql:get-scoped-files-for-media id]))

      (= bucket "file-thumbnail")
      (map :file-id (db/exec! pool [sql:get-scoped-files-for-file-thumbnail id]))

      (= bucket "file-object-thumbnail")
      (map :file-id (db/exec! pool [sql:get-scoped-files-for-object-thumbnail id id]))

      (= bucket "team-font-variant")
      (map (fn [team]
             {:team-id (:team-id team)})
           (db/exec! pool [sql:get-team-for-font-object id id id id]))

      :else
      [])))

(defn- scoped-object-readable?
  [pool profile-id obj]
  (let [references (seq (scoped-file-ids pool obj))]
    (or (nil? references)
        (and profile-id
             (every? (fn [reference]
                       (if (map? reference)
                         (perms/has-team-asset-read-permissions?
                          pool profile-id (:team-id reference))
                         (:can-read (perms/get-file-read-permissions
                                     pool profile-id reference))))
                     references)))))

(defn- tempfile-owner-match?
  "Check if the request's profile-id matches the tempfile's stored owner.
   Missing owner metadata fails closed."
  [obj request]
  (let [stored-profile-id (:profile-id (meta obj))
        request-profile-id (request-profile-id request)]
    (and stored-profile-id
         request-profile-id
         (= stored-profile-id request-profile-id))))

(defn- serve-object-measured
  "Serve `obj`, recording one asset metric per outcome. A failure is
  counted and then rethrown: never swallowed, never counted twice."
  [cfg route obj]
  (try
    (let [response (serve-object cfg obj)]
      (emit-asset! cfg route obj (::yres/status response))
      response)
    (catch Throwable cause
      (emit-asset! cfg route obj 500)
      (throw cause))))

(defn- copy-object-to-output!
  [storage obj ^OutputStream output]
  (with-open [^InputStream input (sto/get-object-data storage obj)]
    (.transferTo input output)))

(defn- serve-object-streamed
  [{:keys [::sto/storage] :as cfg} route obj authorize]
  (let [mdata   (meta obj)
        headers (cond-> {"cache-control" "private, no-store"
                         "content-length" (str (:size obj))}
                  (:content-type mdata)
                  (assoc "content-type" (:content-type mdata)))]
    {::yres/status 200
     ::yres/headers headers
     ::yres/body (yres/stream-body
                  (fn [_ output]
                    (try
                      (when (and authorize (not (authorize)))
                        (ex/raise :type :not-found :hint "object not found"))
                      (copy-object-to-output! storage obj output)
                      (emit-asset! cfg route obj 200)
                      (catch Throwable cause
                        (emit-asset! cfg route obj 500)
                        (throw cause)))))}))

(defn objects-handler
  "Handler that serves storage objects by id.
   For non-public buckets (e.g. profile), requires authentication
   via session cookie or access token.
   For tempfile bucket, also requires ownership (profile-id match)."
  [{:keys [::sto/storage] :as cfg} request]
  (let [id  (get-id request)
        obj (sto/get-object storage id)
        pool (::db/pool storage)]
    (cond
      (nil? obj)
      (do
        (emit-asset! cfg "by-id" nil 404)
        {::yres/status 404})

      (and (requires-auth? obj)
           (not (authenticated? request)))
      (do
        (emit-asset! cfg "by-id" obj 401)
        {::yres/status 401})

      ;; The response stays 404 to avoid leaking existence, but the
      ;; metric records the internal 401 outcome.
      (and (= (-> obj meta :bucket) sto/tempfile-bucket)
           (not (seq (:source-file-ids (meta obj))))
           (not (tempfile-owner-match? obj request)))
      (do
        (emit-asset! cfg "by-id" obj 401)
        {::yres/status 404})

      ;; File thumbnails need a File id so permission checks can bind the
      ;; request to one active association. Under link-preview they are
      ;; intentionally public; otherwise require the File-scoped route.
      (and (= "file-thumbnail" (-> obj meta :bucket))
           (not (public-bucket? "file-thumbnail")))
      (do
        (emit-asset! cfg "by-id" obj 403)
        {::yres/status 404})

      (not (scoped-object-readable? pool (request-profile-id request) obj))
      (do
        (emit-asset! cfg "by-id" obj 403)
        {::yres/status 404})

      :else
      (let [organization-scoped?
            (some (complement map?) (scoped-file-ids pool obj))]
        (if (and organization-scoped?
                 (contains? #{:s3 :assets-s3} (:backend obj)))
          (let [response (serve-object-streamed
                          cfg "by-id" obj
                          #(scoped-object-readable? pool
                                                    (request-profile-id request)
                                                    obj))]
            (assoc-in response [::yres/headers "cache-control"] "private, no-store"))
          (serve-object-measured cfg "by-id" obj))))))

(defn- generic-handler
  "A generic handler helper/common code for file-media based handlers."
  [{:keys [::sto/storage] :as cfg} request route kf]
  (let [pool       (::db/pool storage)
        id         (get-id request)
        mobj       (get-file-media-object pool id)]
    (if (nil? mobj)
      (do
        (emit-asset! cfg route nil 404)
        {::yres/status 404})
      (let [file-id    (:file-id mobj)
            profile-id (or (::session/profile-id request)
                           (::actoken/profile-id request))
            share-id   (get-share-id request)
            perms      (perms/get-file-read-permissions pool profile-id file-id share-id)]
        (if-not (:can-read perms)
          ;; The response stays 404 to avoid leaking existence, but the
          ;; metric records the internal 403 outcome.
          (do
            (emit-asset! cfg route nil 403)
            {::yres/status 404})
          (let [sobj           (sto/get-object storage (kf mobj))
                organization? (some? (:organization-id
                                      (db/exec-one!
                                       pool
                                       ["SELECT p.organization_id
                                           FROM file AS f
                                           JOIN project AS p ON p.id = f.project_id
                                          WHERE f.id = ?"
                                        file-id])))]
            (if sobj
              (if (and organization?
                       (contains? #{:s3 :assets-s3} (:backend sobj)))
                (let [response (serve-object-streamed
                                cfg route sobj
                                #(-> (perms/get-file-read-permissions
                                      pool profile-id file-id share-id)
                                     :can-read))]
                  (assoc-in response [::yres/headers "cache-control"] "private, no-store"))
                (serve-object-measured cfg route sobj))
              (do
                (emit-asset! cfg route nil 404)
                {::yres/status 404}))))))))

(defn file-objects-handler
  "Handler that serves storage objects by file media id."
  [cfg request]
  (generic-handler cfg request "by-file-media-id" :media-id))

(defn file-thumbnails-handler
  "Handler that serves storage objects by thumbnail-id and quick
  fallback to file-media-id if no thumbnail is available."
  [cfg request]
  (generic-handler cfg request "thumbnail" #(or (:thumbnail-id %) (:media-id %))))

(defn file-thumbnail-by-file-handler
  "Serve a file thumbnail only when the exact File references it and the
  caller can currently read that File. This keeps deduplicated bytes scoped
  to the requested File instead of requiring access to every reference."
  [{:keys [::sto/storage] :as cfg} request]
  (let [pool       (::db/pool storage)
        params     (:path-params request)
        file-id    (some-> params :file-id d/parse-uuid)
        storage-id (some-> params :thumbnail-id d/parse-uuid)
        profile-id (request-profile-id request)
        share-id   (get-share-id request)
        route      "by-file-thumbnail"
        association (when (and file-id storage-id)
                      (db/exec-one!
                       pool
                       ["SELECT true AS present
                           FROM file_thumbnail AS ft
                           JOIN file AS f ON f.id = ft.file_id
                          WHERE ft.file_id = ?
                            AND ft.media_id = ?
                            AND ft.deleted_at IS NULL
                            AND f.deleted_at IS NULL
                          LIMIT 1"
                        file-id storage-id]))
        obj        (when association (sto/get-object storage storage-id))
        file-perms (when (and association obj
                              (= "file-thumbnail" (-> obj meta :bucket)))
                     (perms/get-file-read-permissions
                      pool profile-id file-id share-id))
        ;; A file thumbnail is not bound to a page. Share-link permissions
        ;; carry an allowed page set, so they cannot safely authorize this
        ;; whole-file image. Existing media and share routes keep their own
        ;; page-aware contracts.
        readable?  (and association
                        obj
                        (= "file-thumbnail" (-> obj meta :bucket))
                        (:can-read file-perms)
                        (not= :share-link (:type file-perms)))]
    (if-not readable?
      (do
        (emit-asset! cfg route obj 404)
        {::yres/status 404})
      (let [stream?  (contains? #{:s3 :assets-s3} (:backend obj))
            response (if stream?
                       (serve-object-streamed cfg route obj nil)
                       (serve-object-measured cfg route obj))]
        ;; A response authorized for one File must not be replayed from a
        ;; shared browser or proxy cache under another session.
        (assoc-in response [::yres/headers "cache-control"] "private, no-store")))))

;; --- Initialization

(defmethod ig/assert-key ::routes
  [_ params]
  (assert (sto/valid-storage? (::sto/storage params)) "expected valid storage instance")
  (assert (session/manager? (::session/manager params)) "expected valid session manager")
  (assert (string? (::path params))))

(defmethod ig/init-key ::routes
  [_ cfg]
  ["/assets" {:middleware [[session/authz cfg]
                           [actoken/authz cfg]]}
   ["/by-id/:id" {:handler (partial objects-handler cfg)}]
   ["/by-file-media-id/:id" {:handler (partial file-objects-handler cfg)}]
   ["/by-file-media-id/:id/thumbnail" {:handler (partial file-thumbnails-handler cfg)}]
   ["/by-file-thumbnail/:file-id/:thumbnail-id"
    {:handler (partial file-thumbnail-by-file-handler cfg)}]])
