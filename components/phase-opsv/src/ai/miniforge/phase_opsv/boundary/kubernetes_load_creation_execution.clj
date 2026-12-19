;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-creation-execution
  "API surface class 1: governed inert Pod creation, never gate release or whole-trial success."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-forward-execution :as execution]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-authority :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-creation-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-provider :as native]
            [ai.miniforge.phase-opsv.kubernetes-forward-operation :as kind]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-schema :as input]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} create-pod! [runtime ctx input record dispatch]
  (let [start! (partial dispatch/start-forward! runtime ctx record)]
    (native/create-with! start! (:creation/provider input) record dispatch)))

(def ^{:stratum 0 :private true} operation
  (kind/definition input/Input
    :effect-id input/effect-id
    :readiness admission/readiness!
    :prepare admission/prepare!
    :issue authority/issue!
    :invoke dispatch/invoke-tracked!
    :track-transaction dispatch/track-transaction!
    :material [:native-load-creation-readiness :opsv-verification-report :opsv/native-load-creation-readiness]
    :observation-key :target/observation))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create! [runtime input]
  (let [creation (assoc operation :native (partial create-pod! runtime))]
    (execution/execute-forward! creation runtime input)))

(comment
  (create! {} {}))
