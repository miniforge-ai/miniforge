;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.linux-store
  "Check that a supported mount resolves to a non-virtual block device."
  (:require [ai.miniforge.file-durability.boundary.linux-mountinfo :as mountinfo]
            [ai.miniforge.file-durability.boundary.linux-mount-table :as table]
            [ai.miniforge.file-durability.boundary.linux-block-device :as block]
            [ai.miniforge.file-durability.boundary.linux-device-number :as device]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [babashka.fs :as fs])
  (:import [java.nio.file Path]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} retained-cwd
  "Kernel cwd resolution avoids the JVM's cached absolute startup pathname."
  "/proc/self/cwd")

(defn- ^{:stratum 0} bound-mount? [root entry]
  (let [actual (:storage/device-number (identity/read-identity root))
        mounted (:storage/device-number (identity/read-identity (:mount/target entry)))]
    (and (some? actual) (= actual mounted)
         (device/matches? (:mount/device entry) actual))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} mount-path [^Path root]
  (if (.isAbsolute root) root
      (fs/real-path (.resolve (fs/path retained-cwd) root))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe [root]
  (let [entry (mountinfo/matching-mount (mount-path root) (table/read!))
        backing (some-> entry :mount/device block/observe)]
    (when (and backing (bound-mount? root entry))
      (assoc entry :storage/backend :linux-block-posix :storage/device-path backing))))

(comment (block/observe "0:0"))
