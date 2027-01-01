;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-replica-trial-effect
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-settings :as settings]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-provider :as native]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-trial :as trial]
            [ai.miniforge.phase-opsv.kubernetes-replica-outcome :as outcome]
            [ai.miniforge.phase-opsv.kubernetes-replica-proposal :as proposal]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepare-handoff! [input record dispatch]
  (anomaly/let-ok [configured (settings/load! (:trial/provider input))]
    (when configured (native/prepare-handoff configured record dispatch))))

(defn- ^{:stratum 0} provider-launch [prepared]
  (if (fn? prepared) prepared :replicas/provider-rejected))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} preflight! [ctx input record dispatch]
  (let [current (trial/prepare! ctx input)]
    (if (or (anomaly/anomaly? current) (not (proposal/same-proposal? current record)))
      :replicas/baseline-unverified
      (provider-launch (prepare-handoff! input record dispatch)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} patch! [interrupted? permit! defer! ctx input record dispatch]
  (handoff/dispatch-after-preflight! (partial preflight! ctx input record dispatch)
                                     (partial permit! ctx record) defer! interrupted? outcome/trial-refused
                                     :replicas/preflight-interrupted :replicas/preflight-unavailable))

(comment ::fresh-exact-proposal-before-the-governed-provider-dispatch)
