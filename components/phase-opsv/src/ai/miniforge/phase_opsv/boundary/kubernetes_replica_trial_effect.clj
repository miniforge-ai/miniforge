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

(defn- ^{:stratum 0} current-settings! [ctx input record]
  (anomaly/let-ok [current (trial/prepare! ctx input)]
    (when (proposal/same-proposal? current record)
      (settings/load! (:trial/provider input)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} preflight! [interrupted? ctx input record dispatch]
  (try+
    (anomaly/let-ok [configured (current-settings! ctx input record)]
      (when configured (native/prepare-handoff configured record dispatch)))
    (catch InterruptedException _ (vreset! interrupted? true) nil)
    (catch exceptions/nonfatal? _ nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} patch! [interrupted? ctx input record dispatch]
  (let [launch! (preflight! interrupted? ctx input record dispatch)]
    ;; Preserve the signal across the refusal journal and grant cleanup. Never
    ;; catch a transport exception here or reinterpret a launch as a refusal.
    (when (Thread/interrupted) (vreset! interrupted? true))
    (if (or @interrupted? (not (fn? launch!))) (outcome/trial-refused) (launch!))))

(comment ::fresh-exact-proposal-before-the-governed-provider-dispatch)
