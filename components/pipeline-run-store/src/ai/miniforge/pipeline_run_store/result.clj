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
(ns ai.miniforge.pipeline-run-store.result
  "What each attempt at a stage produced, kept outside the run's state. The
   state holds the SHA-256 of the record that has it, so a result that was
   lost or changed since is refused when it is read.

   An attempt has one record, and the next one only when it could not be
   recorded as ended with that: its owner then tries again. Plain try: this
   component has no slingshot dependency (rule 211)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.pipeline-run-store.refusal :refer [explained refusal]]
   [babashka.fs :as fs]
   [clojure.java.io :as io])
  (:import
   [java.io File IOException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-directory
  "Where every execution of the run in `state` keeps its results, each in a
   directory named by its execution id."
  ^File [dir {:run/keys [plan]}]
  (io/file dir (str (:plan/run-id plan))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} execution-directory
  "The results of the execution in `state`, a ledger by stage id and
   attempt number."
  ^File [dir {:run/keys [execution-id] :as state}]
  (io/file (run-directory dir state) (str execution-id)))

(defn ^{:stratum 1} delete-replaced!
  "Delete the results of every execution of the run but the one in `state`.
   What cannot be deleted now is left for the next run to delete."
  [dir {:run/keys [execution-id] :as state}]
  (doseq [^File execution (.listFiles (run-directory dir state))
          :when (not= (str execution-id) (.getName execution))]
    (try
      (fs/delete-tree execution)
      (catch IOException _ nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} write!
  "Store the `result` of an attempt at a stage, and return the hash of its
   record once that is on disk. Refused when EDN cannot hold the result."
  [dir state {stage-id :stage/id :attempt/keys [number]} result]
  (let [directory (execution-directory dir state)
        results   (ledger-store/journal-ledger directory)
        k         [stage-id number]
        about     {:stage stage-id :attempt number}]
    (anomaly/let-ok [earlier (explained :result/not-written about (ledger/read-entry results k))]
      (let [written (ledger/write-entry! results k (:ledger/revision earlier) result)]
        (if (= :encode (get-in written [:anomaly/data :ledger/operation]))
          (refusal :invalid-input :result/not-storable about)
          (anomaly/let-ok [_       (explained :result/not-written about written)
                           records (explained :result/unreadable about (ledger-store/ledger-history directory k))]
            (:history/hash (peek records))))))))

(defn ^{:stratum 2} stored
  "The result of the last attempt at stage `stage-id`, or nil when `state`
   records none. An anomaly when it cannot be read, or is not the one that
   `state` recorded. That one names the directory of the execution's
   results as its :file, and the newest record of the attempt that is
   there, if any, as its :newest-revision."
  [dir state stage-id]
  (let [{:attempt/keys [number result-hash]} (peek (get-in state [:run/stages stage-id :stage/attempts]))
        about {:stage stage-id :attempt number}]
    (when result-hash
      (anomaly/let-ok [records (explained :result/unreadable about
                                          (ledger-store/ledger-history (execution-directory dir state)
                                                                       [stage-id number]))]
        (let [found (first (filter #(= result-hash (:history/hash %)) records))]
          (if found
            (:ledger/entry found)
            (refusal :unavailable :result/not-as-recorded
                     (cond-> (assoc about :file (.getPath (execution-directory dir state)))
                       (seq records) (assoc :newest-revision (:ledger/revision (peek records)))))))))))

(comment
  (stored (io/file "/tmp/results") {:run/stages {}} (random-uuid)))
