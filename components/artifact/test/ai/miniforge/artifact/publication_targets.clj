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
  "Every check the fixture runs."
  #{:check/unstored-record-absent :check/records-read-back :check/rewrite-refused
    :check/one-creator-wins})

(def ^{:stratum 0} down
  "What a storage that cannot reach its records answers."
  (anomaly/anomaly :unavailable "storage is down" {}))

(def ^{:stratum 0} small-record-bytes
  "The most bytes `small-only` stores: as many as a trial's `record` has."
  256)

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

(defn ^{:stratum 0} copied
  "A copy of `record`, or nil."
  [record]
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

(defn ^{:stratum 0} create-in
  "Store `record` under `id` in `records` unless one is there: `:created`
   or `:exists`."
  [records id record]
  (if (contains? (first (swap-vals! records #(merge {id record} %))) id) :exists :created))

(defn ^{:stratum 0} replace-in
  "Store `record` under `id` in `records`, over what is there: `:created`."
  [records id record]
  (swap! records assoc id record)
  :created)

(defn ^{:stratum 0} always-created
  "A `create` that stores as the storage does, and answers `:created`."
  [s id record]
  (storage/create-record! s id record)
  :created)

(defn ^{:stratum 0} store-as-text
  "A `create` that stores the record's bytes read as UTF-8 text."
  [s id ^bytes record]
  (storage/create-record! s id (.getBytes (String. record "UTF-8") "UTF-8")))

(defn ^{:stratum 0} read-or-empty
  "A `read` that finds an empty record where there is none."
  [s id]
  (or (storage/read-record s id) (byte-array 0)))

(defn ^{:stratum 0} read-noting
  "A `read` that adds each id it is asked for to `asked`."
  [asked s id]
  (swap! asked conj id)
  (storage/read-record s id))

(defn ^{:stratum 0} ids-and-asked
  "A listing that adds the ids in `asked` to what the storage lists."
  [asked s]
  (let [ids (storage/record-ids s)]
    (cond-> ids (vector? ids) (into (distinct @asked)))))

(defn ^{:stratum 0} ids-as-set
  "A listing given as a set."
  [s]
  (let [ids (storage/record-ids s)]
    (cond-> ids (vector? ids) set)))

(defn ^{:stratum 0} read-second-time
  "A `read` that finds a record only the second time it is asked for it,
   `found` holding the ids asked for once."
  [found s id]
  (let [read (storage/read-record s id)]
    (if (or (not (bytes? read)) (@found id))
      read
      (do (swap! found conj id) nil))))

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
     :disconnect! (partial reset! down? true)}))

(defn ^{:stratum 1} small-only
  "A `create` that cannot store a record over `small-record-bytes`."
  [s id record]
  (if (< small-record-bytes (count record)) down (storage/create-record! s id record)))

(defn ^{:stratum 1} create-holding
  "A `create` that, off the `runner` thread, first holds `lock` until
   `release` is counted down."
  [runner lock release s id record]
  (when-not (= runner (Thread/currentThread)) (hold-until! lock release))
  (storage/create-record! s id record))

(defn ^{:stratum 1} replace-quietly
  "A `create` that answers as `create-in`, and replaces the record anyway
   when one was there. In a race, a caller that lost then writes last."
  [records id record]
  (let [answer (create-in records id record)]
    (when (= :exists answer) (replace-in records id record))
    answer))

(defn ^{:stratum 1} claims-created
  "A `create` that stores as `create-in`, but answers `:created` when
   `claim?` accepts whether the record stored is the one given."
  [claim? records id record]
  (let [answer (create-in records id record)
        same? (= (vec record) (vec (get @records id)))]
    (if (claim? same?) :created answer)))

(defn ^{:stratum 1} first-thread-wins
  "A `create` that asks `lost` when another thread stored under the id
   first, `owners` holding the first thread under each id."
  [lost owners records id record]
  (let [me (Thread/currentThread)
        owner (get (swap! owners #(merge {id me} %)) id)]
    (if (= me owner) (create-in records id record) (lost records id record))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} target
  "A target over the in-memory storage, whose answers `via` changes."
  [via]
  (over (sut/memory-publication-storage) via))
