;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.interface.protocol
  "API surface class 1 (in-process: protocols and EDN values). The image
   registry port (hosting-target contract, need 2): push and pull
   credentials scoped to one run, issued and revoked by trusted miniforge
   code. Operations return anomalies as data and do not throw.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} RegistryScope
  (issue! [registry scope]
    "Issue a credential for the run `scope` names (a `Scope`). Returns a
     `Credential`, or an anomaly: `:invalid-input` when `scope` is not a
     `Scope` or its expiry has passed. The credential pushes and pulls
     repositories under its prefix and no others, and stops working at its
     expiry, which is never later than the scope's. Each call issues another
     credential, and revoking one leaves the rest.")
  (revoke! [registry credential-id]
    "End a credential. `{:revocation/status :applied}` once the registry has
     confirmed that it refuses the credential, however often it is asked.
     `{:revocation/status :uncertain}` when it could not be confirmed: the
     credential may still work, so retry and report it.")
  (probe [registry]
    "`{:registry/host host}` when the registry can be reached and issue
     credentials, or an anomaly."))

(comment
  (satisfies? RegistryScope nil))
