;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.retained-profile
  "Native metadata inside the fixed cwd-bound child, not pathname qualification."
  (:require [ai.miniforge.file-durability.boundary.local-store :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} verified? [profile root]
  (when-let [observe (get store/observers [profile (System/getProperty "os.name")])]
    (= profile (:storage/backend (observe root)))))

(comment (get store/observers [:unsupported (System/getProperty "os.name")]))
