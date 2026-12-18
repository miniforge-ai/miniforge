;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-window :as window])
  (:import [java.time Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-and-advance! [current! reads elapsed now directory id]
  (let [stored (current! directory id)]
    (when (= 2 (swap! reads inc))
      (reset! elapsed (.toNanos (Duration/between now (:grant/expires-at stored)))))
    stored))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} delayed-admission! [call! reads elapsed now & args]
  (with-redefs [grant/current (partial read-and-advance! grant/current reads elapsed now)
                window/monotonic-nanos (partial deref elapsed)]
    (apply call! args)))

(comment ::advance-elapsed-time-only-on-the-second-read)
