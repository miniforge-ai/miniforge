;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-provider
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-provider-admission :as admission]
            [ai.miniforge.phase-opsv.kubernetes-load-outcome :as outcome]
            [ai.miniforge.phase-opsv.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} diagnostics []
  (effect/provider-dispatch-diagnostics (msg/ts :load/unconfirmed)
                                        (msg/ts :load/invalid-provider)
                                        (msg/ts :load/submission-refused)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-with! [start! runtime record dispatch]
  (anomaly/let-ok [configured (admission/admit runtime record dispatch)]
    (effect/call-with-provider-handoff! dispatch
      #(start! (http/prepare configured record))
      #(outcome/report record (http/observe! configured % #{transport/created-status}))
      (diagnostics))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} create!
  "The low-level provider has no run handle and requires the host's own trusted dispatch."
  (partial create-with! http/start!))

(comment ::required-trusted-dispatch-no-auto-retry-release-or-reconciliation-by-name)
