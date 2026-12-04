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
(ns ai.miniforge.cli.catalog.fixtures
  (:require [ai.miniforge.cli.catalog.plan :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} source-sha (apply str (repeat 40 "a")))

(def ^{:stratum 0} target-sha (apply str (repeat 40 "b")))

(def ^{:stratum 0} merged-sha (apply str (repeat 40 "c")))

(def ^{:stratum 0} policy {:efforts #{"small" "medium"} :modes #{"adapt_idea"}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} card [& {:as overrides}]
  (merge {:id "idea" :key "idea" :title "Useful idea" :repo "example/source" :commit source-sha} overrides))

(defn ^{:stratum 1} assessment [& {:as overrides}]
  (merge {:id "idea" :priority 1 :disposition "review" :mode "adapt_idea" :effort "medium"
          :stale false :source_commit source-sha :target_commit target-sha
          :experiment "Demonstrate a baseline gap and its correction."
          :evidence [{:path "components/example/core.clj" :kind "implementation"}]} overrides))

(defn ^{:stratum 1} snapshot [cards rows]
  [{:schema_version 1 :cards cards}
   {:commit target-sha :review_ids (mapv :id rows) :assessments rows}])

(defn ^{:stratum 1} pull-request [& {:as overrides}]
  (merge {:number 9 :repository {:nameWithOwner "miniforge-ai/miniforge"}
          :headRepository {:nameWithOwner "miniforge-ai/miniforge"}
          :state "MERGED" :headRefName "mf/idea" :baseRefName "main"
          :headRefOid target-sha :mergeCommit {:oid merged-sha}} overrides))

(defn ^{:stratum 1} record [& {:as overrides}]
  (merge {:id "00000000-0000-4000-8000-000000000001" :card_key "idea" :source_commit source-sha
          :status "pr_open" :branch "mf/idea" :base_branch "main"
          :head_commit target-sha :target_repo "miniforge-ai/miniforge" :pr_number 9
          :factory_review_passed true :experiment_passed true :adoption_head target-sha} overrides))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} select-candidate [cards rows choices ledger]
  (let [[catalog packet] (snapshot cards rows)]
    (sut/next-candidate policy catalog packet choices ledger)))
