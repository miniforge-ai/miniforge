;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-replica-trial-effect
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-settings :as settings]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-provider :as native]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-trial :as trial]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [ai.miniforge.phase-opsv.kubernetes-replica-outcome :as outcome]
            [ai.miniforge.phase-opsv.kubernetes-replica-proposal :as proposal]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} defer-interruption! [interrupted?]
  (when (Thread/interrupted) (vreset! interrupted? true))
  @interrupted?)

(defn- ^{:stratum 0} prepare-handoff! [input record dispatch]
  (anomaly/let-ok [configured (settings/load! (:trial/provider input))]
    (when configured (native/prepare-handoff configured record dispatch))))

(defn- ^{:stratum 0} provider-launch [prepared]
  (if (fn? prepared) prepared :replicas/provider-rejected))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} preflight! [interrupted? ctx input record dispatch]
  (try+
    (let [current (trial/prepare! ctx input)]
      (if (or (anomaly/anomaly? current) (not (proposal/same-proposal? current record)))
        :replicas/baseline-unverified
        (provider-launch (prepare-handoff! input record dispatch))))
    (catch InterruptedException _ (vreset! interrupted? true) :replicas/preflight-interrupted)
    (catch exceptions/nonfatal? _ :replicas/preflight-unavailable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} patch! [interrupted? permit! ctx input record dispatch]
  (let [launch! (preflight! interrupted? ctx input record dispatch)]
    ;; Preserve the signal across the refusal journal and grant cleanup. Never
    ;; catch a transport exception here or reinterpret a launch as a refusal.
    (cond
      (defer-interruption! interrupted?) (outcome/trial-refused :replicas/preflight-interrupted)
      (keyword? launch!) (outcome/trial-refused launch!)
      :else (try+ (launch! (partial permit! ctx record))
                  (finally (defer-interruption! interrupted?))))))

(comment ::fresh-exact-proposal-before-the-governed-provider-dispatch)
