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
            [ai.miniforge.artifact.publication-targets :refer [checks copied copying create-in down outcomes over over-map replace-in target]]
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
    (disj checks :check/unstored-record-absent)]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-broken-storage-fails-its-checks-test
  (with-redefs [codec/maximum-bytes 1024]
    (doseq [[fault make-target failed] broken-targets]
      (testing fault
        (is (= failed (:check/failed (outcomes make-target))))))))
