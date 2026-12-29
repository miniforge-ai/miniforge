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
    :check/one-creator-wins :check/records-survive-a-restart
    :check/cut-off-storage-is-an-anomaly :check/write-refused-to-others})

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

(defn ^{:stratum 0} claims-stored
  "A `create` that answers `:created` where the storage answers an anomaly."
  [s id record]
  (let [answer (storage/create-record! s id record)]
    (if (keyword? answer) answer :created)))

(defn ^{:stratum 0} guessing
  "A `create` that, where the storage answers an anomaly, answers `known`
   for an id it stored, kept in `stored`, and `unknown` for one it did not.
   Nil passes the anomaly on."
  [known unknown stored s id record]
  (let [answer (storage/create-record! s id record)]
    (cond
      (keyword? answer) (do (swap! stored conj id) answer)
      (@stored id) (or known answer)
      :else (or unknown answer))))

(defn ^{:stratum 0} read-or-empty
  "A `read` that finds an empty record where there is none."
  [s id]
  (or (storage/read-record s id) (byte-array 0)))

(defn ^{:stratum 0} read-bytes-only
  "A `read` that finds nothing where the storage answers an anomaly."
  [s id]
  (let [read (storage/read-record s id)]
    (when (bytes? read) read)))

(defn ^{:stratum 0} read-cached
  "A `read` that answers the record it last read under `id`, kept in
   `cache`, where the storage answers an anomaly."
  [cache s id]
  (let [read (storage/read-record s id)]
    (if (bytes? read)
      (do (swap! cache assoc id read) read)
      (get @cache id read))))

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

(defn ^{:stratum 0} ids-or-none
  "A listing that is empty where the storage answers an anomaly."
  [s]
  (let [ids (storage/record-ids s)]
    (if (vector? ids) ids [])))

(defn ^{:stratum 0} ids-cached
  "A listing that answers the one it last gave, kept in `cache`, where the
   storage answers an anomaly."
  [cache s]
  (let [ids (storage/record-ids s)]
    (if (vector? ids) (reset! cache ids) (or @cache ids))))

(defn ^{:stratum 0} ids-as-set
  "A listing given as a set."
  [s]
  (let [ids (storage/record-ids s)]
    (cond-> ids (vector? ids) set)))

(defn ^{:stratum 0} stored-ids
  "The ids `s` lists, as a set: empty where it lists none."
  [s]
  (let [ids (storage/record-ids s)]
    (if (vector? ids) (set ids) #{})))

(defn ^{:stratum 0} read-unless
  "A `read` that finds nothing under an id in `past`."
  [past s id]
  (when-not (past id) (storage/read-record s id)))

(defn ^{:stratum 0} read-second-time
  "A `read` that finds a record only the second time it is asked for it,
   `found` holding the ids asked for once."
  [found s id]
  (let [read (storage/read-record s id)]
    (if (or (not (bytes? read)) (@found id))
      read
      (do (swap! found conj id) nil))))

(defn ^{:stratum 0} read-remembering-misses
  "A `read` that finds nothing under an id it once found nothing under,
   kept in `missed`."
  [missed s id]
  (when-not (@missed id)
    (or (storage/read-record s id) (do (swap! missed conj id) nil))))

(defn ^{:stratum 0} answer-by-use
  "Another identity's write, answered `used` when `s` reads a record under
   the id and `unused` when it reads none."
  [s used unused id _]
  (if (storage/read-record s id) used unused))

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
     :disconnect! (partial reset! down? true)
     :write-as-other! (constantly sut/publication-write-refused)}))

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

(defn ^{:stratum 1} replace-past
  "A `create` that replaces a record under an id in `past`, and answers
   `:exists`. It stores under any other id as `create-in` does."
  [past records id record]
  (if (past id)
    (do (replace-in records id record) :exists)
    (create-in records id record)))

(defn ^{:stratum 1} write-as-other
  "Another identity's write to `records`: stored and answered `(says
   answer)` when `makes?` accepts whether the id is used, else refused."
  [makes? says records id record]
  (if (makes? (contains? @records id))
    (says (replace-in records id record))
    sut/publication-write-refused))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} target
  "A target over the in-memory storage, whose answers `via` changes."
  [via]
  (over (sut/memory-publication-storage) via))
