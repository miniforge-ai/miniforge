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
(ns ai.miniforge.schema.supervisory
  "Open Malli schemas for v1 supervisory entities.

   Defines schemas for the six core supervisory domain types:
   WorkflowRun, PolicyEvaluation, PolicyViolation, AttentionItem,
   Waiver, and EvidenceBundle.

   All schemas are *open* maps — required keys are validated but
   extra keys pass through without error. This allows upstream
   producers to annotate entities with ad-hoc metadata without
   breaking validation.

   Layer 0: Enums for supervisory entities
   Layer 1: supervisory-registry (registry extensions)
   Layer 2: Composite schemas (WorkflowRun, PolicyEvaluation, PolicyViolation,
            AttentionItem, Waiver, EvidenceBundle)"
  (:require
   [ai.miniforge.schema.vocab :as vocab]))

;------------------------------------------------------------------------------ Layer 0

;; Enums for supervisory entities
(def ^{:stratum 0} eval-results
  [:pass :fail :warn :skip])

(def ^{:stratum 0} violation-categories
  [:style :security :testing :documentation :architecture :process :budget])

(def ^{:stratum 0} violation-severities
  "Pass-through to the canonical severity scale (policy-clause via vocab).
   Enum use only — the canonical most-to-least order replaces the reversed
   copy that used to live here."
  vocab/severities)

(def ^{:stratum 0} attention-source-types
  [:workflow :policy :agent :system :human])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} supervisory-registry
  "Malli registry extending the base registry with supervisory types."
  (merge
   vocab/registry
   {;; Evaluation types
    :eval/id            :id/uuid
    :eval/result        (into [:enum] eval-results)

    ;; Violation types
    :violation/id       :id/uuid
    :violation/category (into [:enum] violation-categories)
    :violation/severity (into [:enum] violation-severities)

    ;; Attention types
    :attention/id       :id/uuid
    :attention/severity (into [:enum] violation-severities)
    :attention/source-type (into [:enum] attention-source-types)

    ;; Waiver types
    :waiver/id         :id/uuid

    ;; Evidence types
    :evidence/id       :id/uuid}))

;------------------------------------------------------------------------------ Layer 2

;; Composite schemas — all open maps (no {:closed true})
(def ^{:stratum 2} WorkflowRun
  "Schema for a supervisory workflow run.
   Tracks the lifecycle of a single workflow execution.
   Open map — extra keys pass through."
  [:map {:registry supervisory-registry}
   [:workflow/id :workflow/id]
   [:workflow/key [:string {:min 1}]]
   [:workflow/status :workflow/status]
   [:workflow/phase :workflow/phase]
   [:workflow/started-at :common/timestamp]])

(def ^{:stratum 2} PolicyEvaluation
  "Schema for a policy evaluation result.
   Records the outcome of evaluating policies against a PR.
   Open map — extra keys pass through."
  [:map {:registry supervisory-registry}
   [:eval/id :eval/id]
   [:eval/pr-id [:string {:min 1}]]
   [:eval/result :eval/result]
   [:eval/rules-applied [:vector keyword?]]
   [:eval/evaluated-at :common/timestamp]])

(def ^{:stratum 2} PolicyViolation
  "Schema for a policy violation.
   Identifies a specific rule violation within an evaluation.
   Open map — extra keys pass through."
  [:map {:registry supervisory-registry}
   [:violation/id :violation/id]
   [:violation/eval-id :eval/id]
   [:violation/rule [:string {:min 1}]]
   [:violation/category :violation/category]
   [:violation/severity :violation/severity]])

(def ^{:stratum 2} AttentionItem
  "Schema for an attention item requiring human review.
   Surfaces items needing oversight from any source in the system.
   Open map — extra keys pass through."
  [:map {:registry supervisory-registry}
   [:attention/id :attention/id]
   [:attention/severity :attention/severity]
   [:attention/summary [:string {:min 1}]]
   [:attention/source-type :attention/source-type]
   [:attention/source-id [:string {:min 1}]]])

(def ^{:stratum 2} Waiver
  "Schema for a policy waiver.
   Records a human decision to waive a policy violation.
   Open map — extra keys pass through."
  [:map {:registry supervisory-registry}
   [:waiver/id :waiver/id]
   [:waiver/eval-id :eval/id]
   [:waiver/actor [:string {:min 1}]]
   [:waiver/reason [:string {:min 1}]]
   [:waiver/created-at :common/timestamp]])

(def ^{:stratum 2} EvidenceBundle
  "Schema for an evidence bundle.
   Collects evidence entries produced during a workflow.
   Open map — extra keys pass through."
  [:map {:registry supervisory-registry}
   [:evidence/id :evidence/id]
   [:evidence/workflow-id :workflow/id]
   [:evidence/entries [:vector [:map-of keyword? any?]]]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[malli.core :as m])

  ;; Validate WorkflowRun
  (m/validate WorkflowRun
              {:workflow/id (random-uuid)
               :workflow/key "feature-auth"
               :workflow/status :running
               :workflow/phase :implement
               :workflow/started-at (java.util.Date.)})
  ;; => true

  ;; Extra keys pass through
  (m/validate WorkflowRun
              {:workflow/id (random-uuid)
               :workflow/key "feature-auth"
               :workflow/status :running
               :workflow/phase :implement
               :workflow/started-at (java.util.Date.)
               :custom/extra "allowed"
               :another-key 42})
  ;; => true

  ;; Missing required key fails
  (m/validate WorkflowRun
              {:workflow/id (random-uuid)
               :workflow/status :running})
  ;; => false

  ;; Validate PolicyEvaluation
  (m/validate PolicyEvaluation
              {:eval/id (random-uuid)
               :eval/pr-id "repo/123"
               :eval/result :pass
               :eval/rules-applied [:no-force-push :require-tests]
               :eval/evaluated-at (java.util.Date.)})
  ;; => true

  ;; Validate EvidenceBundle
  (m/validate EvidenceBundle
              {:evidence/id (random-uuid)
               :evidence/workflow-id (random-uuid)
               :evidence/entries [{:type :test-result :passed? true}
                                  {:type :coverage :value 0.85}]})
  ;; => true

  :leave-this-here)
