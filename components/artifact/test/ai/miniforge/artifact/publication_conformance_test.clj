;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-conformance-test
  "The publication storage fixture: the in-memory fake passes the checks it
   can, and each broken storage fails the checks that cover its fault, and
   no others."
  (:require [ai.miniforge.artifact.interface :as sut]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.artifact.publication-codec :as codec]
            [ai.miniforge.artifact.publication-conformance.trial :as trial]
            [ai.miniforge.artifact.publication-targets :refer [answering checks copied copying create-in down outcomes over over-map replace-in target]]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-check-without-its-hook-is-unrun-test
  (is (= {:check/passed #{:check/unstored-record-absent :check/records-read-back
                          :check/rewrite-refused :check/one-creator-wins}
          :check/unrun #{:check/records-survive-a-restart :check/cut-off-storage-is-an-anomaly
                         :check/write-refused-to-others}}
         (outcomes #(hash-map :storage (sut/memory-publication-storage))))))

(defn- ^{:stratum 0} map-target [create read]
  (over (over-map (atom {}) create read) {}))

(deftest ^{:stratum 0} evidence-holds-no-record-test
  (testing "given a storage that answers every call with the record → no result quotes it"
    (let [answers (constantly "SECRET")
          results (sut/run-publication-conformance
                   {:make-target #(target {:create answers :read answers :ids answers})})]
      (is (not (str/includes? (pr-str results) "SECRET"))))))

(defn- ^{:stratum 0} by-thread
  "A `create` that asks `lost` when another thread stored something under
   the id. The checks race on one thread for each caller, and use one
   thread for all else."
  [lost]
  (let [owners (atom {})]
    (fn [records id record]
      (let [me (Thread/currentThread)
            owner (get (swap! owners #(merge {id me} %)) id)]
        (if (= me owner)
          (create-in records id record)
          (lost records id record))))))

(deftest ^{:stratum 0} a-race-that-does-not-end-fails-in-time-test
  (testing "given a storage that never answers two callers at once → that check fails, and the others run"
    (let [runner (Thread/currentThread)
          create (fn [s id record]
                   (if (= runner (Thread/currentThread)) (storage/create-record! s id record) @(promise)))]
      (with-redefs [trial/race-timeout-ms 20]
        (is (= #{:check/one-creator-wins} (:check/failed (outcomes #(target {:create create})))))))))

(defn- ^{:stratum 0} answers
  "A `create` that stores and then gives `(says answer)`."
  [says]
  (comp says create-in))

(defn- ^{:stratum 0} second-look
  "A target whose storages each find a record only the second time they are
   asked for it."
  []
  (let [{:keys [storage] :as t} (target {})
        open #(let [found (atom #{})]
                (answering storage {:read (fn [s id]
                                            (let [read (storage/read-record s id)]
                                              (if (or (not (bytes? read)) (@found id))
                                                read
                                                (do (swap! found conj id) nil))))}))]
    (assoc t :storage (open) :reopen open)))

(defn- ^{:stratum 0} opening
  "A target whose storages share their records. Each opening asks
   `(make-create records)` for its own `create`. It has no cut-off."
  [make-create]
  (let [records (atom {})
        open #(over-map records (copying (make-create records)) copied)]
    (assoc (target {}) :storage (open) :reopen open :disconnect! nil)))

(defn- ^{:stratum 0} only-own
  "A `create` that knows only the ids it stored itself."
  [_]
  (let [own (atom #{})]
    (fn [records id record]
      (if (contains? (first (swap-vals! own conj id)) id) :exists (replace-in records id record)))))

(defn- ^{:stratum 0} replacing-the-past
  "A `create` that replaces what was there before it was made, and says it
   did not."
  [records]
  (let [past (set (keys @records))]
    (fn [records id record]
      (if (past id)
        (do (replace-in records id record) :exists)
        (create-in records id record)))))

(defn- ^{:stratum 0} blind-to-the-past
  "A target whose reopened storages miss what was stored before."
  []
  (let [{:keys [storage] :as t} (target {})]
    (assoc t :reopen (fn []
                       (let [ids (storage/record-ids storage)
                             past (if (vector? ids) (set ids) #{})]
                         (answering storage {:read (fn [s id] (when-not (past id) (storage/read-record s id)))}))))))

(defn- ^{:stratum 0} others-write
  "A target where another identity stores a record when `makes?` accepts
   whether the id is used, and is answered `(says answer)`."
  [makes? says]
  (let [records (atom {})]
    (assoc (over (over-map records (copying create-in) copied) {})
           :write-as-other! (fn [id record]
                              (if (makes? (contains? @records id))
                                (says (replace-in records id record))
                                sut/publication-write-refused)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} broken-targets
  "What is wrong, a function that makes the target, and the checks it must
   fail."
  [["nothing" #(target {}) nil]
   ["replaces a record"
    #(map-target (copying replace-in) copied)
    #{:check/rewrite-refused :check/one-creator-wins :check/records-survive-a-restart}]
   ["lets every racing caller store"
    #(map-target (copying (by-thread replace-in)) copied)
    #{:check/one-creator-wins}]
   ["calls a lost race a failure"
    #(map-target (copying (by-thread (constantly down))) copied)
    #{:check/one-creator-wins}]
   ["keeps the array it is given" #(map-target create-in copied) #{:check/records-read-back}]
   ["hands out the array it keeps" #(map-target (copying create-in) identity) #{:check/records-read-back}]
   ["says a refused record was created"
    #(target {:create (fn [s id record] (storage/create-record! s id record) :created)})
    #{:check/rewrite-refused :check/one-creator-wins :check/records-survive-a-restart
      :check/cut-off-storage-is-an-anomaly}]
   ["replaces a record and says it did not"
    #(map-target (copying (fn [records id record]
                            (let [answer (create-in records id record)]
                              (replace-in records id record)
                              answer)))
                 copied)
    #{:check/rewrite-refused :check/one-creator-wins :check/records-survive-a-restart}]
   ["says a different record was created"
    #(map-target (copying (fn [records id record]
                            (let [answer (create-in records id record)]
                              (if (= (vec record) (vec (get @records id))) answer :created))))
                 copied)
    #{:check/rewrite-refused :check/one-creator-wins :check/records-survive-a-restart}]
   ["says the same record was created again"
    #(map-target (copying (fn [records id record]
                            (let [answer (create-in records id record)]
                              (if (= (vec record) (vec (get @records id))) :created answer))))
                 copied)
    #{:check/rewrite-refused}]
   ["says a new record was there already"
    #(map-target (copying (answers (constantly :exists))) copied)
    (disj checks :check/unstored-record-absent)]
   ["answers true"
    #(map-target (copying (answers (fn [answer] (or (= :created answer) answer)))) copied)
    (disj checks :check/unstored-record-absent)]
   ["finds a record the second time it is asked"
    second-look
    #{:check/records-read-back :check/rewrite-refused :check/one-creator-wins
      :check/records-survive-a-restart :check/write-refused-to-others}]
   ["knows only what it stored itself"
    #(opening only-own)
    #{:check/one-creator-wins :check/records-survive-a-restart}]
   ["replaces what was stored before it was opened, and says it did not"
    #(opening replacing-the-past)
    #{:check/records-survive-a-restart}]
   ["misses what was stored before it was opened" blind-to-the-past #{:check/records-survive-a-restart}]
   ["forgets at a restart"
    #(assoc (target {}) :reopen sut/memory-publication-storage)
    #{:check/one-creator-wins :check/records-survive-a-restart :check/cut-off-storage-is-an-anomaly}]
   ["remembers that it found nothing"
    #(let [{:keys [storage] :as t} (target {})]
       (assoc t :reopen (fn [] (let [missed (atom #{})]
                                 (answering storage {:read (fn [s id]
                                                             (when-not (@missed id)
                                                               (or (storage/read-record s id)
                                                                   (do (swap! missed conj id) nil))))})))))
    #{:check/records-survive-a-restart}]
   ["cannot hold the largest record"
    #(target {:create (fn [s id record]
                        (if (< 256 (count record)) down (storage/create-record! s id record)))})
    #{:check/records-read-back}]
   ["stores text"
    #(target {:create (fn [s id record]
                        (storage/create-record! s id (.getBytes (String. ^bytes record "UTF-8") "UTF-8")))})
    (disj checks :check/unstored-record-absent :check/cut-off-storage-is-an-anomaly)]
   ["reads what it cannot find as empty"
    #(target {:read (fn [s id] (or (storage/read-record s id) (byte-array 0)))})
    #{:check/unstored-record-absent :check/records-survive-a-restart :check/write-refused-to-others}]
   ["lists an id it was asked about"
    #(let [asked (atom [])]
       (target {:read (fn [s id] (swap! asked conj id) (storage/read-record s id))
                :ids (fn [s] (let [ids (storage/record-ids s)]
                             (cond-> ids (vector? ids) (into (distinct @asked)))))}))
    #{:check/unstored-record-absent :check/records-read-back :check/rewrite-refused
      :check/records-survive-a-restart}]
   ["lists nothing"
    #(target {:ids (constantly [])})
    #{:check/records-read-back :check/rewrite-refused :check/records-survive-a-restart
      :check/cut-off-storage-is-an-anomaly}]
   ["reads a record it cannot reach as absent"
    #(target {:read (fn [s id] (let [read (storage/read-record s id)] (when (bytes? read) read)))})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["lists nothing when it cannot reach its records"
    #(target {:ids (fn [s] (let [ids (storage/record-ids s)] (if (vector? ids) ids [])))})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["lists its ids as a set"
    #(target {:ids (fn [s] (let [ids (storage/record-ids s)] (cond-> ids (vector? ids) set)))})
    #{:check/unstored-record-absent :check/records-read-back :check/rewrite-refused
      :check/records-survive-a-restart}]
   ["knows a record is there when it cannot reach it"
    #(let [known (atom #{})]
       (target {:create (fn [s id record]
                          (let [answer (storage/create-record! s id record)]
                            (cond
                              (keyword? answer) (do (swap! known conj id) answer)
                              (@known id) :exists
                              :else answer)))}))
    #{:check/cut-off-storage-is-an-anomaly}]
   ["queues a new record it cannot store"
    #(let [known (atom #{})]
       (target {:create (fn [s id record]
                          (let [answer (storage/create-record! s id record)]
                            (cond
                              (keyword? answer) (do (swap! known conj id) answer)
                              (@known id) answer
                              :else :created)))}))
    #{:check/cut-off-storage-is-an-anomaly}]
   ["is never cut off, though one opened since is"
    #(let [{:keys [storage] :as t} (target {})]
       (assoc t :storage (sut/memory-publication-storage) :reopen (constantly storage)))
    #{:check/one-creator-wins :check/records-survive-a-restart :check/cut-off-storage-is-an-anomaly}]
   ["says it stored what it could not"
    #(target {:create (fn [s id record]
                        (let [answer (storage/create-record! s id record)]
                          (if (keyword? answer) answer :created)))})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["lets another identity replace a record" #(others-write true? identity) #{:check/write-refused-to-others}]
   ["lets another identity store a record" #(others-write false? identity) #{:check/write-refused-to-others}]
   ["says it refused a record it replaced"
    #(others-write true? (constantly sut/publication-write-refused))
    #{:check/write-refused-to-others}]
   ["says it refused a record it stored"
    #(others-write false? (constantly sut/publication-write-refused))
    #{:check/write-refused-to-others}]
   ["does not say what became of another identity's rewrite"
    #(let [{:keys [storage] :as t} (target {})]
       (assoc t :write-as-other! (fn [id _] (if (storage/read-record storage id) :timeout sut/publication-write-refused))))
    #{:check/write-refused-to-others}]
   ["does not say what became of another identity's new record"
    #(let [{:keys [storage] :as t} (target {})]
       (assoc t :write-as-other! (fn [id _] (if (storage/read-record storage id) sut/publication-write-refused :timeout))))
    #{:check/write-refused-to-others}]
   ["is never reachable" #(let [{:keys [disconnect!] :as t} (target {})] (disconnect!) t) checks]
   ["throws" #(throw (ex-info "down" {})) checks]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-broken-storage-fails-its-checks-test
  (with-redefs [codec/maximum-bytes 1024]
    (doseq [[fault make-target failed] broken-targets]
      (testing fault
        (is (= failed (:check/failed (outcomes make-target))))))))
