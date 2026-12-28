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
(ns ai.miniforge.pipeline.interface
  (:require [ai.miniforge.pipeline.core :as core]
            [ai.miniforge.pipeline.stage :as stage]
            [ai.miniforge.pipeline.dag :as dag]))

;------------------------------------------------------------------------------ Layer 0

;; -- Stage Families --
(def ^{:stratum 0} stage-families
  "Set of valid stage-family keywords (N3 §2.2): #{:ingest :extract :normalize
   :transform :aggregate :validate :enrich :publish}. Used to validate
   :stage/family on stage definitions."
  stage/stage-families)

;; -- Execution Modes --
(def ^{:stratum 0} execution-modes
  "Set of valid pipeline execution-mode keywords (N3 §3): #{:full-refresh
   :incremental :backfill :reprocess}. Used to validate :pipeline/mode."
  core/execution-modes)

;; -- Pipeline CRUD --
(defn ^{:stratum 0} create-pipeline
  "Create a pipeline definition.
   Required: :pipeline/name, :pipeline/version, :pipeline/stages, :pipeline/mode,
             :pipeline/input-datasets, :pipeline/output-datasets
   Optional: :pipeline/record-id, the field, or the vector of fields, that
             identifies a record; :pipeline/publication, :require-complete
             (the default) or :allow-partial, which needs a record id
   Returns {:success? true :pipeline ...} or {:success? false :errors [...]}"
  [opts]
  (core/create-pipeline opts))

(defn ^{:stratum 0} validate-pipeline
  "Validate a pipeline definition against N3 §2.
   Checks stage dependencies, connector refs, input/output consistency."
  [pipeline]
  (core/validate-pipeline pipeline))

;; -- Stage Operations --
(defn ^{:stratum 0} create-stage
  "Create a stage definition.
   Required: :stage/name, :stage/family, :stage/input-datasets, :stage/output-datasets, :stage/dependencies"
  [opts]
  (stage/create-stage opts))

(defn ^{:stratum 0} validate-stage
  "Validate a stage definition against N3 §2.2."
  [stage-def]
  (stage/validate-stage stage-def))

;; -- DAG Conversion --
(defn ^{:stratum 0} stages->dag
  "Convert pipeline stages to a DAG task structure for Core dag-executor.
   Returns {:success? true :dag ...} or {:success? false :errors [...]}"
  [stages]
  (dag/stages->dag stages))

(defn ^{:stratum 0} execution-order
  "Compute topological execution order for pipeline stages.
   Returns ordered vector of stage IDs."
  [stages]
  (dag/execution-order stages))
