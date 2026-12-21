;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-targets
  "Targets for the publication storage fixture's tests: its checks, its
   outcomes, and storages whose answers are changed."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as sut]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage])
  (:import
   [java.util.concurrent CountDownLatch Semaphore]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} checks
  #{:check/unstored-record-absent :check/records-read-back :check/rewrite-refused
    :check/one-creator-wins})

(def ^{:stratum 0} down (anomaly/anomaly :unavailable "storage is down" {}))

(defn ^{:stratum 0} outcomes
  "The checks each target from `make-target` gave each outcome."
  [make-target]
  (update-vals (group-by :check/outcome (sut/run-publication-conformance {:make-target make-target}))
               #(set (map :check/id %))))

(defn ^{:stratum 0} answering
  "`target`, whose calls named in `via` are answered by the function there,
   given the storage and the call's arguments."
  [target via]
  (let [call (fn [op f args] (apply (get via op f) target args))]
    (reify storage/PublicationStorage
      (create-record! [_ id record] (call :create storage/create-record! [id record]))
      (read-record [_ id] (call :read storage/read-record [id]))
      (record-ids [_] (call :ids storage/record-ids [])))))

(defn ^{:stratum 0} copied [record]
  (some-> ^bytes record aclone))

(defn ^{:stratum 0} over-map
  "Storage over `records`, an atom holding a map. `create` answers a call,
   given `records` and the call's arguments. `read` makes the answer to a
   read from the array in the map."
  [records create read]
  (reify storage/PublicationStorage
    (create-record! [_ id record] (create records id record))
    (read-record [_ id] (read (get @records id)))
    (record-ids [_] (vec (keys @records)))))

(defn ^{:stratum 0} create-in [records id record]
  (if (contains? (first (swap-vals! records #(merge {id record} %))) id) :exists :created))

(defn ^{:stratum 0} replace-in [records id record]
  (swap! records assoc id record)
  :created)

(defn ^{:stratum 0} hold-until!
  "Take `lock` and keep it until `release` is counted down, deaf to
   interrupts, as a call blocked on I/O is."
  [^Semaphore lock ^CountDownLatch release]
  (.acquireUninterruptibly lock)
  (while (not (try (.await release) true (catch InterruptedException _ false))))
  (.release lock))

(defn ^{:stratum 0} read-under
  "A `read` that waits for `lock` first."
  [^Semaphore lock s id]
  (.acquireUninterruptibly lock)
  (try (storage/read-record s id) (finally (.release lock))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} copying
  "A `create` for `over-map` that stores a copy, as `create` stores one."
  [create]
  (fn [records id record] (create records id (copied record))))

(defn ^{:stratum 1} over
  "A target over `held`, which its hooks treat as the records, whose
   answers `via` changes."
  [held via]
  (let [down? (atom false)
        refuse-when-down (fn [f] #(if @down? down (apply f %&)))
        reachable (answering held {:create (refuse-when-down storage/create-record!)
                                   :read (refuse-when-down storage/read-record)
                                   :ids (refuse-when-down storage/record-ids)})
        changed (answering reachable via)]
    {:storage changed
     :reopen (constantly changed)
     :disconnect! #(reset! down? true)}))

(defn ^{:stratum 1} create-holding
  "A `create` that, off the `runner` thread, first holds `lock` until
   `release` is counted down."
  [runner lock release s id record]
  (when-not (= runner (Thread/currentThread)) (hold-until! lock release))
  (storage/create-record! s id record))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} target
  "A target over the in-memory storage, whose answers `via` changes."
  [via]
  (over (sut/memory-publication-storage) via))
