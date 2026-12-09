;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.root-access
  "An access-control query must not replace the root it was meant to protect."
  (:require [ai.miniforge.file-durability.boundary.macos-acl :as acl]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} checked! [observation path]
  (let [protected (acl/check! path)]
    (when (identity/matches? observation protected) protected)))

(comment (identity/matches? {} (java.io.File. ".")))
