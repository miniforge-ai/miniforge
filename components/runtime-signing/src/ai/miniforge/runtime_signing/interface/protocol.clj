;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.interface.protocol
  "API surface class 1 (in-process: protocols and EDN values). The key
   custody port (hosting-target contract, need 4): where the key that signs
   miniforge's runtime authority lives. No operation gives back key
   material. Operations return anomalies as data and do not throw.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} KeyCustody
  (key-id [custody]
    "The id of the key `sign` uses now, a non-blank string that is safe to
     publish, or an anomaly. One key keeps one id across restarts.")
  (sign [custody payload]
    "Sign the byte array `payload`: `{:signature/key-id id :signature/value
     text}`, or an anomaly.")
  (verify [custody payload signature]
    "`true` when `signature`, a map `sign` returned, is over the byte array
     `payload` by the key it names, and this custody holds that key.
     `false` for any other signature, malformed ones included. An anomaly
     when the custody cannot tell, so callers test for `true`."))

(comment
  (satisfies? KeyCustody nil))
