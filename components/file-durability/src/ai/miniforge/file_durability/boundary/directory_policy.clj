;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.directory-policy
  "POSIX directory ownership and entry-replacement protection."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [babashka.fs :as fs]
            [slingshot.slingshot :refer [try+]])
  (:import [java.nio.file.attribute PosixFilePermission]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} private-permissions
  "Owner-only directory access prevents other accounts replacing authority records."
  "rwx------")

(def ^{:stratum 0} ^:private root-owner
  "The privileged account may own trusted ancestors such as the filesystem root."
  "root")

(def ^{:stratum 0} ^:private sticky-bit
  "Unix mode bit 01000 limits entry replacement in shared ancestor directories."
  9)

(def ^{:stratum 0} ^:private other-writes
  "These permissions let non-owners replace entries unless an ancestor is sticky."
  #{PosixFilePermission/GROUP_WRITE PosixFilePermission/OTHERS_WRITE})

(defn ^{:stratum 0} filesystem-profile [path]
  (try+
    (fs/posix-file-permissions path {:nofollow-links true})
    :posix
    (catch UnsupportedOperationException _ :native-defaults)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} trusted-owner? [owner]
  (contains? (hash-set root-owner (System/getProperty "user.name")) (str owner)))

(defn- ^{:stratum 1} writable-by-others? [attributes]
  (some other-writes (:permissions attributes)))

(defn- ^{:stratum 1} sticky? [path]
  (bit-test (:mode (fs/read-attributes path "unix:mode" {:nofollow-links true})) sticky-bit))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} protected-regular-file? [path]
  (let [attributes (fs/read-attributes path "posix:*" {:nofollow-links true})]
    (and (:isRegularFile attributes) (trusted-owner? (:owner attributes))
         (not (writable-by-others? attributes)))))

(defn ^{:stratum 2} check! [path leaf?]
  (let [attributes (fs/read-attributes path "posix:*" {:nofollow-links true})
        protected? (or (not (writable-by-others? attributes))
                       (and (not leaf?) (sticky? path)))]
    (when-not (and (:isDirectory attributes) (trusted-owner? (:owner attributes)) protected?)
      (boundary/refuse-directory! path))
    path))

(defn ^{:stratum 2} check-owner! [path principal leaf?]
  (let [{:keys [owner mode uid isDirectory] :as attrs} (fs/read-attributes path "unix:*" {:nofollow-links true})
        owned? (= principal owner)
        trusted? (and (or owned? (zero? uid)) (or (not (writable-by-others? attrs)) (bit-test mode sticky-bit)))
        safe? (if leaf? (and owned? (= 0700 (bit-and mode 0777))) trusted?)]
    (when-not (and isDirectory safe?) (boundary/refuse-directory! path))
    path))

(defn ^{:stratum 2} check-link! [path]
  (let [attributes (fs/read-attributes path "posix:*" {:nofollow-links true})]
    (when-not (trusted-owner? (:owner attributes)) (boundary/refuse-directory! path))
    path))

(comment ::protected-storage-directories)
