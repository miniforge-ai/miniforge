;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-recovery-execution
  "API surface class 1: exact owned-load compensation, not termination or absence proof."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-forward-handoff :as execution]
            [ai.miniforge.phase-opsv.boundary.kubernetes-provider-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-cleanup :as cleanup]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-cleanup-provider :as cleanup-provider]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-recovery-operation :as kind]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-stop :as stop]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-stop-provider :as stop-provider]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} stop-operation
  (kind/definition :stop-load stop/prepare!
    [:native-load-stop-readiness :opsv-verification-report :opsv/native-load-stop-readiness]))

(def ^{:stratum 0 :private true} cleanup-operation
  (kind/definition :cleanup-load cleanup/prepare!
    [:native-load-cleanup-readiness :opsv-verification-report :opsv/native-load-cleanup-readiness]))

(defn- ^{:stratum 0} perform! [operation native runtime input]
  (let [send! (partial handoff/compensate! native)]
    (execution/execute-with! dispatch/launch-if-current! operation send! runtime input)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stop! [runtime input]
  (perform! stop-operation stop-provider/invoke! runtime input))

(defn ^{:stratum 1} cleanup! [runtime input]
  (perform! cleanup-operation cleanup-provider/invoke! runtime input))

(comment
  (stop! {} {})
  (cleanup! {} {}))
