;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.run-authority
  "Keep active registration create-only and full stop irreversible."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.run-record :as storage]
            [ai.miniforge.execution-grant.store-codec :as codec]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stopped? [record] (= :full-stop (:authority/state record)))

(defn- ^{:stratum 0} acknowledged [record status content reply]
  (if (and (= status (:record/status reply)) (= content (:record/content reply)))
    record
    (storage/failure (:workflow-run/id record) :fault :run/write-failed)))

(defn- ^{:stratum 0} active-record [id now]
  {:workflow-run/id id :authority/state :active :authority/created-at now})

(defn ^{:stratum 0} current [root id]
  (anomaly/let-ok [observed (storage/observe! root id)]
    (or (:authority/record observed) (storage/failure id :unauthorized :run/not-registered))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} registered [id reply]
  (anomaly/let-ok [record (storage/decode id reply)]
    (if (stopped? record) (storage/failure id :unauthorized :run/stopped) record)))

(defn- ^{:stratum 1} stop-at! [root request observed]
  (let [record (codec/normalize (assoc request :authority/state :full-stop))
        id (:workflow-run/id request)
        expected (get observed :record/checksum :absent)]
    (anomaly/let-ok [content (storage/encode record)
                    reply (storage/compare-and-write! root id expected content)]
      (acknowledged record :written content reply))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} register! [root id now]
  (let [record (codec/normalize (active-record id now))]
    (anomaly/let-ok [content (storage/encode record)
                    reply (storage/reserve! root id content)]
      (case (:record/status reply)
        :created (acknowledged record :created content reply)
        :observed (registered id reply)
        :reserved (storage/failure id :unauthorized :run/not-registered)
        (storage/failure id :fault :run/write-failed)))))

(defn ^{:stratum 2} stop! [root request]
  (anomaly/let-ok [observed (storage/observe! root (:workflow-run/id request))]
    (let [record (:authority/record observed)]
      (if (stopped? record) record (stop-at! root request observed)))))

(comment (stopped? nil))
