;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-baseline-restoration-execution
  "API surface class 1: independently governed compensation, not verified recovery."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-baseline-restoration :as proposal]
            [ai.miniforge.phase-opsv.boundary.kubernetes-baseline-restoration-provider :as native]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-handoff :as execution]
            [ai.miniforge.phase-opsv.boundary.kubernetes-provider-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-issuer :as issuer]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-effect-admission :as effect-admission]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-schema :as schema]
            [ai.miniforge.phase-opsv.kubernetes-forward-operation :as kind]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepare! [ready input]
  (proposal/prepare! (:context ready) input))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} operation
  (kind/definition schema/Input
    :effect-id :effect/id
    :readiness admission/restoration-readiness!
    :prepare prepare!
    :admit effect-admission/admit!
    :issue issuer/recovery!
    :invoke dispatch/admit-recovery!
    :track-commit dispatch/track-commit!
    :material [:native-baseline-restoration-readiness :opsv-verification-report :opsv/native-baseline-restoration-readiness]
    :observation-key :recovery/effect-admission
    :material-observation-key :recovery/effect-admission))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} apply! [runtime input]
  (execution/execute-with! dispatch/launch-if-current! operation (partial handoff/compensate! native/invoke!) runtime input))

(comment
  (apply! {} {}))
