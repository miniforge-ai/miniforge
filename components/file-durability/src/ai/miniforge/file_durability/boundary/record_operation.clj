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

(defn- ^{:stratum 0} read-current! [id limit-bytes]
  (when (paths/existing-run id) (file/read! (layout/record-file id) limit-bytes)))

(defn- ^{:stratum 0} reserve-at! [{:record/keys [id bytes]} limit-bytes]
  (let [fresh? (paths/prepare-run! id)
        target (layout/record-file id)
        current (file/read! target limit-bytes)]
    (cond
      current (reply/snapshot :observed current)
      (not fresh?) (reply/snapshot :reserved nil)
      :else (reply/snapshot :created (file/write! target bytes false)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-at! [{:record/keys [id operation]} limit-bytes]
  (when (= :snapshot operation) (lock/verify-snapshot! id))
  (let [bytes (read-current! id limit-bytes)]
    (reply/snapshot (if bytes :observed :missing) bytes)))

(defn- ^{:stratum 1} compare-at! [{:record/keys [id bytes expected]} limit-bytes]
  (let [current (read-current! id limit-bytes)
        observed (reply/snapshot :conflict current)]
    (if (= expected (:record/checksum observed))
      (do (paths/prepare-run! id)
          (reply/snapshot :written (file/write! (layout/record-file id) bytes (some? current))))
      observed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} perform! [{:record/keys [id operation] :as request} limit-bytes]
  (let [create? (contains? #{:reserve :compare-and-write} operation)
        handler (case operation
                  (:read :snapshot) read-at!
                  :reserve reserve-at!
                  (:compare-and-write :compare-bound) compare-at!)]
    (cond
      (not (paths/open-runs! create?)) (reply/snapshot :missing nil)
      (= :snapshot operation) (read-at! request limit-bytes)
      :else (lock/call! id operation (partial handler request limit-bytes)))))

(comment (perform! {:record/id "00000000-0000-0000-0000-000000000000" :record/operation :read} 4096))
