;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.interface
  "API surface class 1. Trusted controller operations on v1 workflow identities."
  (:require [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} claims?
  "Does the data have the closed N1 claim shape? This check grants no authority."
  schema/claims?)

(def ^{:stratum 0} issue
  "Sign trusted resolved claims with the controller custody. Nil on refusal."
  seal/issue)

(def ^{:stratum 0} verified-claims
  "Verify the pinned subject and digest. Return claims or nil."
  seal/verified-claims)

(comment (claims? {}))
