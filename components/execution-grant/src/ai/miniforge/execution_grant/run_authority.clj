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

(defn- ^{:stratum 0} tombstone [request {:authority/keys [attempt]}]
  (codec/normalize (cond-> (assoc request :authority/state :full-stop)
                     attempt (assoc :authority/fenced-attempt attempt))))

(defn- ^{:stratum 0} new-attempt [generation]
  {:workflow/attempt-id (random-uuid)
   :authority/fence-generation (inc generation)})

(defn- ^{:stratum 0} acknowledged [record status content reply]
  (if (and (= status (:record/status reply)) (= content (:record/content reply)))
    record
    (storage/failure (:workflow-run/id record) :fault :run/write-failed)))

(defn- ^{:stratum 0} active-record [id digest now]
  (cond-> {:workflow-run/id id :authority/state :active :authority/created-at now}
    digest (assoc :workflow/identity-digest digest)))

(defn- ^{:stratum 0} exact-identity [id digest record]
  (if (and (some? record) (not= digest (:workflow/identity-digest record)))
    (storage/failure id :unauthorized :run/identity-mismatch)
    record))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} current [root id digest]
  (anomaly/let-ok [observed (storage/observe! root id)
                   record (exact-identity id digest (:authority/record observed))]
    (or record (storage/failure id :unauthorized :run/not-registered))))

(defn- ^{:stratum 1} registered [id digest reply]
  (anomaly/let-ok [retained (storage/decode id reply)
                   record (exact-identity id digest retained)]
    (if (stopped? record) (storage/failure id :unauthorized :run/stopped) record)))

(defn- ^{:stratum 1} publish! [root record observed]
  (let [id (:workflow-run/id record)
        expected (get observed :record/checksum :absent)
        operation (if (stopped? record) :compare-and-write :compare-bound)]
    (anomaly/let-ok [content (storage/encode record)
                     reply (storage/compare-and-write! root id expected content operation)]
      (acknowledged record :written content reply))))

(defn- ^{:stratum 1} successor [id record expected]
  (let [owner (get record :authority/attempt :authority/unowned)
        generation (get owner :authority/fence-generation 0)]
    (cond
      (nil? record) (storage/failure id :unauthorized :run/not-registered)
      (stopped? record) (storage/failure id :unauthorized :run/stopped)
      (not= owner expected) (storage/failure id :conflict :run/attempt-mismatch)
      (= Long/MAX_VALUE generation) (storage/failure id :fault :run/generation-exhausted)
      :else (assoc record :authority/attempt (new-attempt generation)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} register! [root id digest now]
  (let [record (codec/normalize (active-record id digest now))]
    (anomaly/let-ok [content (storage/encode record)
                     reply (storage/reserve! root id content)]
      (case (:record/status reply)
        :created (acknowledged record :created content reply)
        :observed (registered id digest reply)
        :reserved (storage/failure id :unauthorized :run/not-registered)
        (storage/failure id :fault :run/write-failed)))))

(defn ^{:stratum 2} transfer! [root id digest expected]
  (anomaly/let-ok [observed (storage/observe! root id)
                   record (exact-identity id digest (:authority/record observed))
                   next-record (successor id record expected)]
    (publish! root next-record observed)))

(defn ^{:stratum 2} stop! [root {:keys [workflow-run/id workflow/identity-digest] :as request}]
  (anomaly/let-ok [observed (storage/observe! root id)
                   record (exact-identity id identity-digest (:authority/record observed))]
    (if (stopped? record)
      record
      (publish! root (tombstone request record) observed))))

(comment (stopped? nil))
