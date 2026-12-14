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
  "What each attempt at a stage produced, kept outside the run's state: one
   file per attempt, written once. The state holds the content hash, so a
   result that was lost or changed since is refused when it is read. Plain
   try: this component has no slingshot dependency (rule 211)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.pipeline-run-store.refusal :refer [refusal]]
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

(defn- ^{:stratum 0} not-storable [stage-id number]
  (refusal :invalid-input :result/not-storable {:stage stage-id :attempt number}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} results
  "The results of the execution in `state`, by stage id and attempt number."
  [dir {:run/keys [execution-id] :as state}]
  (ledger-store/file-ledger (io/file (run-directory dir state) (str execution-id))))

(defn- ^{:stratum 1} hashed
  "The content hash of `result`, or the refusal when it has none."
  [stage-id number result]
  (try
    (content-hash/content-hash result)
    (catch IllegalArgumentException _
      (not-storable stage-id number))))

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
  "Store the `result` of an attempt at a stage, and return its content hash
   once it is on disk. Refused when EDN cannot hold the result, and when
   the attempt has one already."
  [dir state {stage-id :stage/id :attempt/keys [number]} result]
  (anomaly/let-ok [content-hash (hashed stage-id number result)]
    (let [written (ledger/write-entry! (results dir state) [stage-id number] nil result)]
      (cond
        (not (anomaly/anomaly? written))
        content-hash

        (= :encode (get-in written [:anomaly/data :ledger/operation]))
        (not-storable stage-id number)

        (= :conflict (:anomaly/type written))
        (refusal :conflict :result/exists {:stage stage-id :attempt number})

        :else
        written))))

(defn ^{:stratum 2} stored
  "The result of the last attempt at stage `stage-id`, or nil when `state`
   records none. An anomaly when it cannot be read, or is not the one that
   `state` recorded."
  [dir state stage-id]
  (let [{:attempt/keys [number result-hash]} (peek (get-in state [:run/stages stage-id :stage/attempts]))]
    (when result-hash
      (anomaly/let-ok [found (ledger/read-entry (results dir state) [stage-id number])]
        (let [result (:ledger/entry found)]
          (if (= result-hash (content-hash/content-hash result))
            result
            (refusal :unavailable :result/not-as-recorded {:stage stage-id :attempt number})))))))

(comment
  (stored (io/file "/tmp/results") {:run/stages {}} (random-uuid)))
