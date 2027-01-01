;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-owned-load-provider
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-settings :as settings]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.kubernetes-effect-schema :as native]
            [ai.miniforge.phase-opsv.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} invalid [message-key]
  (anomaly/anomaly :invalid-input (msg/ts message-key) {}))

(defn ^{:stratum 0} reconstruct! [runtime record constructor refusal-key]
  (anomaly/let-ok [current (constructor (:context runtime) (:input runtime))]
    (if (= current (:effect/proposal record))
      current
      (anomaly/anomaly :conflict (msg/ts refusal-key) {}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admit
  ([runtime record dispatch valid-arguments? invalid-key]
   (admit runtime record dispatch valid-arguments? invalid-key settings/safe-defaults))
  ([runtime record dispatch valid-arguments? invalid-key read-defaults!]
   (anomaly/let-ok [_bounded (reporting/admit [(:input runtime) record])]
     (if (valid-arguments? [runtime record dispatch])
       (anomaly/let-ok [defaults (read-defaults!)]
         (settings/load-settings (get-in runtime [:input :ownership/runtime :provider]) native/Settings
                                 [:kubernetes/node-pool-label :kubernetes/max-resources] defaults))
       (invalid invalid-key)))))

(comment
  (reconstruct! {} {} (fn [_ _] {}) :load/start-request-refused))
