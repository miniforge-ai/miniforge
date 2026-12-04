;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-operation
  "Opaque bytes only: the host validates authority records and chooses monotonic transitions."
  (:require [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.boundary.record-lock :as lock]
            [ai.miniforge.file-durability.boundary.record-paths :as paths]
            [ai.miniforge.file-durability.record-layout :as layout]
            [ai.miniforge.file-durability.record-reply :as reply]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-at! [{:record/keys [id]} limit-bytes]
  (let [bytes (when (paths/existing-run id) (file/read! (layout/record-file id) limit-bytes))]
    (reply/snapshot (if bytes :observed :missing) bytes)))

(defn- ^{:stratum 0} reserve-at! [{:record/keys [id bytes]} limit-bytes]
  (let [fresh? (paths/prepare-run! id)
        target (layout/record-file id)
        current (file/read! target limit-bytes)]
    (cond
      current (reply/snapshot :observed current)
      (not fresh?) (reply/snapshot :reserved nil)
      :else (reply/snapshot :created (file/write! target bytes false)))))

(defn- ^{:stratum 0} compare-at! [{:record/keys [id bytes expected]} limit-bytes]
  (paths/prepare-run! id)
  (let [target (layout/record-file id)
        current (file/read! target limit-bytes)
        observed (reply/snapshot :conflict current)]
    (if (= expected (:record/checksum observed))
      (reply/snapshot :written (file/write! target bytes (some? current)))
      observed)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} operations
  {:read read-at!
   :reserve reserve-at!
   :compare-and-write compare-at!})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} perform! [{:record/keys [id operation] :as request} limit-bytes]
  (if (paths/open-runs! (not= :read operation))
    (lock/call! id (partial (get operations operation) request limit-bytes))
    (reply/snapshot :missing nil)))

(comment (keys operations))
