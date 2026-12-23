;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.agent-environment.journal-ledger-process-test
  "The journal ledger shared by processes: a second JVM writes the same
   journal as the test, or is killed while writing it."
  (:require
   [ai.miniforge.agent-environment.file-ledger-processes :as processes]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.journal-ledger-writer :as writer]
   [ai.miniforge.ledger-store.interface.faults :as ledger-faults]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} writer-ns "ai.miniforge.agent-environment.journal-ledger-writer")

(def ^{:stratum 0} changes
  "Changes each process makes to the one key in the race."
  200)

(def ^{:stratum 0} records-before-kill
  "Records the writer must have published before it is killed."
  20)

(def ^{:stratum 0} advance-timeout-ms
  "How long a writer still running may take to publish one more record."
  10000)

(defn- ^{:stratum 0} first-absent
  "The first revision from `from` with no record file under `dir`, found by
   name, since a listing taken during a write may omit a file it then shows
   a later one past; nil if the writer keeps ahead of the search for
   `timeout-ms`."
  [dir from timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop [revision from]
      (cond
        (not (.exists (ledger-faults/journal-record-file dir processes/k revision))) revision
        (< deadline (System/currentTimeMillis)) nil
        :else (recur (inc revision))))))

(def ^{:stratum 0} killed-exit
  "The exit status of a process ended by SIGKILL: 128 plus signal 9."
  137)

(def ^{:stratum 0} poll-ms
  "How often the test looks for the killed writer's records."
  5)

(defn- ^{:stratum 0} bounded
  "`(f)` within the writer step timeout, or `:test/timed-out`: a write that
   blocks on a lock the child holds fails the test, and the test's
   `finally` kills the child, releasing the lock."
  [f]
  (deref (future (f)) processes/step-timeout-ms :test/timed-out))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} appeared?
  "True once `file` exists, false after `timeout-ms`."
  [^File file timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond
        (.exists file) true
        (< deadline (System/currentTimeMillis)) false
        :else (do (Thread/sleep ^long poll-ms) (recur))))))

(deftest ^{:stratum 1} test-two-processes-writing-one-journal-lose-no-write
  (let [dir (processes/temp-dir)
        p (processes/start-writer writer-ns "bump" dir (str changes))
        r (processes/reader-of p)
        s (env/journal-ledger dir)
        half (quot changes 2)]
    (try
      (is (= {:ready true} (processes/next-value r)))
      (processes/release! p)
      (let [ours-first (bounded #(writer/tally s processes/k :test half))
            theirs-first (processes/next-value r)
            _ (processes/release! p)
            ours-second (bounded #(writer/tally s processes/k :test (- changes half)))
            theirs-second (processes/next-value r)
            exit (processes/exit-code p)
            tallies [ours-first theirs-first ours-second theirs-second]
            landed (reduce + (keep :landed tallies))
            records (env/ledger-history dir processes/k)]
        (is (= 0 exit))
        (is (= [[] [] [] []] (mapv :failures tallies)) (pr-str tallies))
        (is (= landed (get-in (peek records) [:ledger/entry :count])))
        (is (= (range 1 (inc landed)) (map :ledger/revision records)))
        (testing "given each process finished half its changes before either went on → their writes interleave"
          (is (< 2 (count (partition-by (comp :last-writer :ledger/entry) records))))))
      (finally (processes/destroy! p)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-writer-killed-mid-run-leaves-a-chain-that-reads-and-extends
  (let [dir (processes/temp-dir)
        p (processes/start-writer writer-ns "loop" dir)]
    (try
      (is (= {:ready true} (processes/next-value (processes/reader-of p))))
      (processes/release! p)
      (is (appeared? (ledger-faults/journal-record-file dir processes/k records-before-kill) processes/step-timeout-ms))
      (let [awaited (first-absent dir records-before-kill advance-timeout-ms)]
        (is (some? awaited) "the writer's next revision is found in time")
        (when awaited
          (is (appeared? (ledger-faults/journal-record-file dir processes/k awaited) advance-timeout-ms)
              "the writer is still publishing records just before it is killed")
          (is (.isAlive p))
          (processes/destroy! p)
          (is (= killed-exit (processes/exit-code p)))
          (let [records (env/ledger-history dir processes/k)
                n (count records)]
            (is (<= awaited n) "the recovered chain keeps every record seen published")
            (is (= (range 1 (inc n)) (map :ledger/revision records)))
            (testing "given the killed writer's lock → released, and the next write appends"
              (is (= {:ledger/revision (inc n)} (bounded #(store/write-entry! (env/journal-ledger dir) processes/k n {:count -1}))))))))
      (finally (processes/destroy! p)))))
