;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns backend-tests.storage-fixture-isolation-test
  (:require
   [backend-tests.helpers :as th]
   [clojure.test :as t])
  (:import
   [java.nio.file Files LinkOption Path]
   [java.nio.file.attribute FileAttribute]))

(defn- canary-parent
  []
  (let [configured (or (System/getenv "PENPOT_TEST_STORAGE_CANARY_ROOT")
                       (System/getProperty "java.io.tmpdir"))
        path       (.normalize (.toAbsolutePath (Path/of configured
                                                         (make-array String 0))))]
    (Files/createDirectories path (make-array FileAttribute 0))
    path))

(defn- create-directory
  [^Path parent prefix]
  (Files/createTempDirectory parent prefix (make-array FileAttribute 0)))

(defn- remove-known-directory
  [^Path path ^Path parent]
  (when (Files/isSymbolicLink path)
    (Files/delete path))
  (when (Files/isDirectory path
                           (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
    (binding [th/*test-storage-dir* path
              th/*test-storage-parent* parent]
      (th/clear-test-storage!))
    (Files/delete path)))

(t/deftest cleanup-removes-only-run-owned-entries-and-does-not-follow-links
  (let [parent    (canary-parent)
        root      (create-directory parent "storage-root-")
        sentinel  (create-directory parent "storage-sentinel-")
        payload   (.resolve ^Path sentinel "keep.txt")
        link      (.resolve ^Path root "outside-link")
        owned     (.resolve ^Path root "owned.txt")]
    (try
      (spit (str owned) "owned")
      (spit (str payload) "preserve")
      (Files/createSymbolicLink link sentinel (make-array FileAttribute 0))

      (binding [th/*test-storage-dir* root
                th/*test-storage-parent* parent]
        (th/clear-test-storage!))

      (t/is (not (Files/exists owned
                               (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))
            "owned files are removed")
      (t/is (not (Files/exists link
                               (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))
            "the link is removed without walking its target")
      (t/is (= "preserve" (slurp (str payload)))
            "the sibling sentinel remains unchanged")
      (finally
        (remove-known-directory root parent)
        (remove-known-directory sentinel parent)))))

(t/deftest cleanup-rejects-missing-and-symlinked-roots
  (let [parent     (canary-parent)
        target     (create-directory parent "storage-target-")
        target-file (.resolve ^Path target "keep.txt")
        link-root  (.resolve ^Path parent (str "storage-link-" (random-uuid)))
        missing    (.resolve ^Path parent (str "storage-missing-" (random-uuid)))]
    (try
      (spit (str target-file) "preserve")
      (Files/createSymbolicLink link-root target (make-array FileAttribute 0))

      (t/is (thrown? clojure.lang.ExceptionInfo
                     (binding [th/*test-storage-dir* missing
                               th/*test-storage-parent* parent]
                       (th/clear-test-storage!)))
            "a missing cleanup root is rejected")
      (t/is (thrown? clojure.lang.ExceptionInfo
                     (binding [th/*test-storage-dir* link-root
                               th/*test-storage-parent* parent]
                       (th/clear-test-storage!)))
            "a symlinked cleanup root is rejected")
      (t/is (= "preserve" (slurp (str target-file)))
            "rejection leaves the symlink target unchanged")
      (finally
        (when (Files/exists link-root
                            (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
          (Files/delete link-root))
        (remove-known-directory target parent)))))
