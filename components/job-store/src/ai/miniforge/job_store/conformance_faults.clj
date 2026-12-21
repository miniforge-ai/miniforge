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
(ns ai.miniforge.job-store.conformance-faults
  "Conformance checks for what a durable adapter meets: an append cut off
   between its event and its run, a create cut off at each of its writes,
   a store whose every write loses a race, and a reopen. They run when the
   harness can cause each one."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.conformance :as conformance]
   [ai.miniforge.job-store.conformance-scenario :as sc]
   [ai.miniforge.job-store.interface.protocol :as store]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} contention-timeout-ms
  "How long the contention check waits for a create before counting it as hung."
  10000)

(defn- ^{:stratum 0} snapshot
  "What the store answers for `run-ids` and `scopes`."
  [s run-ids scopes]
  {:runs (mapv #(store/read-run s %) run-ids)
   :histories (mapv #(store/run-history s %) run-ids)
   :uncommitted (mapv #(store/uncommitted-events s %) run-ids)
   :lists (mapv #(store/list-runs s %) scopes)})

(defn- ^{:stratum 0} cut-off-stores
  "`[refusal store]` for each `n` from 1 at which `(cut-off-at n)` refuses
   to create `submission`, up to the first `n` at which it succeeds."
  [cut-off-at submission]
  (loop [n 1 refused []]
    (let [s (cut-off-at n)
          result (store/create-run! s submission)]
      (if (and (anomaly/anomaly? result) (< n 64))
        (recur (inc n) (conj refused [result s]))
        refused))))

(defn- ^{:stratum 0} cut-off-outcome
  "For a store whose create was refused: the refusal, what read and the
   listings show, two retries' `created?`, and whether each listing then
   holds the first retry's run alone and reading its id returns it."
  [retries [refusal s]]
  (let [scopes [["tenant-a"] ["tenant-a" "alice"]]
        before [(sc/outcome identity refusal) (sc/outcome identity (store/read-run s (sc/id 1)))
                (conformance/listed-ids s scopes)]
        results (mapv #(store/create-run! s %) retries)
        run (get-in results [0 :job-store/run])
        after [(= [[(:run/id run)] [(:run/id run)]] (conformance/listed-ids s scopes))
               (= run (:job-store/run (store/read-run s (:run/id run))))]]
    (conj before (mapv #(sc/outcome :job-store/created? %) results) after)))

(defn- ^{:stratum 0} crash-checks
  "An append cut off after its event was written: the run is unchanged, the
   event is reported uncommitted, and another event at that revision commits."
  [s crash!]
  (store/create-run! s (sc/submission ["tenant-a" "carol"] "key-1" :a 5))
  (let [[run] (conformance/appended s (sc/id 5) 0 (take 1 sc/path))
        orphan (:run/history-hash (job-run/transition run (second sc/path)))
        _ (crash! s run (second sc/path))
        cut-off [(sc/outcome :job-store/run (store/read-run s (sc/id 5))) (store/uncommitted-events s (sc/id 5))]
        [winner] (conformance/appended s (sc/id 5) 1 [sc/cancel])]
    [(sc/check :crash/run-unchanged-and-event-uncommitted [run [orphan]] cut-off)
     (sc/check :crash/orphan-does-not-block-the-winner [(job-run/transition run sc/cancel) [orphan]]
               [winner (store/uncommitted-events s (sc/id 5))])
     (sc/check :crash/history-still-replays [(first sc/path) sc/cancel]
               (:job-store/events (store/run-history s (sc/id 5))))]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reopen-check
  "The store answers the same after `reopen`."
  [s reopen]
  (let [run-ids (map sc/id [1 4 6 10])
        scopes [["tenant-a"] ["tenant-a" "alice"] ["tenant-b"]]]
    (sc/check :durable/survives-a-reopen (snapshot s run-ids scopes) (snapshot (reopen s) run-ids scopes))))

(defn- ^{:stratum 1} cut-off-check
  "A create cut off at each of its writes: it is refused, and nothing reads
   or lists the run. Two retries, each with a fresh run id as a service
   sends one, finish the create; then each listing holds the run once."
  [cut-off-at]
  (let [submission (sc/submission ["tenant-a" "alice"] "key-1" :a 1)
        retries (mapv (partial sc/submission ["tenant-a" "alice"] "key-1" :a) [2 3])
        outcomes (mapv (partial cut-off-outcome retries) (cut-off-stores cut-off-at submission))
        expected [[:refused :anomalies.job-store/store-unavailable] [:refused :anomalies.job-store/run-not-found]
                  [[] []] [true false] [true true]]]
    (sc/check :crash/create-cut-off-at-each-write (vec (repeat (max 1 (count outcomes)) expected)) outcomes)))

(defn- ^{:stratum 1} contention-check
  "A create on a store whose every write loses a race gives up as
   `store-unavailable` within `contention-timeout-ms`, rather than retrying
   forever."
  [contended]
  (let [s (contended)
        create (future (sc/outcome identity (store/create-run! s (sc/submission ["tenant-a"] "key-1" :a 1))))
        outcome (deref create contention-timeout-ms :timed-out)]
    (future-cancel create)
    (sc/check :contention/create-gives-up [:refused :anomalies.job-store/store-unavailable] outcome)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-adapter
  "See `interface/check-adapter`."
  [{:keys [build reopen crash! cut-off-at contended]}]
  (let [s (build)]
    (cond-> (conformance/check-adapter {:build (constantly s)})
      crash! (into (crash-checks s crash!))
      cut-off-at (conj (cut-off-check cut-off-at))
      contended (conj (contention-check contended))
      reopen (conj (reopen-check s reopen)))))
