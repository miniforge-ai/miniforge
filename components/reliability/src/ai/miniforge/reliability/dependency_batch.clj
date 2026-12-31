;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.dependency-batch
  "Fold interleaved provider checks and failures in observation order.
   Preserve the existing explicit recovery API for non-probe callers."
  (:require [ai.miniforge.reliability.dependency-health :as health]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} tagged-probe? [item]
  (contains? item :dependency/probe-started-at))

(defn- ^{:stratum 0} valid-times?
  [{start :dependency/probe-started-at end :dependency/recovered-at}]
  (and (inst? start) (inst? end) (<= (inst-ms start) (inst-ms end))))

(defn- ^{:stratum 0} applicable-probe?
  "A healthy probe may clear earlier retryable observations of this exact
   provider. Never create a healthy row on an initial or repeated success."
  [entry probe]
  (let [start (:dependency/probe-started-at probe)
        observations (:dependency/observations entry)]
    (and (= :external-provider (:dependency/source entry))
         (= (:dependency/id probe) (:dependency/vendor entry))
         (seq observations)
         (every? #(and (= :retryable (:dependency/retryability %))
                       (inst? (:dependency/observed-at %))
                       (< (inst-ms (:dependency/observed-at %)) (inst-ms start)))
                 observations))))

(defn- ^{:stratum 0} observed-incident [now incident]
  ;; Use the engine's fallback clock for missing or unusable timestamps.
  (let [at (or (:dependency/observed-at incident) (:event/timestamp incident))]
    (assoc incident :dependency/observed-at (if (inst? at) at now))))

(defn- ^{:stratum 0} timed-signals
  "Order checks at the start of the probe. Concurrent failures survive.
   Ties put the check first, so a same-millisecond failure wins."
  [incidents probes]
  (sort-by (comp inst-ms first)
           (concat (map (fn [p] [(:dependency/probe-started-at p) :probe p]) probes)
                   (map (fn [i] [(:dependency/observed-at i) :incident i]) incidents))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} apply-one [config now state [_ kind item]]
  (case kind
    :incident (health/apply-signals state [item] [] config now)
    :probe (if (applicable-probe? (get state (:dependency/id item)) item)
             (health/apply-signals state [] [item] config now)
             state)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} advance
  "One batch of new inputs. Untagged explicit recoveries retain their
   established after-incidents semantics."
  [state metrics config now]
  (let [incidents (map (partial observed-incident now) (filter map? (:dependency/incidents metrics)))
        recoveries (filter map? (:dependency/recoveries metrics))
        probes (filter valid-times? (filter tagged-probe? recoveries))
        explicit (remove tagged-probe? recoveries)]
    (if (seq probes)
      (let [ordered (timed-signals incidents probes)
            next-state (reduce (partial apply-one config now) state ordered)]
        (health/apply-signals next-state [] explicit config now))
      (health/apply-signals state incidents explicit config now))))

(comment ::dependency-batch)
