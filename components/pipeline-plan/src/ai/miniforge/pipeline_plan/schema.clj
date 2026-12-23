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
(ns ai.miniforge.pipeline-plan.schema
  "Malli schemas for admission requests and admitted plans. An admitted plan
   is data only: ids, names, references and hashes. It never holds a
   function, connector, atom, process handle or environment value."
  (:require
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} plan-version
  "The admitted-plan wire version this code writes and reads."
  1)

(def ^{:stratum 0} Sha256Hex
  [:re #"\A[0-9a-f]{64}\z"])

(def ^{:stratum 0} SourceStage
  "A stage as a pipeline file declares it: dependencies by stage name."
  [:map
   [:stage/name [:string {:min 1}]]
   [:stage/family :keyword]
   [:stage/dependencies {:optional true} [:vector [:string {:min 1}]]]])

(def ^{:stratum 0} PlanStage
  "A stage in an admitted plan: a stable id, dependencies by stage id, and
   the rest of the stage as the pipeline file declares it."
  [:map
   [:stage/id :uuid]
   [:stage/name [:string {:min 1}]]
   [:stage/family :keyword]
   [:stage/dependencies [:vector :uuid]]])

(def ^{:stratum 0} PipelineInfo
  "The pipeline as its file declares it, without its stages."
  [:map
   [:pipeline/name [:string {:min 1}]]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} AdmissionRequest
  "What a caller asks to run. `:request/key` names the logical request: the
   same key with the same pipeline, environment and inputs is the same run."
  [:map {:closed true}
   [:request/key [:string {:min 1}]]
   [:request/pipeline [:map
                       [:pipeline/name [:string {:min 1}]]
                       [:pipeline/stages [:vector SourceStage]]]]
   [:request/environment {:optional true} :map]
   [:request/inputs {:optional true} :map]])

(def ^{:stratum 1} AdmittedPlan
  "A versioned, serializable plan. `:plan/hashes` pin the pipeline, the
   environment as written (credential placeholders unresolved) and the
   inputs; the environment itself is not copied into the plan."
  [:map {:closed true}
   [:plan/version [:= plan-version]]
   [:plan/request-key [:string {:min 1}]]
   [:plan/run-id :uuid]
   [:plan/pipeline PipelineInfo]
   [:plan/hashes [:map {:closed true}
                  [:pipeline Sha256Hex]
                  [:environment Sha256Hex]
                  [:inputs Sha256Hex]]]
   [:plan/stages [:vector PlanStage]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} valid-request? (m/validator AdmissionRequest))

(def ^{:stratum 2} valid-plan? (m/validator AdmittedPlan))

(comment
  (valid-request? {:request/key "k" :request/pipeline {:pipeline/name "p" :pipeline/stages []}}))
