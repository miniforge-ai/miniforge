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
(ns ai.miniforge.cli.catalog.command
  "Command boundary for the catalog implementation loop."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [ai.miniforge.cli.catalog.cycle :as cycle]
            [ai.miniforge.cli.catalog.attempt :as attempt]
            [ai.miniforge.cli.catalog.evidence :as evidence]
            [ai.miniforge.cli.catalog.factory :as factory]
            [ai.miniforge.cli.catalog.github :as github]
            [ai.miniforge.cli.catalog.publisher :as publisher]
            [ai.miniforge.cli.catalog.runtime :as runtime]
            [ai.miniforge.cli.catalog.retry :as retry]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.cli.catalog.worker :as worker]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} checkpoint! [root config ledger _record _candidate]
  (state/persist! root config ledger))

(defn ^{:stratum 0} plan! [source run-url config candidate now]
  (state/verify-source! source config)
  (state/execute! source "git" "fetch" "origin" (:source-branch config))
  (let [baseline (state/execute! source "git" "rev-parse" "FETCH_HEAD^{commit}")]
    (factory/planned-attempt config candidate baseline run-url now)))

(defn ^{:stratum 0} published! [root source config record]
  (runtime/request-review! root source config (:ledger (state/snapshot root config)) record))

(defn ^{:stratum 0} find-pr! [source config record]
  (if (:pr_number record)
    (github/read-pr source config record)
    (github/find-pr source config (:branch record))))

(defn ^{:stratum 0} write-outputs! [record]
  (when-let [path (System/getenv "GITHUB_OUTPUT")]
    (let [values (select-keys record [:id :status :baseline_commit :head_commit :pr_number :experiment_passed])]
      (doseq [[key value] values] (spit path (str (name key) "=" value "\n") :append true)))))

(defn ^{:stratum 0} complete! [{:keys [opts]}]
  (let [config (state/configuration)
        root (:state opts)
        source (:source opts)
        _ (state/verify-source! root config)
        ledger (:ledger (state/snapshot root config))
        record (first (filter #(= (:id opts) (:id %)) (:attempts ledger)))
        baseline (state/json-file (str (:receipts opts) "/baseline/baseline.json") nil)
        candidate (state/json-file (str (:receipts opts) "/candidate/candidate.json") nil)
        passed (evidence/improved? record baseline candidate)
        verified (assoc record :experiment_passed (boolean passed) :experiment {:baseline baseline :candidate candidate})]
    (when (= "pr_open" (:status record))
      (runtime/save! root config (attempt/record-attempt ledger verified) verified)
      (if passed
        (runtime/advance! root source ledger config verified (github/read-pr source config verified))
        (runtime/terminal! root source config ledger verified (github/read-pr source config verified)
                           (evidence/failure-reason record baseline candidate))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} effects [root source config request-path]
  (let [run-url (get (System/getenv) "OSS_RUN_URL" "")]
    {:now runtime/now
     :plan (partial plan! source run-url)
     :checkpoint (partial checkpoint! root config)
     :execute (partial worker/enqueue! request-path (System/getenv "GITHUB_OUTPUT"))
     :published (partial published! root source config)
     :find-pr (partial find-pr! source config)
     :recover (partial runtime/recover! root source config)
     :advance-pr (partial runtime/advance! root source)
     :save (partial runtime/save! root config)}))

(defn ^{:stratum 1} publish! [{:keys [opts]}]
  (let [config (state/configuration)
        root (:state opts)
        source (:source opts)
        _ (state/verify-source! root config)
        ledger (:ledger (state/snapshot root config))
        record (state/checked [:map [:id :string]] (first (filter #(= (:id opts) (:id %)) (:attempts ledger))))
        signed (volatile! (:signed_head record))
        checkpoint! (fn [sha]
                      ;; The remote can accept a checkpoint even if its response never arrives.
                      (vreset! signed sha)
                      (state/persist! root config (attempt/record-attempt ledger (assoc record :signed_head sha))))
        observed (if (= "running" (:status record))
                   (publisher/publish! config source record (state/json-file (:result opts) nil) (:bundle opts) checkpoint!)
                   record)
        outcome (cond-> observed @signed (assoc :signed_head @signed))]
    (runtime/save! root config (attempt/record-attempt ledger outcome) outcome)
    (when (and (= "pr_open" (:status outcome)) (not= "pr_open" (:status record)))
      (published! root source config outcome))
    (write-outputs! outcome)
    (println (json/generate-string outcome))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} turn! [{:keys [opts]}]
  (let [config (state/configuration)
        root (:state opts)
        source (:source opts)
        _ (state/verify-source! root config)
        snapshot (state/snapshot root config)
        operations (effects root source config (:request opts))
        replay-opts (assoc opts :run-url (get (System/getenv) "OSS_RUN_URL" ""))
        record (cond
                 (not (str/blank? (:fresh-after-id opts))) (retry/fresh! operations config snapshot replay-opts)
                 (not (str/blank? (:retry-id opts))) (retry/retry! operations config snapshot replay-opts)
                 :else (cycle/turn! operations config snapshot))]
    (write-outputs! record)
    (println (json/generate-string record))))
