;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.dependency-window
  "Keep bounded observations and provider cutoffs across engine cycles."
  (:require [ai.miniforge.failure-classifier.interface :as failure]
            [ai.miniforge.reliability.dependency-health :as health])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} instant [at]
  (cond
    (instance? java.sql.Timestamp at) (.toInstant ^java.sql.Timestamp at)
    (instance? java.util.Date at) (Instant/ofEpochMilli (inst-ms at))
    (instance? Instant at) at))

(defn- ^{:stratum 0} observations [entry]
  (concat (::reserve entry) (:dependency/observations entry)))

(defn- ^{:stratum 0} retain
  "Keep the newest N visible. A delayed probe may expose older failures
   that it cannot clear. Retain at most N such failures across both vectors."
  [size entry ordered]
  (let [visible (vec (take-last size ordered))
        free (- size (count (remove ::eligible visible)))
        displaced (drop-last size ordered)
        reserve (take-last free (remove ::eligible displaced))]
    (assoc entry ::reserve (vec reserve) :dependency/observations visible)))

(defn- ^{:stratum 0} provider [item]
  (when (and (= :external-provider (:failure/source item))
             (= :retryable (:dependency/retryability item)))
    (:failure/vendor item)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} usable-time? [at]
  (when-let [^Instant t (instant at)]
    (and (not (.isBefore t (Instant/ofEpochMilli Long/MIN_VALUE)))
         (not (.isAfter t (Instant/ofEpochMilli Long/MAX_VALUE))))))

(defn ^{:stratum 1} record
  [config now [rows cutoffs :as state] item]
  (let [vendor (provider item)
        cutoff (get cutoffs vendor)
        at (:dependency/observed-at item)]
    (if (and cutoff (< (inst-ms at) cutoff))
      state
      (if-let [[id incoming] (first (health/apply-signals {} [item] [] config now))]
        (let [prior (get rows id)
              observation (assoc (first (:dependency/observations incoming)) ::eligible vendor)
              ordered (sort-by (comp inst-ms :dependency/observed-at)
                               (concat (observations prior) [observation]))
              entry (assoc (merge incoming prior)
                           :dependency/last-observed-at (:dependency/observed-at (last ordered)))]
          [(assoc rows id (retain (:window-size config) entry ordered)) cutoffs])
        state))))

(defn ^{:stratum 1} check
  "A first success only records a cutoff. A later delivery must respect it."
  [size [rows cutoffs :as state] {id :dependency/id start :dependency/probe-started-at
                                  end :dependency/recovered-at}]
  (let [ms (inst-ms start)
        prior (get cutoffs id)]
    (if (and (failure/valid-dependency-vendor? id) (or (nil? prior) (< prior ms)))
      (let [entry (get rows id)
            active (observations entry)
            cleared? #(and (= id (::eligible %)) (< (inst-ms (:dependency/observed-at %)) ms))
            retained (remove cleared? active)
            updated (cond-> entry
                      (some cleared? active) (assoc :dependency/last-recovered-at end))]
        [(cond-> rows
           updated (assoc id (retain size updated retained)))
         (assoc cutoffs id ms)])
      state)))

(comment ::dependency-window)
