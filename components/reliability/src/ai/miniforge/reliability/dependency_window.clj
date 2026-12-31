;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.dependency-window
  "Keep the newest observations and the probe cutoff across engine cycles."
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} usable-time? [at]
  (or (instance? java.util.Date at)
      (and (instance? Instant at)
           (not (.isBefore ^Instant at (Instant/ofEpochMilli Long/MIN_VALUE)))
           (not (.isAfter ^Instant at (Instant/ofEpochMilli Long/MAX_VALUE))))))

(defn- ^{:stratum 0} cleared? [start observation]
  (and start
       (= :retryable (:dependency/retryability observation))
       (< (inst-ms (:dependency/observed-at observation)) (inst-ms start))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} join
  "An older delivery cannot evict a newer failure or reopen a cleared one."
  [size prior incoming]
  (let [observation (first (:dependency/observations incoming))
        retained (:dependency/observations prior)]
    (if (cleared? (:dependency/probe-started-at prior) observation)
      prior
      (let [ordered (sort-by (comp inst-ms :dependency/observed-at) (conj retained observation))
            window (vec (take-last size ordered))]
        (assoc prior :dependency/observations window
               :dependency/last-observed-at (:dependency/observed-at (peek window)))))))

(defn ^{:stratum 1} check
  "Clear eligible observations even when a later incident has already arrived."
  [state {id :dependency/id start :dependency/probe-started-at end :dependency/recovered-at}]
  (let [entry (get state id)
        previous (:dependency/probe-started-at entry)]
    (if (and (= :external-provider (:dependency/source entry))
             (= id (:dependency/vendor entry))
             (or (nil? previous) (< (inst-ms previous) (inst-ms start))))
      (let [observations (:dependency/observations entry)
            retained (filterv (complement (partial cleared? start)) observations)
            updated (assoc entry :dependency/probe-started-at start :dependency/observations retained)]
        (assoc state id (cond-> updated
                          (not= retained observations) (assoc :dependency/last-recovered-at end))))
      state)))

(comment ::dependency-window)
