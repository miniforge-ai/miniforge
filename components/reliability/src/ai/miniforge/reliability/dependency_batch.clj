;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.dependency-batch
  "Fold interleaved provider checks and failures in observation order.
   Preserve the existing explicit recovery API for non-probe callers."
  (:require [ai.miniforge.reliability.dependency-health :as health]
            [ai.miniforge.reliability.dependency-window :as window]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} tagged-probe? [item]
  (contains? item :dependency/probe-started-at))

(defn- ^{:stratum 0} valid-times?
  [{start :dependency/probe-started-at end :dependency/recovered-at}]
  (and (window/usable-time? start)
       (window/usable-time? end)
       (not (pos? (compare (window/instant start) (window/instant end))))))

(defn- ^{:stratum 0} observed-incident [now incident]
  ;; Use the engine's fallback clock for missing or unusable timestamps.
  (let [at (or (:dependency/observed-at incident) (:event/timestamp incident))]
    (assoc incident :dependency/observed-at (if (window/usable-time? at) at now))))

(defn- ^{:stratum 0} timed-signals
  "Order checks at the start of the probe. Concurrent failures survive.
   Ties put the check first, so a same-millisecond failure wins."
  [incidents probes]
  (sort-by (comp inst-ms first)
           (concat (map (fn [p] [(:dependency/probe-started-at p) :probe p]) probes)
                   (map (fn [i] [(:dependency/observed-at i) :incident i]) incidents))))

(defn- ^{:stratum 0} apply-one [config now state [_ kind item]]
  (case kind
    :incident (window/record config now state item)
    :probe (window/check (:window-size config) state item)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} advance
  "One batch of new inputs. Untagged explicit recoveries retain their
   established after-incidents semantics."
  [prior metrics config now]
  (let [incidents (map (partial observed-incident now) (filter map? (:dependency/incidents metrics)))
        recoveries (filter map? (:dependency/recoveries metrics))
        probes (filter valid-times? (filter tagged-probe? recoveries))
        explicit (remove tagged-probe? recoveries)
        ordered (timed-signals incidents probes)
        initial [(:dependency-health-state prior) (:dependency-probe-cutoffs prior)]
        [rows cutoffs] (reduce (partial apply-one config now) initial ordered)]
    [(health/apply-signals rows [] explicit config now) cutoffs]))

(comment ::dependency-batch)
