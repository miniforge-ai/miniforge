;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-grant-window
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.run-control :as control]
            [slingshot.slingshot :refer [try+]])
  (:import [java.time Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} monotonic-nanos [] (System/nanoTime))

(defn- ^{:stratum 0} allowed? [current record now]
  (grant/authorized? (grant/authorize current {:effect/scope (:effect/proposal record) :usage/count 1} now)))

(defn- ^{:stratum 0} with-current! [runtime current live? submit!]
  (let [id (:grant/id current)
        directory (:authority-directory runtime)]
    (try+
      (grant/with-admission! directory [id]
        #(when (= current (grant/current directory id))
           (submit! live?)))
      (finally (control/retry-stopped-grant! (:control runtime) id (:clock runtime))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} live? [start ^Duration lifetime]
  (let [elapsed (Duration/ofNanos (unchecked-subtract (monotonic-nanos) start))]
    (pos? (.compareTo lifetime elapsed))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare-permit! [runtime current record]
  ;; Charge clock and storage latency against launch authority, never the response timeout.
  (let [start (monotonic-nanos)
        now ((:clock runtime))]
    (when (allowed? current record now)
      (partial with-current! runtime current
               (partial live? start (Duration/between now (:grant/expires-at current)))))))

(comment ::launch-time-only-never-a-response-timeout)
