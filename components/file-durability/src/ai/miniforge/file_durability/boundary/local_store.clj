;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.local-store
  "Bind an explicitly selected storage profile to an existing protected root."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.directory-policy :as permissions]
            [ai.miniforge.file-durability.boundary.linux-store :as linux]
            [ai.miniforge.file-durability.boundary.mac-store :as mac]
            [ai.miniforge.file-durability.boundary.protected-directory :as directory]
            [ai.miniforge.file-durability.boundary.root-identity :as identity])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} observers
  "A supported store can be observed only in its owning operating system."
  {[:linux-block-posix "Linux"] linux/observe
   [:macos-apfs-internal "Mac OS X"] mac/observe})

(defn- ^{:stratum 0} observe-root [observe root before]
  (let [store (observe root)]
    (when (and store (identity/matches? before root))
      (merge store before {:storage/root root}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} protected-observation [native-probe ^File root]
  (let [before (identity/read-identity (.toPath root))
        path (directory/existing! root)]
    (when (and (= path (.toPath root))
               (= :posix (permissions/filesystem-profile path))
               before (identity/matches? before path))
      (observe-root native-probe path before))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe [profile root]
  (let [native-probe (get observers [profile (System/getProperty "os.name")])
        evidence (when native-probe (protected-observation native-probe root))]
    (or evidence (boundary/unqualified-store root profile))))

(comment (keys observers))
