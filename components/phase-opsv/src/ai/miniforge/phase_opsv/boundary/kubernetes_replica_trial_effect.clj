;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-replica-trial-effect
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-settings :as settings]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-provider :as native]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-trial :as trial]
            [ai.miniforge.phase-opsv.kubernetes-replica-outcome :as outcome]
            [ai.miniforge.phase-opsv.kubernetes-replica-proposal :as proposal]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} current-settings! [ctx input record]
  (anomaly/let-ok [current (trial/prepare! ctx input)]
    (when (proposal/same-proposal? current record)
      (settings/load! (:trial/provider input)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} patch! [ctx input record dispatch]
  ;; Every refusal here predates handoff. Never reinterpret a transport result.
  (let [configured (current-settings! ctx input record)]
    (if (or (nil? configured) (anomaly/anomaly? configured))
      (outcome/trial-refused)
      (native/handoff! configured record dispatch))))

(comment ::fresh-exact-proposal-before-the-governed-provider-dispatch)
