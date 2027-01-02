;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.native-recovery-step
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} refused [reason]
  (anomaly/anomaly :unavailable (msg/ts :recovery/native-step-unresolved)
                   {:recovery/reason reason}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} failed! [interrupted? failure]
  (let [cause (or (cleanup/find-cause #(instance? Error %) failure)
                  (cleanup/fatal-cause failure))]
    (cond
      (instance? InterruptedException cause) (do (vreset! interrupted? true) (refused :interrupted))
      cause (cleanup/propagate! cause)
      :else (refused :unconfirmed))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attempt! [interrupted? operation]
  (try+
    (operation)
    (catch Object _ (failed! interrupted? (:throwable &throw-context)))
    ;; A governed effect can return a recorded failure with the thread interrupted.
    (finally (handoff/defer-interruption! interrupted?))))
