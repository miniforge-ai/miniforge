;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-paths
  "Fixed relative record layout, only after the native worker binds its cwd."
  (:require [ai.miniforge.file-durability.ancestry :as ancestry]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.directory-policy :as policy]
            [ai.miniforge.file-durability.boundary.root-access :as access]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.record-layout :as layout]
            [slingshot.slingshot :refer [try+]])
  (:import [java.io File]
           [java.nio.file FileAlreadyExistsException Files LinkOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} no-links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

(def ^{:stratum 0 :private true} permissions
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                              (PosixFilePermissions/fromString "rwx------"))]))

(defn- ^{:stratum 0} checked! [^File directory]
  (let [path (.toPath directory)
        observed (identity/read-identity path)]
    (policy/check! path true)
    (when-not (and (access/checked! observed path) (identity/same-device? (.toPath ^File layout/root) path))
      (boundary/refuse-directory! path))
    directory))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create! [^File directory]
  (try+
    (Files/createDirectory (.toPath directory) permissions)
    true
    (catch FileAlreadyExistsException _ false)))

(defn- ^{:stratum 1} absent? [^File directory]
  (Files/notExists (.toPath directory) no-links))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} open-runs! [create?]
  (checked! layout/root)
  (when create? (create! layout/runs))
  (when-not (absent? layout/runs) (checked! layout/runs)))

(defn ^{:stratum 2} prepare-run! [id]
  (let [directory (.getParentFile ^File (layout/record-file id))
        created? (create! directory)]
    (checked! directory)
    (ancestry/sync-relative! directory)
    created?))

(defn ^{:stratum 2} existing-run [id]
  (let [directory (.getParentFile ^File (layout/record-file id))]
    (when-not (absent? directory) (checked! directory))))

(comment layout/runs)
