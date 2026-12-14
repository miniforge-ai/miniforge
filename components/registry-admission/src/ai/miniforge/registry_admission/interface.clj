;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.interface
  "API surface class 1 (in-process: EDN values). Which requests a registry
   credential admits (hosting-target contract, need 2). The credentials are
   held in an atom the caller keeps, and nothing here uses the network."
  (:require
   [ai.miniforge.registry-admission.credentials :as credentials]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} issue!
  "Add to `issued`, an atom that starts as an empty map, a credential for the
   run `scope` names on `host`, and return it: a `registry-scope` Credential.
   Returns an `:invalid-input` anomaly when `scope` is not a `registry-scope`
   Scope or has expired by `now`, an Instant. The atom holds no secret."
  [issued host scope now]
  (credentials/issue! issued host scope now))

(defn ^{:stratum 0} revoke!
  "Take the credential `id` out of `issued`. No later request is admitted
   with it."
  [issued id]
  (credentials/revoke! issued id))
