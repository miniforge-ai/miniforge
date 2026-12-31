;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-forward-result
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.effect-authority :as authority]
            [ai.miniforge.phase-opsv.kubernetes-forward-outcome :as outcome]
            [ai.miniforge.phase-opsv.recovery-delivery :as delivery]
            [ai.miniforge.phase-opsv.run-control :as control]
            [ai.miniforge.phase-opsv.run-control-state :as state]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} fence! [runtime input]
  (when (and (control/run? (:control runtime))
             (control/bound-to? (:control runtime) (get-in input [:recovery/input :load :declaration :workflow/id])
                                (:authority-directory runtime) (:fence runtime)))
    (state/close-forward! (state/record (:control runtime)))))

(defn- ^{:stratum 0} revoke! [runtime issued now unconfirmed!]
  (let [revoked (try+ (grant/revoke-stored! (:authority-directory runtime) (:grant/id issued) :revocation/superseded now)
                      (catch Object _
                        (let [reported? (unconfirmed! :grant/revocation-failure)]
                          (when (or (not reported?) (cleanup/fatal-cause (:throwable &throw-context))) (throw+)))))]
    (when (and (anomaly/anomaly? revoked) (not (unconfirmed! :grant/revocation-failure)))
      (throw+ revoked))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} finish! [runtime input issued now result]
  (let [succeeded? (= :succeeded (:effect/state result))]
    (when-not succeeded? (fence! runtime input))
    (if succeeded? result (authority/abandon! runtime issued now (outcome/unconfirmed result)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} complete! [runtime input issued now operation unconfirmed!]
  (try+
    (let [finished (finish! runtime input issued now (operation))]
      (when (get-in finished [:anomaly/data :grant/revocation-failure]) (unconfirmed! :grant/revocation-failure))
      finished)
    (catch Object _
      (fence! runtime input)
      (cleanup/after-failure! (:throwable &throw-context) (partial revoke! runtime issued now unconfirmed!)))
    (finally (delivery/finish! (:control runtime) (:grant/id issued) now))))

(comment
  (fence! {} {}))
