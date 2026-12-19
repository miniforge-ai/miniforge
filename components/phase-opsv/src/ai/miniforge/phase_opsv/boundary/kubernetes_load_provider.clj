;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-provider
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-provider-admission :as admission]
            [ai.miniforge.phase-opsv.kubernetes-load-outcome :as outcome]
            [ai.miniforge.phase-opsv.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} diagnostics []
  (effect/provider-dispatch-diagnostics (msg/ts :load/unconfirmed) (msg/ts :load/invalid-provider)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} submit! [send! runtime record dispatch]
  (anomaly/let-ok [configured (admission/admit runtime record dispatch)]
    (send! dispatch configured record #{transport/created-status}
           outcome/report outcome/refused (diagnostics))))

(comment ::required-trusted-dispatch-no-auto-retry-release-or-reconciliation-by-name)
