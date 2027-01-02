;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.native-report-publication
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.artifact-confirmation :as confirmation]
            [ai.miniforge.phase-opsv.artifact-model :as artifacts]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} publish! [ctx material report]
  (let [output {(nth material 2) report}]
    (anomaly/let-ok [value (artifacts/record ctx output material)]
      (let [protected-output (artifacts/recorded-output output material value)]
        (confirmation/publish-with-exception-handling ctx value (artifacts/begin-publication protected-output))))))

(comment ::one-protected-output-and-acknowledged-reference-shape-for-native-reports)
