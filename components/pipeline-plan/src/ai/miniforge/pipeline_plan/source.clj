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
(ns ai.miniforge.pipeline-plan.source
  "The pipeline a plan is admitted from, as it is hashed, and that pipeline
   rebuilt from a plan, so a decoded plan can be checked against its
   pipeline hash."
  (:require
   [ai.miniforge.content-hash.interface :as hash]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} hashed-stage
  "`stage` as hashed: without a stage id of its own, which admission
   replaces, and with its dependencies present even when none are declared."
  [stage]
  (let [dependencies (get stage :stage/dependencies [])]
    (-> stage
        (dissoc :stage/id)
        (assoc :stage/dependencies dependencies))))

(defn- ^{:stratum 0} source-stage
  "A plan stage as its pipeline declared it: dependencies by name, no id."
  [id->name stage]
  (let [dependencies (mapv id->name (:stage/dependencies stage))]
    (-> stage
        (dissoc :stage/id)
        (assoc :stage/dependencies dependencies))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pipeline-hash
  "The content hash of `pipeline` with each stage as hashed."
  [pipeline]
  (hash/content-hash (update pipeline :pipeline/stages (partial mapv hashed-stage))))

(defn ^{:stratum 1} plan-pipeline
  "The pipeline `plan` was admitted from, rebuilt from its stages."
  [plan]
  (let [stages   (:plan/stages plan)
        id->name (zipmap (map :stage/id stages) (map :stage/name stages))
        declared (mapv (partial source-stage id->name) stages)]
    (assoc (:plan/pipeline plan) :pipeline/stages declared)))

(comment
  (pipeline-hash {:pipeline/name "P" :pipeline/stages [{:stage/name "A" :stage/family :ingest}]}))
