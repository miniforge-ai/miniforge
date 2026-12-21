;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-inventory
  "Enumerate immutable records without silently dropping corrupt or vanished entries."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.artifact.publication-boundary :as boundary]
            [ai.miniforge.artifact.publication-read :as publication-read]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} collect-record [storage records id]
  (let [record (publication-read/read-record storage id)]
    (cond
      (anomaly/anomaly? record) (reduced record)
      (nil? record) (reduced (boundary/failure :fault :publication/read-failed id))
      :else (conj records record))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-records [storage]
  (let [ids (storage/record-ids storage)]
    (cond
      (anomaly/anomaly? ids) ids
      (vector? ids) (reduce (partial collect-record storage) [] ids)
      :else (boundary/failure :fault :publication/read-failed nil))))

(comment
  ::immutable-inventory)
