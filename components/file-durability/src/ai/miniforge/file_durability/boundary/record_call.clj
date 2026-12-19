;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-call
  "Keep the original qualified observation private to the owned native operation."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.directory-lease :as lease]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.file-durability.boundary.qualified-root :as qualified]
            [ai.miniforge.file-durability.boundary.record-cleanup :as cleanup]
            [ai.miniforge.file-durability.boundary.record-exchange :as exchange]
            [ai.miniforge.file-durability.boundary.record-process :as process]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} call! [observation request budget]
  (let [until (deadline/after-ms (or (:record/startup-timeout-ms budget) (:record/timeout-ms budget)))
        child (process/start! observation budget)
        path (:storage/root observation)
        operation (partial exchange/await! until observation request budget child)
        release (partial descriptor/release-when-reaped! path (:record/exit-timeout-ms budget) child)]
    (cleanup/finish! path operation release)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} operate! [root request budget]
  (anomaly/let-ok [observation (qualified/checked-observation root)
                  result (call! observation request budget)]
    (if (lease/live? root) result (boundary/released-root (:storage/root observation)))))

(comment (deadline/live? (System/nanoTime)))
