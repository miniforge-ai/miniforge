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
(ns ai.miniforge.agent-environment.journal-peer
  "A second process writing a journal ledger, for `journal-process-test`.
   `-main dir ready go n` writes `ready`, waits for `go`, then changes one
   key `n` times, or until it is killed when `n` is 0, and prints how many
   changes the ledger acknowledged."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} k
  [#uuid "00000000-0000-0000-0000-00000000000a"
   #uuid "00000000-0000-0000-0000-00000000000b"
   #uuid "00000000-0000-0000-0000-00000000000c"])

(def ^{:stratum 0} poll-ms
  "How often a waiting process looks for its signal file."
  5)

(defn ^{:stratum 0} bump-by
  "The change `writer` makes to an entry: count up, and name the writer."
  [writer entry]
  (-> entry (update :count (fnil inc 0)) (assoc :last-writer writer)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} await-file!
  [file]
  (while (not (.exists (io/file file)))
    (Thread/sleep ^long poll-ms)))

(defn ^{:stratum 1} changes!
  "`n` changes of `k` by `writer` through store `s`, endless for 0: each
   the change, or the anomaly `ledger/change!` returned."
  [s writer n]
  (let [one #(ledger/change! s k (partial bump-by writer))]
    (if (zero? n) (repeatedly one) (repeatedly n one))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  [dir ready go n]
  (spit ready "")
  (await-file! go)
  (println (count (remove anomaly/anomaly? (changes! (env/journal-ledger dir) :peer (parse-long n)))))
  (shutdown-agents))
