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
(ns ai.miniforge.agent-environment.journal-ledger-writer
  "The child process for the journal ledger's cross-process tests. Both
   modes print `{:ready true}` and wait for a line on stdin. `bump` then
   makes half its `n` changes to the key and prints their `tally`, waits
   for another line, makes the rest and prints theirs. `loop` changes the
   key until the process is killed."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.edn :as edn]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bump-by
  "The change `writer` makes to an entry: count up, and name the writer."
  [writer entry]
  (-> entry (update :count (fnil inc 0)) (assoc :last-writer writer)))

(defn- ^{:stratum 0} failure-reason
  "The reason `result` failed, unless it succeeded or lost a race."
  [result]
  (let [reason (anomaly/subtype result)]
    (when (and (anomaly/anomaly? result) (not= :anomalies.agent-environment/ledger-conflict reason))
      reason)))

(defn- ^{:stratum 0} emit!
  [value]
  (println (pr-str value))
  (flush))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} tally
  "`n` changes of `k` by `writer` through store `s`: `{:landed n :failures
   [reason ...]}`, how many the ledger acknowledged and the reason for each
   failure other than the lost race `ledger/change!` reports once a key
   changes under every attempt."
  [s k writer n]
  (let [results (doall (repeatedly n #(ledger/change! s k (partial bump-by writer))))]
    {:landed (count (remove anomaly/anomaly? results))
     :failures (into [] (keep failure-reason) results)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  [mode dir key-edn & [n]]
  (let [s (env/journal-ledger dir)
        k (edn/read-string key-edn)]
    (emit! {:ready true})
    (read-line)
    (case mode
      "bump" (let [total (parse-long n)
                   half (quot total 2)]
               (emit! (tally s k :writer half))
               (read-line)
               (emit! (tally s k :writer (- total half))))
      "loop" (while true (ledger/change! s k (partial bump-by :writer))))
    (shutdown-agents)))
