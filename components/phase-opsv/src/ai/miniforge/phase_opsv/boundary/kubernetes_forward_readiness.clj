;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-forward-readiness
  "Retain the actual commit-time N4 decision before admitting the native request."
  (:require [ai.miniforge.phase-opsv.boundary.native-report-publication :as publication]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} content [operation ready record]
  (let [key (:material-observation-key operation)
        observed (get ready (:observation-key operation))]
    {:effect/transaction record
     :opsv/commit-decision-envelope (:decision ready)
     key observed}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} retain! [operation ready record]
  (publication/publish! (:context ready) (:material operation) (content operation ready record)))

(comment ::acknowledged-commit-admission-before-native-dispatch)
