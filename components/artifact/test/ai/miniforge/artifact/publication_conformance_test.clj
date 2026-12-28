;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-conformance-test
  "The publication storage fixture: the in-memory fake passes the checks it
   can, and each broken storage fails the checks that cover its fault, and
   no others."
  (:require [ai.miniforge.artifact.interface :as sut]
            [ai.miniforge.artifact.publication-codec :as codec]
            [ai.miniforge.artifact.publication-conformance.trial :as trial]
            [ai.miniforge.artifact.publication-targets :as tg :refer [answering checks copied copying create-in down outcomes over over-map replace-in target]]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import
   [java.util.concurrent CountDownLatch Semaphore]))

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

(defn- ^{:stratum 0} locking-target
  "A target whose creates off the `runner` thread take its one lock and
   keep it, interrupted or not, until `release` is counted down. Its reads
   wait for the lock."
  [runner release]
  (let [lock (Semaphore. 1)]
    (target {:create (partial tg/create-holding runner lock release) :read (partial tg/read-under lock)})))

(defn- ^{:stratum 0} by-thread
  "A `create` that asks `lost` when another thread stored something under
   the id. The checks race on one thread for each caller, and use one
   thread for all else."
  [lost]
  (partial tg/first-thread-wins lost (atom {})))

(defn- ^{:stratum 0} answers
  "A `create` that stores and then gives `(says answer)`."
  [says]
  (comp says create-in))

(defn- ^{:stratum 0} second-look
  "A target whose storages each find a record only the second time they are
   asked for it."
  []
  (let [{:keys [storage] :as t} (target {})
        open #(answering storage {:read (partial tg/read-second-time (atom #{}))})]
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
  (partial tg/replace-past (set (keys @records))))

(defn- ^{:stratum 0} blind-to-the-past
  "A target whose reopened storages miss what was stored before."
  []
  (let [{:keys [storage] :as t} (target {})]
    (assoc t :reopen #(answering storage {:read (partial tg/read-unless (tg/stored-ids storage))}))))

(defn- ^{:stratum 0} remembering-misses
  "A target whose reopened storages each find nothing again where they
   once found nothing."
  []
  (let [{:keys [storage] :as t} (target {})]
    (assoc t :reopen #(answering storage {:read (partial tg/read-remembering-misses (atom #{}))}))))

(defn- ^{:stratum 0} listing-what-it-was-asked
  "A target that lists each id it was asked to read, stored or not."
  []
  (let [asked (atom [])]
    (target {:read (partial tg/read-noting asked) :ids (partial tg/ids-and-asked asked)})))

(defn- ^{:stratum 0} reopening-what-is-cut-off
  "A target whose storage is never cut off, though the one it reopens is."
  []
  (let [{:keys [storage] :as t} (target {})]
    (assoc t :storage (sut/memory-publication-storage) :reopen (constantly storage))))

(defn- ^{:stratum 0} others-write
  "A target where another identity stores a record when `makes?` accepts
   whether the id is used, and is answered `(says answer)`."
  [makes? says]
  (let [records (atom {})]
    (assoc (over (over-map records (copying create-in) copied) {})
           :write-as-other! (partial tg/write-as-other makes? says records))))

(defn- ^{:stratum 0} vague-to-others
  "A target that answers another identity's write `used` when a record is
   stored under the id, and `unused` when none is."
  [used unused]
  (let [{:keys [storage] :as t} (target {})]
    (assoc t :write-as-other! (partial tg/answer-by-use storage used unused))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-race-that-does-not-end-fails-in-time-test
  (testing "given racing callers that never answer and keep what a read waits for → that check fails in time, and the others run"
    (let [release (CountDownLatch. 1)
          make-target #(locking-target (Thread/currentThread) release)]
      (try
        (with-redefs [trial/race-timeout-ms 20]
          (is (= #{:check/one-creator-wins} (:check/failed (deref (future (outcomes make-target)) 2000 :hung)))))
        (finally (.countDown release))))))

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
    #(target {:create tg/always-created})
    #{:check/rewrite-refused :check/one-creator-wins :check/records-survive-a-restart
      :check/cut-off-storage-is-an-anomaly}]
   ["replaces a record and says it did not"
    #(map-target (copying tg/replace-quietly) copied)
    #{:check/rewrite-refused :check/one-creator-wins :check/records-survive-a-restart}]
   ["says a different record was created"
    #(map-target (copying (partial tg/claims-created false?)) copied)
    #{:check/rewrite-refused :check/one-creator-wins :check/records-survive-a-restart}]
   ["says the same record was created again"
    #(map-target (copying (partial tg/claims-created true?)) copied)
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
   ["remembers that it found nothing" remembering-misses #{:check/records-survive-a-restart}]
   ["cannot hold the largest record" #(target {:create tg/small-only}) #{:check/records-read-back}]
   ["stores text"
    #(target {:create tg/store-as-text})
    (disj checks :check/unstored-record-absent :check/cut-off-storage-is-an-anomaly)]
   ["reads what it cannot find as empty"
    #(target {:read tg/read-or-empty})
    #{:check/unstored-record-absent :check/records-survive-a-restart :check/write-refused-to-others}]
   ["lists an id it was asked about"
    listing-what-it-was-asked
    #{:check/unstored-record-absent :check/records-read-back :check/rewrite-refused
      :check/records-survive-a-restart}]
   ["lists nothing"
    #(target {:ids (constantly [])})
    #{:check/records-read-back :check/rewrite-refused :check/records-survive-a-restart
      :check/cut-off-storage-is-an-anomaly}]
   ["reads a record it cannot reach as absent"
    #(target {:read tg/read-bytes-only})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["lists nothing when it cannot reach its records"
    #(target {:ids tg/ids-or-none})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["answers the record it last read when it cannot reach it"
    #(target {:read (partial tg/read-cached (atom {}))})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["answers the listing it last gave when it cannot reach its records"
    #(target {:ids (partial tg/ids-cached (atom nil))})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["lists its ids as a set"
    #(target {:ids tg/ids-as-set})
    #{:check/unstored-record-absent :check/records-read-back :check/rewrite-refused
      :check/records-survive-a-restart}]
   ["knows a record is there when it cannot reach it"
    #(target {:create (partial tg/guessing :exists nil (atom #{}))})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["queues a new record it cannot store"
    #(target {:create (partial tg/guessing nil :created (atom #{}))})
    #{:check/cut-off-storage-is-an-anomaly}]
   ["is never cut off, though one opened since is"
    reopening-what-is-cut-off
    #{:check/one-creator-wins :check/records-survive-a-restart :check/cut-off-storage-is-an-anomaly}]
   ["says it stored what it could not"
    #(target {:create tg/claims-stored})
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
    #(vague-to-others :timeout sut/publication-write-refused)
    #{:check/write-refused-to-others}]
   ["does not say what became of another identity's new record"
    #(vague-to-others sut/publication-write-refused :timeout)
    #{:check/write-refused-to-others}]
   ["is never reachable" #(let [{:keys [disconnect!] :as t} (target {})] (disconnect!) t) checks]
   ["throws" #(throw (ex-info "down" {})) checks]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-broken-storage-fails-its-checks-test
  (with-redefs [codec/maximum-bytes 1024]
    (doseq [[fault make-target failed] broken-targets]
      (testing fault
        (is (= failed (:check/failed (outcomes make-target))))))))
