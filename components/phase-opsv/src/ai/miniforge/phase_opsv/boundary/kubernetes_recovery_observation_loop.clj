;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-recovery-observation-loop
  "API surface class 1: deadline-bound Kubernetes recovery observation."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} timeout [observed]
  (anomaly/anomaly :timeout (msg/ts :recovery/observation-timeout)
                   {:recovery/last-observation observed}))

(defn- ^{:stratum 0} pause! [until interval]
  (Thread/sleep (long (min interval (io/remaining-ms until)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} within-bound [until observed]
  (if (or (pos? (io/remaining-ms until)) (anomaly/anomaly? observed))
    observed
    (timeout observed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} await! [settings confirmed? observe!]
  (let [until (io/deadline (:timeout-ms settings))
        interval (:poll-interval-ms settings)]
    (loop [previous nil]
      (let [observed (if (pos? (io/remaining-ms until))
                       (within-bound until (observe!))
                       (timeout previous))
            finished? (or (anomaly/anomaly? observed) (confirmed? observed))]
        (if finished?
          observed
          (do (pause! until interval) (recur observed)))))))
